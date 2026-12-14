package com.rayscope.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rayscope.app.core.ConnState
import com.rayscope.app.core.RayVpnService
import com.rayscope.app.core.VpnState
import com.rayscope.app.data.Actions
import com.rayscope.app.data.Deleted
import com.rayscope.app.data.Repo
import com.rayscope.app.model.Server
import com.rayscope.app.model.Subscription
import com.rayscope.app.util.Fmt
import com.rayscope.app.util.toast
import com.rayscope.fluid.LiveIcon
import com.rayscope.fluid.rememberIconFx
import com.rayscope.sub.ExitIp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class SFilter(val title: String) {
    ALL("Все"), WORKING("Рабочие"), DEAD("Нерабочие"), UNTESTED("Не проверены"), FAV("Избранное")
}

enum class SSort(val title: String) {
    DEFAULT("Как в подписке"), PING("По пингу"), NAME("По имени"), STABILITY("По стабильности")
}

/** Search and filters of the list. Kept outside the screen: they survive opening a server and coming back. */
private object ServerListState {
    var filter by mutableStateOf(SFilter.ALL)
    var query by mutableStateOf("")
    var country by mutableStateOf("")
}

/** How long the row that puts deleted servers back stays in the list. */
private const val UNDO_MS = 10_000L

private fun filterSort(all: List<Server>, f: SFilter, sort: SSort, q: String, country: String = ""): List<Server> {
    var l = all.filter { s ->
        when (f) {
            SFilter.ALL -> true
            SFilter.WORKING -> s.isWorking
            SFilter.DEAD -> s.isDead
            SFilter.UNTESTED -> s.isUntested
            SFilter.FAV -> s.favorite
        }
    }
    // the real exit country once a check found it, the one from the name until then
    if (country.isNotEmpty()) l = l.filter { it.realCountry() == country }
    if (q.isNotBlank()) {
        l = l.filter {
            it.name.contains(q, true) || it.address.contains(q, true) ||
                it.protocol.contains(q, true) || it.network.contains(q, true) ||
                ExitIp.matches(q, it.exitIp, it.realCountry())
        }
    }
    return when (sort) {
        SSort.DEFAULT -> l
        SSort.PING -> l.sortedWith(compareBy<Server>({ if (it.isWorking) 0 else if (it.isUntested) 1 else 2 }, { it.delay }))
        SSort.NAME -> l.sortedBy { it.cleanName().lowercase() }
        SSort.STABILITY -> l.sortedByDescending { it.stability() }
    }
}

@Composable
private fun MItem(icon: ImageVector, text: String, color: Color = ray.text, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text, fontSize = 15.sp, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(icon, contentDescription = null, tint = if (color == Bad) Bad else ray.text, modifier = Modifier.size(18.dp)) },
        onClick = onClick
    )
}

/** Inset just the paint, not the text or the tap target. Use the user's corner setting. */
private fun menuHighlight(c: RayColors, selected: Boolean): Modifier {
    if (!selected) return Modifier
    return Modifier.drawWithCache {
        val inset = 6.dp.toPx()
        val width = (size.width - 2f * inset).coerceAtLeast(0f)
        val outline = c.pill.createOutline(Size(width, size.height), layoutDirection, this)
        onDrawBehind {
            translate(left = inset) { drawOutline(outline, c.controlSelection) }
        }
    }
}

/** Dropdown menu in the app's own look: a raised sheet with rounded corners and a hairline round it. */
@Composable
private fun Menu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = ray
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp * c.corner),
        containerColor = c.controlFill,
        border = BorderStroke(1.dp, c.controlEdge),
        content = content
    )
}

@Composable
fun ServersScreen(onOpen: (String) -> Unit, onToggle: () -> Unit) {
    val c = ray
    val ui = look
    val servers by Repo.servers.collectAsState()
    val subs by Repo.subs.collectAsState()
    val selectedId by Repo.selectedId.collectAsState()
    val testing by Actions.testing.collectAsState()
    val prog by Actions.progress.collectAsState()
    val answered by Actions.answered.collectAsState()
    val busyIds by Actions.testingIds.collectAsState()
    val deleted by Repo.deleted.collectAsState()
    val vpn by VpnState.status.collectAsState()
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val filter = ServerListState.filter
    val query = ServerListState.query
    val country = ServerListState.country
    var sort by rememberSaveable { mutableStateOf(SSort.entries.getOrElse(Repo.settings.sortMode) { SSort.DEFAULT }) }
    var countryOpen by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var sortOpen by remember { mutableStateOf(false) }
    var addSubOpen by remember { mutableStateOf(false) }
    var confirmDead by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmPicked by remember { mutableStateOf(false) }
    // null: the usual list; a set, even an empty one: rows are being picked for a bulk action
    var picked by remember { mutableStateOf<Set<String>?>(null) }
    val connected = vpn.state == ConnState.CONNECTED
    val busy = vpn.state == ConnState.CONNECTING || vpn.state == ConnState.STOPPING
    val list = rememberLazyListState()
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 60 } }

    val shown = remember(servers, filter, sort, query, country) { filterSort(servers, filter, sort, query, country) }
    val countries = remember(servers) {
        servers.groupingBy { it.realCountry() }.eachCount().filterKeys { it.length == 2 }.toList().sortedByDescending { it.second }
    }
    val counts = remember(servers) { SFilter.entries.associateWith { f -> filterSort(servers, f, SSort.DEFAULT, "").size } }
    // ids of servers that are gone drop out of the picked set by themselves
    val allIds = remember(servers) { servers.map { it.id }.toSet() }
    val sel: Set<String>? = picked?.intersect(allIds)
    // parts of the list the menu offers to check on their own: what is shown, favourites, every subscription
    val parts = remember(servers, shown, subs) {
        buildList<Pair<String, Set<String>>> {
            val shownIds = shown.map { it.id }.toSet()
            if (shown.isNotEmpty() && shown.size < servers.size) add(("Показанные · " + shown.size) to shownIds)
            val fav = servers.filter { it.favorite }.map { it.id }.toSet()
            if (fav.isNotEmpty() && fav.size < servers.size && fav != shownIds) add(("Избранные · " + fav.size) to fav)
            for (sub in subs) {
                val own = servers.filter { it.subId == sub.id }.map { it.id }.toSet()
                if (own.isNotEmpty() && own.size < servers.size && own != shownIds) {
                    add((sub.name.ifEmpty { "Подписка" } + " · " + own.size) to own)
                }
            }
        }
    }
    val del = deleted

    val pasteAction: () -> Unit = {
        val t = clipboard.getText()?.text.orEmpty()
        scope.launch { Actions.importText(t) }
    }
    val top = pageTop()
    // the tab bar is 6 dp taller when its tabs have labels
    val bottom = navBottom() + if (ui.tabLabels) 156.dp else 150.dp

    // Back leaves the picking mode before it leaves the tab
    BackHandler(enabled = sel != null) { picked = null }

    Page(
        title = if (sel == null) "Серверы" else null,
        scrolled = scrolled || sel != null,
        groupActions = sel == null,
        actions = {
            if (sel != null) {
                val any = sel.isNotEmpty()
                val allShown = shown.isNotEmpty() && shown.all { it.id in sel }
                Text(
                    "Выбрано: ${sel.size}", color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    style = TNum, maxLines = 1, modifier = Modifier.padding(end = 6.dp)
                )
                ActionIcon(
                    RayIcons.Check, if (allShown) "Снять выбор" else "Выбрать все показанные",
                    tint = if (allShown) c.accent else c.text
                ) {
                    picked = if (allShown) emptySet() else sel + shown.map { it.id }
                }
                ActionIcon(RayIcons.Refresh, "Проверить выбранные", enabled = any && !testing) {
                    scope.launch { Actions.testAll(sel) }
                }
                ActionIcon(RayIcons.Share, "Скопировать ссылки", enabled = any) {
                    clipboard.setText(AnnotatedString(Actions.export(sel)))
                    toast("Ссылки скопированы")
                }
                ActionIcon(RayIcons.Trash, "Удалить выбранные", tint = Bad, enabled = any) { confirmPicked = true }
                ActionIcon(RayIcons.Close, "Готово") { picked = null }
            } else {
                if (testing) {
                    // a stopped check keeps everything it has found so far
                    ActionIcon(RayIcons.Close, "Остановить проверку", tint = Bad) { Actions.stopTests() }
                } else {
                    ActionIcon(RayIcons.Refresh, "Проверить все") { scope.launch { Actions.testAll() } }
                }
                Box {
                    ActionIcon(RayIcons.Sort, "Сортировка") { sortOpen = true }
                    Menu(sortOpen, { sortOpen = false }) {
                        SSort.entries.forEach { s ->
                            DropdownMenuItem(
                                modifier = menuHighlight(c, s == sort),
                                text = { Text(s.title, fontSize = 15.sp) },
                                trailingIcon = {
                                    if (s == sort) Icon(RayIcons.Check, contentDescription = null, tint = c.text, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    sort = s
                                    Repo.settings.sortMode = s.ordinal
                                    sortOpen = false
                                }
                            )
                        }
                    }
                }
                Box {
                    ActionIcon(RayIcons.More, "Меню") { menuOpen = true }
                    Menu(menuOpen, { menuOpen = false }) {
                        MItem(RayIcons.Clipboard, "Импорт из буфера") {
                            menuOpen = false
                            pasteAction()
                        }
                        MItem(RayIcons.Plus, "Добавить подписку") {
                            menuOpen = false
                            addSubOpen = true
                        }
                        MItem(RayIcons.Download, "Обновить подписки") {
                            menuOpen = false
                            scope.launch { Actions.updateAllSubs(false) }
                        }
                        MItem(RayIcons.Bolt, "Лучший сервер") {
                            menuOpen = false
                            scope.launch {
                                val b = Actions.pickBest()
                                if (b == null) {
                                    toast("Нет рабочих серверов")
                                } else {
                                    Repo.select(b.id)
                                    toast("Лучший: ${b.cleanName()} (${b.delay} ms)")
                                    if (VpnState.isConnected) RayVpnService.switchServer()
                                }
                            }
                        }
                        MItem(RayIcons.Share, "Скопировать все ссылки") {
                            menuOpen = false
                            clipboard.setText(AnnotatedString(Actions.exportAll()))
                            toast("Ссылки скопированы")
                        }
                        if (servers.isNotEmpty()) {
                            MItem(RayIcons.Check, "Выбрать несколько") {
                                menuOpen = false
                                picked = emptySet()
                            }
                        }
                        if (!testing && parts.isNotEmpty()) {
                            Text(
                                "ПРОВЕРИТЬ ЧАСТЬ СПИСКА", color = c.hint, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp)
                            )
                            parts.forEach { (title, ids) ->
                                MItem(RayIcons.Refresh, title) {
                                    menuOpen = false
                                    scope.launch { Actions.testAll(ids) }
                                }
                            }
                        }
                        Text(
                            "СПОСОБ ПИНГА", color = c.hint, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp)
                        )
                        val pm = Repo.settings.pingMode
                        listOf("HTTP через ядро", "TCP", "ICMP").forEachIndexed { i, n ->
                            val on = when (i) {
                                0 -> pm == 0 || pm == 1
                                1 -> pm == 2
                                else -> pm == 3
                            }
                            DropdownMenuItem(
                                modifier = menuHighlight(c, on),
                                text = { Text(n, fontSize = 15.sp) },
                                trailingIcon = {
                                    if (on) Icon(RayIcons.Check, contentDescription = null, tint = c.text, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    menuOpen = false
                                    Repo.settings.pingMode = when (i) {
                                        0 -> if (pm == 1) 1 else 0
                                        1 -> 2
                                        else -> 3
                                    }
                                    scope.launch { Actions.testAll() }
                                }
                            )
                        }
                        MItem(RayIcons.Clock, "Сбросить результаты") {
                            menuOpen = false
                            if (testing) toast("Сначала остановите проверку") else confirmReset = true
                        }
                        MItem(RayIcons.Trash, "Удалить нерабочие", color = Bad) {
                            menuOpen = false
                            confirmDead = true
                        }
                    }
                }
            }
        },
        overlay = {
            if (servers.isNotEmpty()) {
                Box(
                    Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 16.dp, bottom = if (ui.tabLabels) 80.dp else 74.dp)
                        .shadow(12.dp, c.pill)
                ) {
                    PillButton(
                        when (vpn.state) {
                            ConnState.CONNECTED -> "Отключить"
                            ConnState.CONNECTING -> "Подключение…"
                            ConnState.STOPPING -> "Отключение…"
                            ConnState.STOPPED -> "Подключить"
                        },
                        onClick = onToggle,
                        primary = vpn.state == ConnState.STOPPED,
                        enabled = !busy,
                        icon = RayIcons.Power
                    )
                }
            }
        }
    ) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = top, bottom = bottom)) {
            item(key = "title") {
                ScreenTitle(
                    "Серверы",
                    "${servers.size} всего · ${counts[SFilter.WORKING] ?: 0} рабочих · ${sort.title.lowercase()}"
                )
            }
            item(key = "search") {
                InputField(
                    value = query,
                    onValueChange = { ServerListState.query = it },
                    placeholder = "Имя, IP или страна",
                    onCard = true,
                    leading = RayIcons.Search,
                    trailing = if (query.isNotEmpty()) {
                        {
                            Icon(
                                RayIcons.Close, contentDescription = "Очистить", tint = c.hint,
                                modifier = Modifier.size(18.dp).clip(CircleShape).clickable { ServerListState.query = "" }
                            )
                        }
                    } else null,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }
            item(key = "filters") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item(key = "country") {
                        Box {
                            Chip(
                                if (country.isEmpty()) "Страна" else (ExitIp.flagOf(country) + " " + ExitIp.countryName(country)).trim(),
                                selected = country.isNotEmpty(), small = true
                            ) { countryOpen = true }
                            Menu(countryOpen, { countryOpen = false }) {
                                Text(
                                    "ПО РЕАЛЬНОМУ IP", color = c.hint, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp)
                                )
                                DropdownMenuItem(
                                    modifier = menuHighlight(c, country.isEmpty()),
                                    text = { Text("Все страны", fontSize = 15.sp) },
                                    trailingIcon = {
                                        if (country.isEmpty()) Icon(RayIcons.Check, contentDescription = null, tint = c.text, modifier = Modifier.size(18.dp))
                                    },
                                    onClick = {
                                        countryOpen = false
                                        ServerListState.country = ""
                                    }
                                )
                                countries.forEach { (cc, n) ->
                                    DropdownMenuItem(
                                        modifier = menuHighlight(c, cc == country),
                                        text = { Text((ExitIp.flagOf(cc) + "  " + ExitIp.countryName(cc)).trim(), fontSize = 15.sp) },
                                        trailingIcon = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("$n", color = c.hint, fontSize = 13.sp, style = TNum)
                                                if (cc == country) {
                                                    Spacer(Modifier.width(8.dp))
                                                    Icon(RayIcons.Check, contentDescription = null, tint = c.text, modifier = Modifier.size(18.dp))
                                                }
                                            }
                                        },
                                        onClick = {
                                            countryOpen = false
                                            ServerListState.country = cc
                                        }
                                    )
                                }
                            }
                        }
                    }
                    items(SFilter.entries.toList()) { f ->
                        Chip(f.title, selected = filter == f, small = true, count = counts[f] ?: 0) { ServerListState.filter = f }
                    }
                }
            }
            if (testing) {
                item(key = "progress") {
                    Row(
                        Modifier.animateItem().padding(start = 20.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            SlimProgress(if (prog.second == 0) 0f else prog.first.toFloat() / prog.second)
                            Text(
                                "Проверка ${prog.first} из ${prog.second} · рабочих $answered" + if (ui.dev) " · ${Actions.modeLabel()}" else "",
                                color = c.hint, fontSize = 12.sp, style = TNum, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        MiniAction(RayIcons.Close, "Стоп", Bad) { Actions.stopTests() }
                    }
                }
            }
            if (del != null) {
                item(key = "undo") { UndoRow(del, Modifier.animateItem()) }
            }
            if (servers.isEmpty()) {
                item(key = "empty") { EmptyServers(onPaste = pasteAction, onAddSub = { addSubOpen = true }) }
            } else {
                if (filter == SFilter.ALL && query.isBlank() && country.isEmpty() && subs.isNotEmpty()) {
                    item(key = "subs") {
                        if (subs.size == 1) {
                            SubInfoCard(subs.first(), Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                        } else {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(subs, key = { it.id }) { sub -> SubInfoCard(sub, Modifier.width(290.dp)) }
                            }
                        }
                    }
                    item(key = "gap") { Spacer(Modifier.height(8.dp)) }
                }
                if (shown.isEmpty()) {
                    item(key = "nothing") {
                        Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            IconTile(RayIcons.Filter, c.hint, 44.dp, 20.dp)
                            Spacer(Modifier.height(10.dp))
                            Text("Под этот фильтр серверов нет", color = c.hint, fontSize = 14.sp)
                        }
                    }
                } else {
                    item(key = "top-line") { Hairline(0.dp) }
                }
                items(shown, key = { it.id }) { s ->
                    ServerRow(
                        s = s,
                        selected = s.id == selectedId,
                        active = connected && vpn.serverId == s.id,
                        testing = s.id in busyIds,
                        picked = sel?.contains(s.id),
                        modifier = Modifier.animateItem(),
                        onClick = {
                            if (sel != null) {
                                picked = if (s.id in sel) sel - s.id else sel + s.id
                            } else {
                                Repo.select(s.id)
                                if (connected && vpn.serverId != s.id) RayVpnService.switchServer()
                            }
                        },
                        // a long press starts picking with this row
                        onLongClick = { if (sel == null) picked = setOf(s.id) },
                        onInfo = { onOpen(s.id) },
                        onFav = { Repo.toggleFavorite(s.id) },
                        onTest = { scope.launch { Actions.testOne(s.id, save = true) } }
                    )
                }
            }
        }
    }

    if (addSubOpen) {
        AddSubDialog(
            onDismiss = { addSubOpen = false },
            onAdd = { url, name ->
                addSubOpen = false
                scope.launch { Actions.addSubscription(url, name) }
            }
        )
    }
    if (confirmDead) {
        val n = servers.count { it.isDead }
        AlertDialog(
            onDismissRequest = { confirmDead = false },
            containerColor = c.surface,
            shape = c.shape(24.dp),
            title = { Text("Удалить нерабочие?", color = c.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
            text = { Text("Будет удалено серверов: $n. Сразу после удаления их можно вернуть; серверы из подписок вернутся и при следующем обновлении.", color = c.hint) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDead = false
                    // the undo row tells how many are gone
                    if (Actions.removeDead() == 0) toast("Нерабочих серверов нет")
                }) { Text("Удалить", color = Bad) }
            },
            dismissButton = { TextButton(onClick = { confirmDead = false }) { Text("Отмена", color = c.hint) } }
        )
    }
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            containerColor = c.surface,
            shape = c.shape(24.dp),
            title = { Text("Сбросить результаты?", color = c.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
            text = { Text("Пинг, стабильность и реальный выход всех серверов очистятся. Сами серверы и избранное останутся.", color = c.hint) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    Repo.resetTests()
                    toast("Результаты сброшены")
                }) { Text("Сбросить", color = Bad) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Отмена", color = c.hint) } }
        )
    }
    if (confirmPicked && sel != null) {
        AlertDialog(
            onDismissRequest = { confirmPicked = false },
            containerColor = c.surface,
            shape = c.shape(24.dp),
            title = { Text("Удалить выбранные?", color = c.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
            text = { Text("Будет удалено серверов: ${sel.size}. Сразу после удаления их можно вернуть.", color = c.hint) },
            confirmButton = {
                TextButton(onClick = {
                    confirmPicked = false
                    Repo.remove(sel)
                    picked = null
                }) { Text("Удалить", color = Bad) }
            },
            dismissButton = { TextButton(onClick = { confirmPicked = false }) { Text("Отмена", color = c.hint) } }
        )
    }
}

/** Shown for a while after a delete: one tap puts everything back where it stood. */
@Composable
private fun UndoRow(d: Deleted, modifier: Modifier = Modifier) {
    val c = ray
    LaunchedEffect(d) {
        delay(UNDO_MS)
        Repo.forgetDeleted(d)
    }
    val text = when {
        d.subs.isNotEmpty() -> "Удалена подписка, серверов: ${d.servers.size}"
        d.servers.size == 1 -> "Удалён: " + d.servers[0].second.cleanName()
        else -> "Удалено серверов: ${d.servers.size}"
    }
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).card(c)
            .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, color = c.text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        MiniAction(RayIcons.Refresh, "Вернуть", c.accent) {
            if (Repo.undoDelete()) toast("Удаление отменено")
        }
    }
}

/**
 * One server = one list row: flag, name, meta line, latency. Rows sit edge to edge with hairlines;
 * the selected one gets a tinted background and an accent bar, the live one a green bar.
 */
@Composable
fun ServerCard(
    s: Server,
    selected: Boolean,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onInfo: () -> Unit,
    onFav: () -> Unit,
    onTest: () -> Unit,
) {
    ServerRow(
        s = s, selected = selected, active = active, testing = false, picked = null, modifier = modifier,
        onClick = onClick, onLongClick = null, onInfo = onInfo, onFav = onFav, onTest = onTest
    )
}

/**
 * The row behind [ServerCard], with what the list needs on top. [testing]: this server is being checked right now.
 * [picked]: null in the usual list; while rows are being picked, whether this one is.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ServerRow(
    s: Server,
    selected: Boolean,
    active: Boolean,
    testing: Boolean,
    picked: Boolean?,
    modifier: Modifier,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    onInfo: () -> Unit,
    onFav: () -> Unit,
    onTest: () -> Unit,
) {
    val c = ray
    val ui = look
    val compact = ui.compact
    val bar = when {
        active -> Good
        selected -> c.accent
        else -> Color.Transparent
    }
    val flag = if (compact) 28.dp else 34.dp
    val vPad = if (compact) 8.dp else 11.dp
    Box(
        modifier
            .fillMaxWidth()
            .background(if (selected || active || picked == true) c.accent.copy(alpha = if (c.dark) 0.07f else 0.05f) else Color.Transparent)
            .bottomLine(c.stroke, 16.dp + flag + 12.dp)
            .combinedClickable(onLongClick = onLongClick, onClick = onClick)
    ) {
        Box(Modifier.align(Alignment.CenterStart).width(2.dp).height(flag).background(bar))
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = vPad, bottom = vPad),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (picked != null) {
                CheckCircle(picked)
                Spacer(Modifier.width(12.dp))
            }
            FlagBox(s.realFlag(), flag)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    s.cleanName(), color = c.text, fontSize = if (compact) 14.sp else 15.sp,
                    fontWeight = if (selected || active) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                val meta = buildList {
                    if (s.exitIp.isNotEmpty()) add(s.exitIp)
                    add(s.protocolLabel().lowercase())
                    add(s.network)
                    if (!compact) add(s.securityLabel().lowercase())
                    if (ui.dev && s.tcpPing >= 0) add("tcp ${s.tcpPing}")
                    val st = s.stability()
                    if (st >= 0) add("$st%")
                    // TCP and ICMP numbers don't compare with the real latency: say which one this is
                    if (s.pingKind != 0 && s.delay >= 0) add(if (s.pingKind == 1) "пинг tcp" else "пинг icmp")
                }
                Text(
                    meta.joinToString(" · "), color = c.hint, fontSize = 12.sp, style = TNum,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (!compact && s.isFake()) {
                    Text(
                        "в названии " + ExitIp.countryName(s.claimedCountry()) + ", выход: " + ExitIp.countryName(s.exitCc),
                        color = Mid, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                if (!compact && s.isDead && s.lastError.isNotEmpty()) {
                    Text(
                        s.lastError, color = Bad, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
            Row(
                Modifier.clip(c.shape(12.dp)).bounceClick(enabled = picked == null && !testing, onClick = onTest)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (testing) {
                    val angle = spinAngle(800)
                    Icon(
                        RayIcons.Refresh, contentDescription = "Проверяю", tint = c.hint,
                        modifier = Modifier.size(16.dp).graphicsLayer { rotationZ = angle.value }
                    )
                } else {
                    SignalBars(s.delay)
                    Spacer(Modifier.width(8.dp))
                    LatencyText(s.delay, if (compact) 14.sp else 15.sp)
                }
            }
            if (picked == null) {
                val favFx = rememberIconFx()
                Box(
                    Modifier.size(34.dp).clip(CircleShape).clickable {
                        onFav()
                        favFx.fire(null)
                    },
                    contentAlignment = Alignment.Center
                ) {
                    // the star fills up from the bottom (or drains) and squeezes once
                    LiveIcon(
                        if (s.favorite) RayIcons.StarFilled else RayIcons.Star,
                        if (s.favorite) Yellow else c.hint.copy(alpha = 0.45f),
                        Modifier.size(17.dp),
                        contentDescription = "Избранное",
                        play = favFx.plays,
                        motion = LocalUi.current.motion
                    )
                }
                Box(
                    Modifier.size(30.dp).clip(CircleShape).clickable(onClick = onInfo),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(RayIcons.Chevron, contentDescription = "Подробнее", tint = c.hint.copy(alpha = 0.7f), modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
fun SubInfoCard(sub: Subscription, modifier: Modifier = Modifier) {
    val c = ray
    val now = System.currentTimeMillis()
    val used = sub.upload + sub.download
    Column(modifier.fillMaxWidth().card(c).padding(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(RayIcons.Package, contentDescription = null, tint = c.hint, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    sub.name.ifEmpty { "Подписка" }, color = c.text, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${sub.serverCount} серверов · обновлена ${Fmt.ago(sub.lastUpdated)}",
                    color = c.hint, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (sub.total > 0) {
            val frac = used.toFloat() / sub.total.toFloat()
            SlimProgress(frac, Modifier.padding(top = 10.dp, bottom = 6.dp), color = if (frac > 0.9f) Bad else c.accent)
            Text(
                "${Fmt.bytes(used)} из ${Fmt.bytes(sub.total)} · осталось ${Fmt.bytes((sub.total - used).coerceAtLeast(0))}",
                color = c.hint, fontSize = 12.sp, style = TNum, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        } else if (used > 0) {
            Text("Трафик: ${Fmt.bytes(used)} · без лимита", color = c.hint, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
        if (sub.expire > 0) {
            val days = (sub.expire * 1000 - now) / 86_400_000L
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(RayIcons.Clock, contentDescription = null, tint = if (days < 3) Bad else c.hint, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(5.dp))
                Text(
                    if (days >= 0) "до ${Fmt.date(sub.expire * 1000)} · осталось $days дн." else "истекла ${Fmt.date(sub.expire * 1000)}",
                    color = if (days < 3) Bad else c.hint, fontSize = 12.sp, maxLines = 1
                )
            }
        }
        if (sub.announce.isNotBlank()) {
            Text(sub.announce, color = c.text, fontSize = 12.5.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun EmptyServers(onPaste: () -> Unit, onAddSub: () -> Unit) {
    val c = ray
    Column(
        Modifier.appear(0).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).card(c).padding(20.dp)
    ) {
        IconTile(RayIcons.Servers, c.hint, 40.dp, 20.dp)
        Spacer(Modifier.height(14.dp))
        Text("Серверов пока нет", color = c.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(
            "Добавьте подписку или вставьте ссылки vless, vmess, trojan, ss, hy2. Подходят те же подписки, что и для Happ.",
            color = c.hint, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Start
        )
        Spacer(Modifier.height(18.dp))
        PillButton("Добавить подписку", onClick = onAddSub, primary = true, icon = RayIcons.Plus, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        PillButton("Вставить из буфера", onClick = onPaste, icon = RayIcons.Clipboard, modifier = Modifier.fillMaxWidth())
    }
}
