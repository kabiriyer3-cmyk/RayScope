package com.rayscope.desktop

import com.rayscope.sub.ExitIp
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** What the last delete took away, each item with the place it stood at, so it can be put back. */
class Deleted(
    val servers: List<Pair<Int, Server>>,
    val subs: List<Pair<Int, Subscription>>,
    val selectedId: String?,
)

object Store {
    val servers = MutableStateFlow<List<Server>>(emptyList())
    val subs = MutableStateFlow<List<Subscription>>(emptyList())
    val prefs = MutableStateFlow(Prefs())
    val selectedId = MutableStateFlow<String?>(null)

    /** The last delete, until it is undone, forgotten or replaced by the next one. Lives in memory only. */
    val deleted = MutableStateFlow<Deleted?>(null)

    private fun file(name: String) = File(Paths.data, name)

    fun load() {
        prefs.value = try {
            Prefs.fromJson(JSONObject(file("prefs.json").readText()))
        } catch (e: Exception) {
            Prefs()
        }
        servers.value = dedupe(loadList(file("servers.json")) { Server.fromJson(it) })
        subs.value = loadList(file("subs.json")) { Subscription.fromJson(it) }
        selectedId.value = prefs.value.selectedId.ifEmpty { null }
    }

    private fun dedupe(list: List<Server>): List<Server> {
        val used = HashSet<String>()
        return list.map { if (used.add(it.id)) it else it.copy(id = java.util.UUID.randomUUID().toString()) }
    }

    private fun <T> loadList(f: File, parse: (JSONObject) -> T): List<T> = try {
        if (!f.exists()) {
            emptyList()
        } else {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i -> runCatching { parse(arr.getJSONObject(i)) }.getOrNull() }
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun write(name: String, text: String) {
        try {
            val target = file(name)
            val tmp = file("$name.tmp")
            tmp.writeText(text)
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            Log.add("Не удалось сохранить $name: ${e.message}")
        }
    }

    @Synchronized
    fun saveServers() {
        val a = JSONArray()
        servers.value.forEach { a.put(it.toJson()) }
        write("servers.json", a.toString())
        val b = JSONArray()
        subs.value.forEach { b.put(it.toJson()) }
        write("subs.json", b.toString())
    }

    @Synchronized
    fun savePrefs() {
        write("prefs.json", prefs.value.toJson().toString(2))
    }

    fun setPrefs(f: (Prefs) -> Prefs) {
        prefs.update(f)
        savePrefs()
    }

    fun select(id: String?) {
        selectedId.value = id
        setPrefs { it.copy(selectedId = id ?: "") }
    }

    fun selected(): Server? {
        val id = selectedId.value
        return servers.value.firstOrNull { it.id == id } ?: servers.value.firstOrNull()
    }

    fun server(id: String): Server? = servers.value.firstOrNull { it.id == id }

    fun update(id: String, f: (Server) -> Server) {
        servers.update { list -> list.map { if (it.id == id) f(it) else it } }
    }

    fun add(list: List<Server>) {
        servers.update { it + list }
        saveServers()
    }

    fun remove(ids: Set<String>) {
        val gone = servers.value.withIndex().filter { it.value.id in ids }.map { it.index to it.value }
        val sel = selectedId.value
        servers.update { l -> l.filterNot { it.id in ids } }
        if (sel != null && sel in ids) select(servers.value.firstOrNull()?.id)
        if (gone.isNotEmpty()) deleted.value = Deleted(gone, emptyList(), sel)
        saveServers()
    }

    fun toggleFavorite(id: String) {
        update(id) { it.copy(favorite = !it.favorite) }
        saveServers()
    }

    fun setFavorite(ids: Set<String>, on: Boolean) {
        servers.update { l -> l.map { if (it.id in ids) it.copy(favorite = on) else it } }
        saveServers()
    }

    /** Forgets ping, stability and the real exit of [ids], or of every server when [ids] is null. */
    fun resetTests(ids: Set<String>? = null) {
        servers.update { l ->
            l.map {
                if (ids != null && it.id !in ids) {
                    it
                } else {
                    it.copy(
                        delay = Server.DELAY_UNTESTED, pingKind = 0, tcpPing = Server.DELAY_UNTESTED, lastTested = 0, lastError = "",
                        successCount = 0, failCount = 0, exitIp = "", exitCc = "", exitAt = 0,
                    )
                }
            }
        }
        saveServers()
    }

    fun upsertSub(s: Subscription) {
        subs.update { l -> if (l.any { it.id == s.id }) l.map { if (it.id == s.id) s else it } else l + s }
        saveServers()
    }

    fun removeSub(id: String) {
        val goneSubs = subs.value.withIndex().filter { it.value.id == id }.map { it.index to it.value }
        val goneServers = servers.value.withIndex().filter { it.value.subId == id }.map { it.index to it.value }
        val sel = selectedId.value
        subs.update { l -> l.filterNot { it.id == id } }
        servers.update { l -> l.filterNot { it.subId == id } }
        if (sel != null && servers.value.none { it.id == sel }) select(servers.value.firstOrNull()?.id)
        if (goneSubs.isNotEmpty() || goneServers.isNotEmpty()) deleted.value = Deleted(goneServers, goneSubs, sel)
        saveServers()
    }

    /** Puts back what the last delete took away, every item at the place it stood at. false when there is nothing to undo. */
    fun undoDelete(): Boolean {
        val d = deleted.value ?: return false
        deleted.value = null
        subs.update { l ->
            val out = l.toMutableList()
            for ((at, s) in d.subs) {
                if (out.none { it.id == s.id }) out.add(at.coerceIn(0, out.size), s)
            }
            out
        }
        servers.update { l ->
            val have = l.mapTo(HashSet()) { it.id }
            val out = l.toMutableList()
            for ((at, s) in d.servers) {
                if (have.add(s.id)) out.add(at.coerceIn(0, out.size), s)
            }
            out
        }
        val sel = d.selectedId
        if (sel != null && servers.value.any { it.id == sel }) select(sel)
        saveServers()
        return true
    }

    /** Drops the undo for [d], or whatever undo there is when [d] is null. */
    fun forgetDeleted(d: Deleted? = null) {
        if (d == null || deleted.value === d) deleted.value = null
    }

    /** Replace servers of a subscription while keeping ids, favorites and test history. */
    fun replaceSubServers(subId: String, fresh: List<Server>) {
        servers.update { list ->
            val old = list.filter { it.subId == subId }.associateBy { it.key() }
            val used = HashSet<String>()
            val merged = fresh.map { n ->
                val o = old[n.key()]
                if (o == null || !used.add(o.id)) {
                    n
                } else {
                    n.copy(
                        id = o.id,
                        delay = o.delay,
                        pingKind = o.pingKind,
                        tcpPing = o.tcpPing,
                        lastTested = o.lastTested,
                        lastError = o.lastError,
                        favorite = o.favorite,
                        successCount = o.successCount,
                        failCount = o.failCount,
                        exitIp = o.exitIp,
                        exitCc = o.exitCc,
                        exitAt = o.exitAt,
                    )
                }
            }
            val firstIdx = list.indexOfFirst { it.subId == subId }
            val others = list.filter { it.subId != subId }
            if (firstIdx < 0) {
                others + merged
            } else {
                val insertAt = list.take(firstIdx).count { it.subId != subId }
                others.take(insertAt) + merged + others.drop(insertAt)
            }
        }
        val sel = selectedId.value
        if (sel != null && servers.value.none { it.id == sel }) select(servers.value.firstOrNull()?.id)
        saveServers()
    }
}

/** What the server list shows. Kept outside the screen, so search and filters survive a trip to another tab. */
object ServerView {
    val query = MutableStateFlow("")

    /** index of the filter chip: all, working, dead, untested, favourites */
    val filter = MutableStateFlow(0)

    /** ISO code of the country filter, empty for every country */
    val country = MutableStateFlow("")

    /** server opened in the detail panel */
    val openId = MutableStateFlow<String?>(null)

    /** null: the usual list; a set, even an empty one: rows are being picked for a bulk action */
    val picked = MutableStateFlow<Set<String>?>(null)

    /** Esc: closes what lies on top of the list. false when there was nothing to close. */
    fun back(): Boolean = when {
        openId.value != null -> {
            openId.value = null
            true
        }
        picked.value != null -> {
            picked.value = null
            true
        }
        else -> false
    }
}

/** User actions shared by the screens. Long jobs run in [scope] so leaving a screen doesn't cancel them. */
object Actions {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val testing = MutableStateFlow(false)
    val progress = MutableStateFlow(0 to 0)
    val updating = MutableStateFlow(false)

    /** Kind of the check running now (see [Tester.KINDS]), for the progress line. */
    val running = MutableStateFlow(0)

    /** How many servers have answered in the check running now. */
    val answered = MutableStateFlow(0)

    /** Servers being checked one by one: the row and the server page both show it, whoever started the check. */
    val testingIds = MutableStateFlow<Set<String>>(emptySet())

    /** Results older than this are measured again before the best server is picked. */
    private const val FRESH_MS = 10 * 60_000L

    /** One run of a check over a list of servers. [live] goes false once it is stopped: late answers are dropped. */
    private class Check(val kind: Int, val ids: Set<String>) {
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

    fun go(block: suspend () -> Unit) {
        scope.launch { block() }
    }

    private fun proxyPort(): Int? = if (Engine.isConnected) Engine.httpPort else null

    suspend fun importText(text: String) = withContext(Dispatchers.IO) {
        val t = text.trim()
        if (t.isEmpty()) {
            Notice.show("Буфер обмена пуст")
            return@withContext
        }
        // happ://add/https://..., v2raytun://import/..., clash://install-config?url=...
        val deep = SubFormats.deeplinkUrl(t)
        if (deep != null) {
            addSubscription(deep, "")
            return@withContext
        }
        if (t.startsWith("happ://", ignoreCase = true)) {
            Notice.show("Зашифрованные ссылки happ:// не поддерживаются: скопируйте обычную ссылку на подписку")
            return@withContext
        }
        // every https:// line is a subscription, the rest are servers (links, JSON configs, base64)
        val lines = t.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val urls = lines.filter { SubFormats.isHttp(it) && !it.contains(' ') }
        for (u in urls) addSubscription(u, "")
        val rest = lines.filterNot { it in urls }.joinToString("\n")
        if (rest.isEmpty()) return@withContext
        val list = LinkParser.parseMany(rest)
        if (list.isEmpty()) {
            if (urls.isEmpty()) Notice.show("Не найдено ни ссылок vless / vmess / trojan / ss / hy2, ни подписки")
        } else {
            Store.add(list)
            if (Store.selectedId.value == null) Store.select(list.first().id)
            Notice.show("Добавлено серверов: ${list.size}")
            Log.add("Импорт: ${list.size} серверов")
        }
    }

    suspend fun addSubscription(url: String, name: String) {
        val u = url.trim()
        val existing = Store.subs.value.firstOrNull { it.url == u }
        updateSub(existing ?: Subscription(url = u, name = name.trim()), silent = false)
    }

    suspend fun updateSub(sub: Subscription, silent: Boolean): Boolean = withContext(Dispatchers.IO) {
        val ua = Store.prefs.value.userAgent
        try {
            val r = try {
                SubFetcher.fetch(sub, ua, null)
            } catch (e: Exception) {
                val port = proxyPort() ?: throw e
                Log.add("Подписка напрямую не загрузилась (${e.message}), пробую через VPN")
                SubFetcher.fetch(sub, ua, port)
            }
            Store.upsertSub(r.sub)
            Store.replaceSubServers(r.sub.id, r.servers)
            if (Store.selectedId.value == null) Store.select(r.servers.first().id)
            Log.add("Подписка ${r.sub.name}: ${r.servers.size} серверов")
            if (!silent) Notice.show("${r.sub.name}: ${r.servers.size} серверов")
            true
        } catch (e: Exception) {
            Log.add("Ошибка подписки ${sub.url}: ${e.message}")
            if (!silent) Notice.show("Ошибка подписки: ${e.message}")
            false
        }
    }

    suspend fun updateAllSubs(silent: Boolean) {
        if (updating.value) return
        updating.value = true
        try {
            var ok = 0
            for (s in Store.subs.value) if (updateSub(s, silent = true)) ok++
            if (!silent) Notice.show("Обновлено подписок: $ok из ${Store.subs.value.size}")
        } finally {
            updating.value = false
        }
    }

    private fun applyResult(id: String, d: Long, err: String, kind: Int = 0) {
        val ok = d >= 0
        Store.update(id) {
            it.copy(
                delay = if (ok) d else Server.DELAY_FAILED,
                pingKind = kind,
                tcpPing = if (kind == 1) d else it.tcpPing,
                lastTested = System.currentTimeMillis(),
                lastError = err,
                successCount = it.successCount + (if (ok) 1 else 0),
                failCount = it.failCount + (if (ok) 0 else 1),
            )
        }
    }

    private fun applyExit(id: String, e: ExitIp.Exit) {
        Store.update(id) { it.copy(exitIp = e.ip, exitCc = e.cc, exitAt = System.currentTimeMillis()) }
    }

    /** Every server, or only those in [ids]. */
    private fun targets(ids: Set<String>?): List<Server> {
        val all = Store.servers.value
        return if (ids == null) all else all.filter { it.id in ids }
    }

    /** One answer of a running check: written down and counted, unless the check has been stopped meanwhile. */
    private fun record(c: Check, id: String, d: Long, err: String, kind: Int = 0) {
        if (!c.live) return
        applyResult(id, d, err, kind)
        if (d >= 0) {
            val n = c.ok.incrementAndGet()
            answered.update { maxOf(it, n) }
        }
        val n = c.done.incrementAndGet()
        progress.update { if (it.first >= n) it else (n to c.total) }
    }

    /**
     * Runs one check of [list] in the app scope and waits until it ends or is stopped. A stopped check lets go
     * at once: requests already on the wire finish on their own and what they bring is dropped.
     */
    private suspend fun runCheck(kind: Int, list: List<Server>, body: suspend (Check) -> Unit) {
        if (list.isEmpty() || !testing.compareAndSet(false, true)) return
        val c = Check(kind, list.map { it.id }.toSet())
        current = c
        running.value = kind
        progress.value = 0 to c.total
        answered.value = 0
        val job = scope.launch {
            try {
                body(c)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.add("Проверка прервана: ${e.message}")
            }
        }
        c.job = job
        // Stop could have come before the job was known
        if (c.closed.get()) job.cancel()
        job.invokeOnCompletion { finish(c, whole = it == null) }
        c.end.await()
    }

    /** Ends a check once, on its own end and on Stop alike: saves, tells the result, frees the Ping button. */
    private fun finish(c: Check, whole: Boolean) {
        if (!c.closed.compareAndSet(false, true)) return
        c.live = false
        c.job?.cancel()
        current = null
        Store.saveServers()
        val now = Store.servers.value.filter { it.id in c.ids }
        val ok = now.count { it.isWorking }
        if (!whole) {
            val word = if (c.kind == 0) "рабочих" else "отвечают"
            val text = "Проверка остановлена на ${c.done.get()} из ${c.total} · $word: ${c.ok.get()}"
            Log.add(text)
            Notice.show(text)
        } else if (c.kind == 0) {
            // plus how many of the working ones leave from another country than their name says
            val fake = now.count { it.isWorking && it.isFake() }
            Log.add("Проверка: рабочих $ok из ${c.total}")
            Notice.show("Рабочих серверов: $ok из ${c.total}" + if (fake > 0) " · страна не та, что в названии: $fake" else "")
        } else {
            Log.add("Пинг ${Tester.KINDS[c.kind]}: отвечают $ok из ${c.total}")
            Notice.show("${Tester.KINDS[c.kind]}: отвечают $ok из ${c.total}")
        }
        running.value = 0
        testing.value = false
        c.end.complete(Unit)
    }

    /** Stops the check running now and keeps what it has found. false when nothing was running. */
    fun stopTests(): Boolean {
        val c = current ?: return false
        if (c.closed.get()) return false
        finish(c, whole = false)
        return true
    }

    /**
     * Ping the way the settings say: a request through the core, a TCP handshake or ICMP.
     * [ids] narrows it to a part of the list (what is shown, favourites, one subscription); null is every server.
     */
    suspend fun pingAll(kind: Int = Store.prefs.value.pingMode, ids: Set<String>? = null) {
        if (kind == 1 || kind == 2) quickAll(kind, ids) else testAll(ids)
    }

    /** Real latency through the core (also what "best server" relies on), for every server or only for [ids]. */
    suspend fun testAll(ids: Set<String>? = null) {
        val list = targets(ids)
        runCheck(0, list) { c ->
            Tester.realDelays(list, Store.prefs.value, onExit = { id, e -> if (c.live) applyExit(id, e) }) { id, d, err ->
                record(c, id, d, err)
            }
        }
    }

    /** TCP handshake or ICMP: seconds instead of minutes, but "answers" is not "works". */
    private suspend fun quickAll(kind: Int, ids: Set<String>?) {
        val list = targets(ids)
        runCheck(kind, list) { c ->
            val p = Store.prefs.value
            val sem = Semaphore(32)
            // Hysteria2 runs over UDP: there is no TCP port to knock on, so it goes through the core
            val udp = if (kind == 1) list.filter { it.protocol == "hysteria2" } else emptyList()
            val udpIds = udp.map { it.id }.toSet()
            coroutineScope {
                list.filter { it.id !in udpIds }.map { s ->
                    async {
                        sem.withPermit {
                            val (d, err) = quick(s, kind, p.pingTimeout)
                            record(c, s.id, d, err, kind)
                        }
                    }
                }.awaitAll()
            }
            if (udp.isNotEmpty()) {
                Tester.realDelays(udp, p, onExit = { id, e -> if (c.live) applyExit(id, e) }) { id, d, err ->
                    record(c, id, d, err)
                }
            }
        }
    }

    private fun quick(s: Server, kind: Int, timeout: Int): Pair<Long, String> = if (kind == 2) {
        val d = Tester.icmp(s, timeout)
        d to if (d >= 0) "" else "Не отвечает на ping: ICMP часто закрыт, это не значит, что сервер не работает"
    } else {
        val d = Tester.tcp(s, timeout)
        d to if (d >= 0) "" else "Порт не отвечает"
    }

    /** One server, the same way as the Ping button. A second call for a server that is being checked does nothing. */
    suspend fun testOne(id: String, kind: Int = Store.prefs.value.pingMode) = withContext(Dispatchers.IO) {
        val s = Store.server(id) ?: return@withContext
        var mine = false
        testingIds.update { now ->
            mine = id !in now
            if (mine) now + id else now
        }
        if (!mine) return@withContext
        try {
            val p = Store.prefs.value
            if (kind == 2 || (kind == 1 && s.protocol != "hysteria2")) {
                val (d, err) = quick(s, kind, p.pingTimeout)
                applyResult(id, d, err, kind)
            } else {
                Tester.realDelays(listOf(s), p, onExit = { sid, e -> applyExit(sid, e) }) { sid, d, err -> applyResult(sid, d, err) }
                val t = Tester.tcp(s, p.pingTimeout)
                Store.update(id) { it.copy(tcpPing = t) }
            }
            Store.saveServers()
        } finally {
            testingIds.update { it - id }
        }
    }

    suspend fun tcpAll() = withContext(Dispatchers.IO) {
        val p = Store.prefs.value
        val sem = Semaphore(32)
        coroutineScope {
            Store.servers.value.map { s ->
                async {
                    sem.withPermit {
                        val t = Tester.tcp(s, p.pingTimeout)
                        Store.update(s.id) { it.copy(tcpPing = t) }
                    }
                }
            }.awaitAll()
        }
        Store.saveServers()
        Notice.show("TCP-пинг готов")
    }

    /**
     * Lowest real latency among working servers. Nothing is measured again while the results are fresh; only what
     * is stale or was last pinged by TCP / ICMP is: an answer to those doesn't prove that a server works.
     */
    suspend fun pickBest(): Server? {
        val now = System.currentTimeMillis()
        val all = Store.servers.value
        if (all.none { it.isWorking && it.pingKind == 0 }) {
            testAll()
        } else {
            val again = all.filter { it.isWorking && (it.pingKind != 0 || now - it.lastTested > FRESH_MS) }
            if (again.isNotEmpty()) testAll(again.map { it.id }.toSet())
        }
        return Store.servers.value.filter { it.isWorking && it.pingKind == 0 }.minByOrNull { it.delay }
    }

    fun removeDead(): Int {
        val dead = Store.servers.value.filter { it.isDead }.map { it.id }.toSet()
        if (dead.isNotEmpty()) Store.remove(dead)
        return dead.size
    }

    fun exportAll(): String = Store.servers.value.mapNotNull { it.rawLink.ifEmpty { null } }.joinToString(System.lineSeparator())

    /** Share links of the servers in [ids], one per line. */
    fun export(ids: Set<String>): String =
        Store.servers.value.filter { it.id in ids }.mapNotNull { it.rawLink.ifEmpty { null } }.joinToString(System.lineSeparator())
}
