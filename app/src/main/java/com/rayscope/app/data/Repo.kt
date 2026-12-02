package com.rayscope.app.data

import android.content.Context
import android.content.SharedPreferences
import com.rayscope.app.model.Server
import com.rayscope.app.model.Subscription
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What the last delete took away, each item with the place it stood at, so it can be put back. */
class Deleted(
    val servers: List<Pair<Int, Server>>,
    val subs: List<Pair<Int, Subscription>>,
    val selectedId: String?,
)

object Repo {
    private lateinit var dir: File
    private lateinit var prefs: SharedPreferences
    lateinit var settings: Settings
        private set

    val servers = MutableStateFlow<List<Server>>(emptyList())
    val subs = MutableStateFlow<List<Subscription>>(emptyList())
    val selectedId = MutableStateFlow<String?>(null)
    val themeMode = MutableStateFlow(0)
    val ui = MutableStateFlow(UiPrefs())

    /** The last delete, until it is undone, forgotten or replaced by the next one. Lives in memory only. */
    val deleted = MutableStateFlow<Deleted?>(null)

    fun init(ctx: Context) {
        dir = ctx.filesDir
        settings = Settings(ctx)
        prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        servers.value = dedupeIds(loadList(File(dir, "servers.json")) { Server.fromJson(it) })
        subs.value = loadList(File(dir, "subs.json")) { Subscription.fromJson(it) }
        selectedId.value = settings.selectedId.ifEmpty { null }
        ui.value = UiPrefs.load(prefs)
        themeMode.value = ui.value.theme
    }

    fun setUi(f: (UiPrefs) -> UiPrefs) {
        val n = f(ui.value)
        ui.value = n
        themeMode.value = n.theme
        n.save(prefs)
    }

    fun setTheme(mode: Int) = setUi { it.copy(theme = mode) }

    private fun dedupeIds(list: List<Server>): List<Server> {
        val used = HashSet<String>()
        return list.map { if (used.add(it.id)) it else it.copy(id = java.util.UUID.randomUUID().toString()) }
    }

    private fun <T> loadList(f: File, parse: (JSONObject) -> T): List<T> = try {
        if (!f.exists()) emptyList() else {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i -> runCatching { parse(arr.getJSONObject(i)) }.getOrNull() }
        }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun save() {
        try {
            val a = JSONArray()
            servers.value.forEach { a.put(it.toJson()) }
            val tmp = File(dir, "servers.json.tmp")
            tmp.writeText(a.toString())
            tmp.renameTo(File(dir, "servers.json"))
            val b = JSONArray()
            subs.value.forEach { b.put(it.toJson()) }
            File(dir, "subs.json").writeText(b.toString())
        } catch (e: Exception) {
            android.util.Log.e("RayScope", "save failed", e)
        }
    }

    fun select(id: String?) {
        selectedId.value = id
        settings.selectedId = id ?: ""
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
        save()
    }

    fun remove(ids: Set<String>) {
        val gone = servers.value.withIndex().filter { it.value.id in ids }.map { it.index to it.value }
        val sel = selectedId.value
        servers.update { l -> l.filterNot { it.id in ids } }
        if (sel != null && sel in ids) select(null)
        if (gone.isNotEmpty()) deleted.value = Deleted(gone, emptyList(), sel)
        save()
    }

    fun toggleFavorite(id: String) {
        update(id) { it.copy(favorite = !it.favorite) }
        save()
    }

    fun setFavorite(ids: Set<String>, on: Boolean) {
        servers.update { l -> l.map { if (it.id in ids) it.copy(favorite = on) else it } }
        save()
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
        save()
    }

    fun upsertSub(s: Subscription) {
        subs.update { l -> if (l.any { it.id == s.id }) l.map { if (it.id == s.id) s else it } else l + s }
        save()
    }

    fun removeSub(id: String) {
        val goneSubs = subs.value.withIndex().filter { it.value.id == id }.map { it.index to it.value }
        val goneServers = servers.value.withIndex().filter { it.value.subId == id }.map { it.index to it.value }
        val sel = selectedId.value
        subs.update { l -> l.filterNot { it.id == id } }
        servers.update { l -> l.filterNot { it.subId == id } }
        if (sel != null && servers.value.none { it.id == sel }) select(servers.value.firstOrNull()?.id)
        if (goneSubs.isNotEmpty() || goneServers.isNotEmpty()) deleted.value = Deleted(goneServers, goneSubs, sel)
        save()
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
        save()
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
                if (o == null || !used.add(o.id)) n else n.copy(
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
            val firstIdx = list.indexOfFirst { it.subId == subId }
            val others = list.filter { it.subId != subId }
            if (firstIdx < 0) others + merged
            else {
                val insertAt = list.take(firstIdx).count { it.subId != subId }
                others.take(insertAt) + merged + others.drop(insertAt)
            }
        }
        val sel = selectedId.value
        if (sel != null && servers.value.none { it.id == sel }) select(servers.value.firstOrNull()?.id)
        save()
    }
}
