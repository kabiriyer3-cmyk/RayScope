package com.rayscope.app.data

import com.rayscope.app.core.VpnState
import com.rayscope.app.model.Server
import com.rayscope.app.model.Subscription
import com.rayscope.app.net.Tester
import com.rayscope.app.parser.LinkParser
import com.rayscope.app.parser.SubFetcher
import com.rayscope.app.util.AppLog
import com.rayscope.app.util.toast
import com.rayscope.sub.SubFormats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Business operations used by the UI. */
object Actions {
    val testing = MutableStateFlow(false)
    val progress = MutableStateFlow(0 to 0)

    /** How many servers have answered in the check running now. */
    val answered = MutableStateFlow(0)

    /** Servers being checked one by one, so their rows can show it. */
    val testingIds = MutableStateFlow<Set<String>>(emptySet())

    /** A check of the list runs here, not in the screen that started it: leaving the screen doesn't end it, [stopTests] does. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Exit checks start a core each: a few at a time is plenty on a phone. */
    private val exitSem = Semaphore(4)

    /** One run of a check over a list of servers. [live] goes false once it is stopped: late answers are dropped. */
    private class Check(val ids: Set<String>, val silent: Boolean) {
        val total = ids.size

        @Volatile
        var live = true

        @Volatile
        var job: Job? = null
        val done = AtomicInteger(0)
        val ok = AtomicInteger(0)
        val closed = AtomicBoolean(false)
        val end = CompletableDeferred<Unit>()
    }

    @Volatile
    private var current: Check? = null

    suspend fun importText(raw: String) {
        var text = raw.trim().removePrefix("\uFEFF").trim()
        if (text.isEmpty()) {
            toast("Пусто: нечего импортировать")
            return
        }
        // happ://add/https://..., v2raytun://import/..., rayscope://add/https://..., v2rayng://install-config?url=...
        val deep = SubFormats.deeplinkUrl(text)
        if (deep != null) {
            addSubscription(deep)
            return
        }
        // rayscope://vless://... and rayscope://add/vless://...
        if (text.startsWith("rayscope://", ignoreCase = true)) {
            text = text.substringAfter("://").let { if (it.startsWith("add/", ignoreCase = true)) it.substring(4) else it }.trim()
        }
        if (text.startsWith("happ://", ignoreCase = true)) {
            toast("Зашифрованные ссылки happ:// не поддерживаются: скопируйте обычную ссылку на подписку")
            return
        }
        // every https:// line is a subscription, the rest are servers (links, JSON configs, base64)
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val urls = lines.filter { SubFormats.isHttp(it) && !it.contains(' ') }
        for (u in urls) addSubscription(u)
        val rest = lines.filterNot { it in urls }.joinToString("\n")
        if (rest.isEmpty()) return
        val list = LinkParser.parseMany(rest)
        if (list.isEmpty()) {
            if (urls.isEmpty()) toast("Не найдено ни ссылок vless / vmess / trojan / ss / hy2, ни подписки")
            return
        }
        Repo.add(list)
        if (Repo.selectedId.value == null) Repo.select(list.first().id)
        AppLog.add("Импортировано серверов: ${list.size}")
        toast("Добавлено серверов: ${list.size}")
    }

    suspend fun addSubscription(url: String, name: String = "") {
        val u = url.trim()
        val existing = Repo.subs.value.firstOrNull { it.url == u }
        val sub = existing ?: Subscription(name = name, url = u)
        if (existing == null) Repo.upsertSub(sub)
        updateSub(sub, silent = false)
    }

    suspend fun updateSub(sub: Subscription, silent: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val ua = Repo.settings.userAgent
        var res: SubFetcher.Result? = null
        var err: String? = null
        try {
            res = SubFetcher.fetch(sub, ua, false)
        } catch (e: Exception) {
            err = e.message ?: e.javaClass.simpleName
        }
        if (res == null && VpnState.isConnected) {
            try {
                res = SubFetcher.fetch(sub, ua, true)
                err = null
            } catch (e: Exception) {
                err = e.message ?: e.javaClass.simpleName
            }
        }
        val r = res
        if (r == null) {
            AppLog.add("Подписка «${sub.name.ifEmpty { sub.url }}»: ошибка $err")
            if (!silent) toast("Ошибка обновления: $err")
            return@withContext false
        }
        Repo.upsertSub(r.sub)
        Repo.replaceSubServers(sub.id, r.servers)
        if (Repo.selectedId.value == null) Repo.select(Repo.servers.value.firstOrNull()?.id)
        AppLog.add("Подписка «${r.sub.name}»: ${r.servers.size} серверов")
        if (!silent) toast("${r.sub.name}: ${r.servers.size} серверов")
        if (Repo.settings.testAfterUpdate) {
            testAll(Repo.servers.value.filter { it.subId == sub.id }.map { it.id }, silent = silent)
        }
        true
    }

    suspend fun updateAllSubs(silent: Boolean) {
        val list = Repo.subs.value
        if (list.isEmpty()) {
            if (!silent) toast("Нет подписок")
            return
        }
        for (s in list) updateSub(s, silent)
    }

    /**
     * Latency test for every (or given) server, according to the ping settings. Drives the working/dead filter.
     * Returns when the check has ended or has been stopped with [stopTests].
     */
    suspend fun testAll(onlyIds: Collection<String>? = null, silent: Boolean = false) {
        if (!testing.compareAndSet(false, true)) return
        val idSet = onlyIds?.toSet()
        val targets = Repo.servers.value.filter { idSet == null || it.id in idSet }
        if (targets.isEmpty()) {
            testing.value = false
            return
        }
        val c = Check(targets.map { it.id }.toSet(), silent)
        current = c
        progress.value = 0 to c.total
        answered.value = 0
        AppLog.add("Проверка ${c.total} серверов (${modeLabel()})…")
        val job = scope.launch {
            val sem = Semaphore(Repo.settings.concurrency.coerceIn(1, 32))
            try {
                coroutineScope {
                    targets.map { s ->
                        async {
                            val d = sem.withPermit { measure(s.id, core = false, check = c) }
                            if (c.live) {
                                if (d != null && d >= 0) {
                                    val ok = c.ok.incrementAndGet()
                                    answered.update { maxOf(it, ok) }
                                }
                                val n = c.done.incrementAndGet()
                                progress.update { if (it.first >= n) it else (n to c.total) }
                            }
                        }
                    }.awaitAll()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.add("Проверка прервана: ${e.message}")
            }
        }
        c.job = job
        // Stop could have come before the job was known
        if (c.closed.get()) job.cancel()
        job.invokeOnCompletion { finish(c, whole = it == null) }
        c.end.await()
    }

    /** Ends a check once, on its own end and on Stop alike: saves, tells the result, frees the check button. */
    private fun finish(c: Check, whole: Boolean) {
        if (!c.closed.compareAndSet(false, true)) return
        c.live = false
        c.job?.cancel()
        current = null
        Repo.save()
        val now = Repo.servers.value.filter { it.id in c.ids }
        val ok = now.count { it.isWorking }
        val fake = now.count { it.isWorking && it.isFake() }
        if (whole) {
            AppLog.add("Проверка завершена: рабочих $ok из ${c.total}, не та страна: $fake")
            if (!c.silent) toast("Рабочих: $ok из ${c.total}" + if (fake > 0) " · страна не та, что в названии: $fake" else "")
        } else {
            AppLog.add("Проверка остановлена на ${c.done.get()} из ${c.total}")
            // stopping is always the user's own tap: say what is kept even for a silent check
            toast("Остановлено на ${c.done.get()} из ${c.total} · рабочих: ${c.ok.get()}")
        }
        testing.value = false
        c.end.complete(Unit)
    }

    /** Stops the check running now and keeps what it has found. false when there was nothing to stop. */
    fun stopTests(): Boolean {
        val c = current ?: return false
        if (c.closed.get()) return false
        finish(c, whole = false)
        return true
    }

    fun modeLabel(): String = when (Repo.settings.pingMode) {
        1 -> "реальная задержка"
        2 -> "только TCP"
        3 -> "ICMP"
        else -> "реальная задержка + TCP"
    }

    /**
     * One server. [core]: check through the core whatever the settings say (the server page wants the honest
     * result and the exit). A second call for a server that is being checked does nothing.
     */
    suspend fun testOne(id: String, save: Boolean = false, core: Boolean = false) {
        var mine = false
        testingIds.update { now ->
            mine = id !in now
            if (mine) now + id else now
        }
        if (!mine) return
        try {
            measure(id, core, null)
            if (save) Repo.save()
        } finally {
            testingIds.update { it - id }
        }
    }

    /**
     * Measures one server and writes the result down. As a part of [check] nothing is written once that check has
     * been stopped. Returns the delay, or null when nothing was written.
     */
    private suspend fun measure(id: String, core: Boolean, check: Check?): Long? {
        val s = Repo.server(id) ?: return null
        val st = Repo.settings
        val mode = st.pingMode
        val udp = s.protocol == "hysteria2"
        val tcp = when {
            udp -> Server.DELAY_UNTESTED
            mode == 1 || mode == 3 -> s.tcpPing
            else -> Tester.tcpPing(s.address, s.port, st.pingTimeout)
        }
        // 0 a request through the core, 1 TCP handshake (Hysteria2 has no TCP port: it goes through the core), 2 ICMP
        val kind = when {
            core -> 0
            mode == 3 -> 2
            mode == 2 && !udp -> 1
            else -> 0
        }
        val (d, err) = when (kind) {
            2 -> {
                val v = Tester.icmpPing(s.address, st.pingTimeout)
                if (v >= 0) v to "" else -1L to "Не отвечает на ping: ICMP часто закрыт, это не значит, что сервер не работает"
            }
            1 -> if (tcp >= 0) tcp to "" else -1L to "TCP: порт не отвечает"
            else -> Tester.realDelay(s)
        }
        // through the core it also finds out where the server really lets you out
        val exit = if (kind == 0 && d >= 0) exitSem.withPermit { Tester.exit(s) } else null
        if (check != null && !check.live) return null
        Repo.update(id) {
            it.copy(
                delay = d,
                pingKind = kind,
                tcpPing = tcp,
                lastTested = System.currentTimeMillis(),
                lastError = err,
                successCount = it.successCount + (if (d >= 0) 1 else 0),
                failCount = it.failCount + (if (d < 0) 1 else 0),
                exitIp = exit?.ip ?: it.exitIp,
                exitCc = exit?.cc ?: it.exitCc,
                exitAt = if (exit != null) System.currentTimeMillis() else it.exitAt,
            )
        }
        return d
    }

    suspend fun tcpAll() {
        if (!testing.compareAndSet(false, true)) return
        try {
            val list = Repo.servers.value
            val timeout = Repo.settings.pingTimeout
            progress.value = 0 to list.size
            val done = AtomicInteger(0)
            val sem = Semaphore(16)
            coroutineScope {
                list.map { s ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            val t = if (s.protocol == "hysteria2") Server.DELAY_UNTESTED else Tester.tcpPing(s.address, s.port, timeout)
                            Repo.update(s.id) { it.copy(tcpPing = t) }
                        }
                        progress.value = done.incrementAndGet() to list.size
                    }
                }.awaitAll()
            }
            Repo.save()
            toast("TCP-пинг завершён")
        } finally {
            testing.value = false
        }
    }

    fun removeDead(): Int {
        val dead = Repo.servers.value.filter { it.isDead }.map { it.id }.toSet()
        if (dead.isNotEmpty()) Repo.remove(dead)
        AppLog.add("Удалено нерабочих: ${dead.size}")
        return dead.size
    }

    fun exportAll(): String = Repo.servers.value.filter { it.rawLink.isNotEmpty() }.joinToString("\n") { it.rawLink }

    /** Share links of the servers in [ids], one per line. */
    fun export(ids: Set<String>): String =
        Repo.servers.value.filter { it.id in ids && it.rawLink.isNotEmpty() }.joinToString("\n") { it.rawLink }

    /** Lowest real delay among working servers; retests if results are stale or missing. */
    suspend fun pickBest(): Server? {
        val now = System.currentTimeMillis()
        if (Repo.servers.value.none { it.isWorking }) {
            testAll(silent = true)
        } else {
            val stale = Repo.servers.value.filter { it.isWorking && now - it.lastTested > 10 * 60_000L }
            if (stale.isNotEmpty()) testAll(stale.map { it.id }, silent = true)
        }
        return Repo.servers.value.filter { it.isWorking }.minByOrNull { it.delay }
    }
}
