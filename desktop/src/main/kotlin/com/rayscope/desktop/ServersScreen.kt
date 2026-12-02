package com.rayscope.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rayscope.fluid.LiveIcon
import com.rayscope.sub.ExitIp
import kotlinx.coroutines.delay

val SORT_NAMES = listOf("Как в подписке", "По пингу", "По имени", "По стабильности")
private val FILTERS = listOf("Все", "Рабочие", "Нерабочие", "Не проверены", "Избранные")

/** How long the bar that puts deleted servers back stays on the screen. */
private const val UNDO_MS = 10_000L

fun mask(v: String): String = if (v.length <= 12) v else v.take(6) + "…" + v.takeLast(4)

@Composable
fun ServersScreen() {
    val p = pal
    val servers by Store.servers.collectAsState()
    val subs by Store.subs.collectAsState()
    val selId by Store.selectedId.collectAsState()
    val prefs by Store.prefs.collectAsState()
    val st by Engine.status.collectAsState()
    val testing by Actions.testing.collectAsState()
    val updating by Actions.updating.collectAsState()
    val prog by Actions.progress.collectAsState()
    val runKind by Actions.running.collectAsState()
    val answered by Actions.answered.collectAsState()
    val busyIds by Actions.testingIds.collectAsState()
    val deleted by Store.deleted.collectAsState()

    // search, filters, the open server and the picked rows live in ServerView, not in this screen
    val query by ServerView.query.collectAsState()
    val filterRaw by ServerView.filter.collectAsState()
    val country by ServerView.country.collectAsState()
    val openId by ServerView.openId.collectAsState()
    val pickedRaw by ServerView.picked.collectAsState()

    var menu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var addSub by remember { mutableStateOf(false) }
    var confirmDead by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmPicked by remember { mutableStateOf(false) }
    var countryMenu by remember { mutableStateOf(false) }

    // search and filters wait for the next visit of the tab; the open server and the picked rows don't
    DisposableEffect(Unit) {
        onDispose {
            ServerView.openId.value = null
            ServerView.picked.value = null
        }
    }

    val filter = filterRaw.coerceIn(0, FILTERS.size - 1)
    val sortMode = prefs.sortMode.coerceIn(0, SORT_NAMES.size - 1)
    val shown = remember(servers, query, filter, sortMode, country) {
        val q = query.trim().lowercase()
        var l = servers.filter { s ->
            when (filter) {
                1 -> s.isWorking
                2 -> s.isDead
                3 -> s.isUntested
                4 -> s.favorite
                else -> true
            }
        }
        // the real exit country once a check found it, the one from the name until then
        if (country.isNotEmpty()) l = l.filter { it.realCountry() == country }
        if (q.isNotEmpty()) {
            l = l.filter {
                it.name.lowercase().contains(q) || it.address.lowercase().contains(q) || it.protocol.contains(q) ||
                    ExitIp.matches(q, it.exitIp, it.realCountry())
            }
        }
        when (sortMode) {
            1 -> l.sortedWith(compareBy<Server>({ if (it.isWorking) 0 else if (it.isUntested) 1 else 2 }, { it.delay }))
            2 -> l.sortedBy { it.cleanName().lowercase() }
            3 -> l.sortedByDescending { it.stability() }
            else -> l
        }
    }
    val counts = listOf(
        servers.size,
        servers.count { it.isWorking },
        servers.count { it.isDead },
        servers.count { it.isUntested },
        servers.count { it.favorite },
    )
    val countries = remember(servers) {
        servers.groupingBy { it.realCountry() }.eachCount().filterKeys { it.length == 2 }.toList().sortedByDescending { it.second }
    }
    val effSel = selId ?: servers.firstOrNull()?.id
    val open = openId?.let { id -> servers.firstOrNull { it.id == id } }
    // ids of servers that are gone drop out of the picked set by themselves
    val allIds = remember(servers) { servers.map { it.id }.toSet() }
    val sel: Set<String>? = pickedRaw?.intersect(allIds)
    // parts of the list the menu offers to ping on their own: what is shown, favourites, every subscription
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

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(start = PAGE_PAD, end = PAGE_PAD, top = PAGE_TOP)) {
            Header("Серверы", "Всего " + servers.size + " · рабочих " + counts[1]) {
                IconBtn(Ico.Clipboard, "Вставить из буфера", { Actions.go { Actions.importText(Clip.paste()) } })
                IconBtn(Ico.Plus, "Добавить подписку", { addSub = true })
                Spacer(Modifier.width(4.dp))
                if (testing) {
                    // a stopped check keeps everything it has found so far
                    Btn("Стоп", { Actions.stopTests() }, color = Bad, icon = Ico.Close)
                } else {
                    Btn(
                        if (prefs.pingMode == 0) "Пинг" else "Пинг " + Tester.KINDS[prefs.pingMode.coerceIn(0, 2)],
                        { Actions.go { Actions.pingAll() } }, primary = true, icon = Ico.Bolt,
                        enabled = servers.isNotEmpty()
                    )
                }
                Box {
                    IconBtn(Ico.More, "Ещё", { menu = true })
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        MenuItem("Обновить подписки", Ico.Refresh) {
                            menu = false
                            Actions.go { Actions.updateAllSubs(silent = false) }
                        }
                        MenuItem("Скопировать все ссылки", Ico.Copy) {
                            menu = false
                            Clip.copy(Actions.exportAll())
                            Notice.show("Ссылки скопированы")
                        }
                        MenuItem("Удалить нерабочие", Ico.Trash) {
                            menu = false
                            confirmDead = true
                        }
                        if (servers.isNotEmpty()) {
                            MenuItem("Выбрать несколько", Ico.Check) {
                                menu = false
                                ServerView.picked.value = emptySet()
                            }
                        }
                        if (!testing && parts.isNotEmpty()) {
                            Line()
                            Caps("Пинг части списка", Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp))
                            parts.forEach { (title, ids) ->
                                MenuItem(title, Ico.Bolt) {
                                    menu = false
                                    Actions.go { Actions.pingAll(ids = ids) }
                                }
                            }
                        }
                        Line()
                        Caps("Способ пинга", Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp))
                        Tester.KIND_NAMES.forEachIndexed { i, n ->
                            CheckItem(n, i == prefs.pingMode) {
                                menu = false
                                Store.setPrefs { it.copy(pingMode = i) }
                                Actions.go { Actions.pingAll(i) }
                            }
                        }
                        Line()
                        MenuItem("Сбросить результаты", Ico.Clock) {
                            menu = false
                            if (testing) Notice.show("Сначала остановите проверку") else confirmReset = true
                        }
                    }
                }
            }

            if (testing) {
                SlimProgress(if (prog.second > 0) prog.first.toFloat() / prog.second else 0f)
                Text(
                    "Проверяю " + prog.first + " из " + prog.second + " · " + (if (runKind == 0) "рабочих " else "отвечают ") + answered +
                        " · " + Tester.KINDS[runKind.coerceIn(0, 2)] + " · Esc: стоп",
                    color = p.hint, fontSize = 12.sp, style = TNum, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp, bottom = 12.dp)
                )
            }
            if (updating) {
                Text("Обновляю подписки…", color = p.hint, fontSize = 12.sp, modifier = Modifier.padding(bottom = 10.dp))
            }
            val del = deleted
            if (del != null) UndoBar(del)

            if (subs.isNotEmpty()) {
                val subScroll = rememberScrollState()
                Row(
                    Modifier.fillMaxWidth().mouseSideways(subScroll).horizontalScroll(subScroll),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    subs.forEach { sub -> SubCard(sub, servers.count { it.subId == sub.id }, updating) }
                }
                // the gap under the cards is the scrollbar track, so nothing below moves when it shows up
                Box(Modifier.fillMaxWidth().height(14.dp), contentAlignment = Alignment.Center) {
                    RowScrollbar(subScroll)
                }
            }

            if (servers.isEmpty()) {
                EmptyServers { addSub = true }
            } else {
                Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Field(query, { ServerView.query.value = it }, "Имя, IP или страна", Modifier.weight(1f), leading = Ico.Search, onCard = false)
                    Spacer(Modifier.width(6.dp))
                    Box {
                        IconBtn(Ico.Sort, "Сортировка: " + SORT_NAMES[sortMode], { sortMenu = true }, size = 36.dp)
                        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            SORT_NAMES.forEachIndexed { i, n ->
                                CheckItem(n, i == sortMode) {
                                    sortMenu = false
                                    Store.setPrefs { it.copy(sortMode = i) }
                                }
                            }
                        }
                    }
                }
                val chipScroll = rememberScrollState()
                Row(
                    Modifier.fillMaxWidth().mouseSideways(chipScroll).horizontalScroll(chipScroll).padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box {
                        RChip(if (country.isEmpty()) "Страна" else ExitIp.countryName(country), country.isNotEmpty(), icon = Ico.Globe) {
                            countryMenu = true
                        }
                        DropdownMenu(expanded = countryMenu, onDismissRequest = { countryMenu = false }) {
                            Caps("По реальному IP, где он уже известен", Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp))
                            CheckItem("Все страны", country.isEmpty()) {
                                countryMenu = false
                                ServerView.country.value = ""
                            }
                            countries.forEach { (cc, n) ->
                                CountryItem(cc, n, cc == country) {
                                    countryMenu = false
                                    ServerView.country.value = cc
                                }
                            }
                        }
                    }
                    FILTERS.forEachIndexed { i, f ->
                        RChip(f, filter == i, counts[i], icon = if (i == 4) Ico.StarFilled else null) { ServerView.filter.value = i }
                    }
                }
                if (sel != null) {
                    PickBar(sel, shown, servers, testing) { confirmPicked = true }
                }
                if (shown.isEmpty()) {
                    Text("Ничего не найдено", color = p.hint, fontSize = 14.sp, modifier = Modifier.padding(top = 30.dp).fillMaxWidth(), textAlign = TextAlign.Center)
                } else {
                    val listState = rememberLazyListState()
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            state = listState,
                            contentPadding = PaddingValues(bottom = TAB_SPACE),
                            verticalArrangement = Arrangement.spacedBy(if (prefs.compact) 4.dp else 8.dp)
                        ) {
                            items(shown, key = { it.id }) { s ->
                                val here = st.serverId == s.id
                                ServerRow(
                                    s = s,
                                    selected = s.id == effSel,
                                    live = here && st.state == ConnState.CONNECTED,
                                    connecting = here && st.state == ConnState.CONNECTING,
                                    compact = prefs.compact,
                                    dev = prefs.dev,
                                    testingAll = testing,
                                    testingOne = s.id in busyIds,
                                    pick = sel?.contains(s.id),
                                    onClick = {
                                        if (sel != null) {
                                            ServerView.picked.value = if (s.id in sel) sel - s.id else sel + s.id
                                        } else {
                                            pickServer(s.id)
                                            ServerView.openId.value = s.id
                                        }
                                    }
                                )
                            }
                        }
                        ListScrollbar(listState)
                    }
                }
            }
        }
        if (open != null) {
            Box(Modifier.fillMaxSize().background(p.side)) {
                DetailPanel(open, subs, prefs.dev, st, open.id in busyIds) { ServerView.openId.value = null }
            }
        }
    }

    if (addSub) AddSubDialog { addSub = false }
    if (confirmDead) {
        val n = servers.count { it.isDead }
        ConfirmDialog(
            "Удалить нерабочие?",
            "Будет удалено серверов: $n. Непроверенные останутся. Сразу после удаления их можно вернуть.",
            "Удалить",
            onConfirm = {
                confirmDead = false
                // the undo bar tells how many are gone
                if (Actions.removeDead() == 0) Notice.show("Нерабочих серверов нет")
            },
            onDismiss = { confirmDead = false }
        )
    }
    if (confirmReset) {
        ConfirmDialog(
            "Сбросить результаты?",
            "Пинг, стабильность и реальный выход всех серверов очистятся. Сами серверы и избранное останутся.",
            "Сбросить",
            onConfirm = {
                confirmReset = false
                Store.resetTests()
                Notice.show("Результаты сброшены")
            },
            onDismiss = { confirmReset = false }
        )
    }
    if (confirmPicked && sel != null) {
        ConfirmDialog(
            "Удалить выбранные?",
            "Будет удалено серверов: " + sel.size + ". Сразу после удаления их можно вернуть.",
            "Удалить",
            onConfirm = {
                confirmPicked = false
                Store.remove(sel)
                ServerView.picked.value = null
            },
            onDismiss = { confirmPicked = false }
        )
    }
}

@Composable
private fun MenuItem(text: String, icon: ImageVector, dev: Boolean = false, onClick: () -> Unit) {
    val p = pal
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    DropdownMenuItem(
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (dev) {
                    Spacer(Modifier.width(8.dp))
                    DevTag()
                }
            }
        },
        onClick = onClick,
        leadingIcon = { LiveIcon(icon, p.hint, Modifier.size(16.dp), hover = hovered) },
        interactionSource = src,
    )
}

@Composable
private fun CheckItem(text: String, checked: Boolean, onClick: () -> Unit) {
    val p = pal
    DropdownMenuItem(
        text = { Text(text, fontSize = 14.sp, fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal) },
        onClick = onClick,
        leadingIcon = {
            Box(Modifier.size(16.dp)) {
                if (checked) LiveIcon(Ico.Check, p.accent, Modifier.size(16.dp), appear = true)
            }
        }
    )
}

@Composable
private fun CountryItem(cc: String, count: Int, checked: Boolean, onClick: () -> Unit) {
    val p = pal
    DropdownMenuItem(
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    ExitIp.countryName(cc), fontSize = 14.sp, fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(10.dp))
                Text(count.toString(), color = p.hint, fontSize = 12.5.sp, style = TNum)
            }
        },
        onClick = onClick,
        leadingIcon = { FlagBox(cc, 20.dp) },
        trailingIcon = {
            Box(Modifier.size(16.dp)) {
                if (checked) LiveIcon(Ico.Check, p.accent, Modifier.size(16.dp), appear = true)
            }
        }
    )
}

/** Shown for a while after a delete: one click puts everything back where it stood. */
@Composable
private fun UndoBar(d: Deleted) {
    val p = pal
    LaunchedEffect(d) {
        delay(UNDO_MS)
        Store.forgetDeleted(d)
    }
    val text = when {
        d.subs.isNotEmpty() -> "Удалена подписка, серверов: " + d.servers.size
        d.servers.size == 1 -> "Удалён: " + d.servers[0].second.cleanName()
        else -> "Удалено серверов: " + d.servers.size
    }
    Row(
        Modifier.fillMaxWidth().padding(bottom = 10.dp).card(p, 14.dp).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, color = p.text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Btn("Вернуть", {
            if (Store.undoDelete()) Notice.show("Удаление отменено")
        }, icon = Ico.Repeat)
        IconBtn(Ico.Close, "Скрыть", { Store.forgetDeleted(d) }, size = 30.dp)
    }
}

/** Bulk actions for the picked rows. */
@Composable
private fun PickBar(sel: Set<String>, shown: List<Server>, servers: List<Server>, testing: Boolean, onDelete: () -> Unit) {
    val p = pal
    val any = sel.isNotEmpty()
    val allShown = shown.isNotEmpty() && shown.all { it.id in sel }
    val allFav = any && servers.none { it.id in sel && !it.favorite }
    Row(
        Modifier.fillMaxWidth().padding(bottom = 10.dp).card(p, 14.dp, p.accent.copy(alpha = 0.5f))
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "Выбрано: " + sel.size, color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, style = TNum, modifier = Modifier.weight(1f)
        )
        Btn(if (allShown) "Снять" else "Все", {
            ServerView.picked.value = if (allShown) emptySet() else sel + shown.map { it.id }
        }, color = p.hint)
        IconBtn(Ico.Bolt, "Пинг выбранных", { Actions.go { Actions.pingAll(ids = sel) } }, enabled = any && !testing, size = 30.dp)
        IconBtn(Ico.Copy, "Скопировать ссылки", {
            Clip.copy(Actions.export(sel))
            Notice.show("Ссылки скопированы")
        }, enabled = any, size = 30.dp)
        IconBtn(
            if (allFav) Ico.StarFilled else Ico.Star, "Избранное", { Store.setFavorite(sel, !allFav) },
            tint = if (allFav) Yellow else Color.Unspecified, enabled = any, size = 30.dp
        )
        IconBtn(Ico.Trash, "Удалить выбранные", onDelete, tint = Bad, enabled = any, size = 30.dp)
        IconBtn(Ico.Close, "Готово", { ServerView.picked.value = null }, size = 30.dp)
    }
}

/** Check mark of a row while rows are being picked. */
@Composable
private fun PickMark(on: Boolean) {
    val p = pal
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier.size(18.dp).clip(shape).background(if (on) p.accent else Color.Transparent)
            .border(1.5.dp, if (on) p.accent else p.hint.copy(alpha = 0.6f), shape),
        contentAlignment = Alignment.Center
    ) {
        if (on) Icon(Ico.Check, contentDescription = null, tint = p.onAccent, modifier = Modifier.size(12.dp))
    }
}

/** [pick]: null in the usual list; while rows are being picked, whether this one is. */
@Composable
private fun ServerRow(
    s: Server,
    selected: Boolean,
    live: Boolean,
    connecting: Boolean,
    compact: Boolean,
    dev: Boolean,
    testingAll: Boolean,
    testingOne: Boolean,
    pick: Boolean?,
    onClick: () -> Unit,
) {
    val p = pal
    val src = remember { MutableInteractionSource() }
    val hover by src.collectIsHoveredAsState()
    val border = when {
        pick == true -> p.accent.copy(alpha = 0.8f)
        live -> Good.copy(alpha = 0.6f)
        selected -> p.accent.copy(alpha = 0.6f)
        hover -> p.faint
        else -> p.stroke
    }
    Row(
        Modifier.fillMaxWidth().card(p, 14.dp, border).hoverable(src).clickable(onClick = onClick).hand()
            .padding(start = 10.dp, end = 6.dp, top = if (compact) 6.dp else 10.dp, bottom = if (compact) 6.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (pick != null) {
            PickMark(pick)
            Spacer(Modifier.width(10.dp))
        }
        FlagBox(s.realCountry(), if (compact) 28.dp else 36.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    s.cleanName(), color = p.text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)
                )
                if (live) {
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(Good))
                } else if (connecting) {
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(Mid))
                }
            }
            if (!compact) {
                Spacer(Modifier.height(3.dp))
                val meta = buildList {
                    if (s.exitIp.isNotEmpty()) add(s.exitIp)
                    add(s.protocolLabel())
                    add(s.network.uppercase())
                    add(s.securityLabel())
                    if (dev && s.tcpPing >= 0) add("tcp " + s.tcpPing)
                    val stab = s.stability()
                    if (stab >= 0) add("$stab%")
                    // TCP and ICMP numbers don't compare with the real latency: say which one this is
                    if (s.pingKind != 0 && s.delay >= 0) add("пинг " + Tester.KINDS[s.pingKind.coerceIn(0, 2)])
                }.joinToString(" · ")
                Text(meta, color = p.hint, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TNum)
                if (s.isFake()) {
                    Text(
                        "В названии " + ExitIp.countryName(s.countryCode()) + ", выход: " + ExitIp.countryName(s.exitCc),
                        color = Mid, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                if (dev && s.isDead && s.lastError.isNotEmpty()) {
                    Text(s.lastError, color = Bad, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (pick == null) {
            IconBtn(
                if (s.favorite) Ico.StarFilled else Ico.Star, "Избранное", { Store.toggleFavorite(s.id) },
                tint = if (s.favorite) Yellow else if (hover) p.hint else Color.Transparent, size = 28.dp
            )
            Spacer(Modifier.width(2.dp))
        }
        SignalBars(s.delay)
        Box(
            Modifier.width(58.dp).clip(RoundedCornerShape(8.dp))
                .clickable(enabled = pick == null && !testingOne && !testingAll) {
                    // the spinner follows Actions.testingIds, so it is still there after the row scrolls away and back
                    Actions.go { Actions.testOne(s.id) }
                }.hand().padding(4.dp),
            contentAlignment = Alignment.CenterEnd
        ) {
            if (testingOne) {
                LiveIcon(Ico.Refresh, p.hint, Modifier.size(16.dp), busy = true)
            } else {
                LatencyText(s.delay, if (compact) 13.sp else 14.sp)
            }
        }
        if (pick == null) {
            Spacer(Modifier.width(2.dp))
            IconBtn(
                Ico.Power, if (live) "Отключить" else "Подключить",
                { if (live || connecting) Engine.disconnect() else connectTo(s.id) },
                tint = if (live || connecting) Bad else p.text, size = 32.dp
            )
        }
    }
}

@Composable
private fun SubCard(sub: Subscription, count: Int, updating: Boolean) {
    val p = pal
    var ask by remember { mutableStateOf(false) }
    Column(Modifier.width(260.dp).card(p, 16.dp).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(Ico.Link, p.accent, 30.dp, 16.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(sub.name.ifEmpty { "Подписка" }, color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("$count серв. · " + Fmt.ago(sub.lastUpdated), color = p.hint, fontSize = 12.sp, maxLines = 1)
            }
            IconBtn(Ico.Refresh, "Обновить", { Actions.go { Actions.updateSub(sub, silent = false) } }, enabled = !updating, size = 30.dp, busy = updating)
            IconBtn(Ico.Trash, "Удалить", { ask = true }, size = 30.dp)
        }
        if (sub.total > 0) {
            val used = sub.upload + sub.download
            Spacer(Modifier.height(10.dp))
            SlimProgress(used.toFloat() / sub.total)
            Text(Fmt.bytes(used) + " из " + Fmt.bytes(sub.total), color = p.hint, fontSize = 11.sp, style = TNum, modifier = Modifier.padding(top = 4.dp))
        }
        if (sub.expire > 0) {
            val days = (sub.expire * 1000 - System.currentTimeMillis()) / 86_400_000L
            Text(
                if (days >= 0) "Действует ещё $days дн" else "Подписка истекла",
                color = if (days < 3) Bad else p.hint, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
    if (ask) {
        ConfirmDialog(
            "Удалить подписку?",
            "Вместе с ней удалятся её серверы: $count. Сразу после удаления всё можно вернуть.",
            "Удалить",
            onConfirm = {
                ask = false
                Store.removeSub(sub.id)
            },
            onDismiss = { ask = false }
        )
    }
}

@Composable
private fun EmptyServers(onAddSub: () -> Unit) {
    val p = pal
    Column(Modifier.fillMaxWidth().padding(top = 36.dp, start = 8.dp, end = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        IconTile(Ico.Servers, p.accent, 64.dp, 30.dp)
        Spacer(Modifier.height(16.dp))
        Text("Серверов пока нет", color = p.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(
            "Скопируйте ссылку vless://, vmess://, trojan://, ss:// или hy2:// и нажмите «Вставить», либо добавьте подписку.",
            color = p.hint, fontSize = 13.sp, textAlign = TextAlign.Center, lineHeight = 19.sp,
            modifier = Modifier.widthIn(max = 440.dp).padding(top = 6.dp)
        )
        Spacer(Modifier.height(18.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Вставить из буфера", { Actions.go { Actions.importText(Clip.paste()) } }, primary = true, icon = Ico.Clipboard)
            Btn("Добавить подписку", onAddSub, icon = Ico.Plus)
        }
    }
}

@Composable
private fun AddSubDialog(onDismiss: () -> Unit) {
    val p = pal
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    val ok = url.trim().startsWith("http")
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Btn("Добавить", {
                val u = url
                val n = name
                onDismiss()
                Actions.go { Actions.addSubscription(u, n) }
            }, primary = true, enabled = ok)
        },
        dismissButton = { Btn("Отмена", onDismiss, color = p.hint) },
        title = { Text("Новая подписка", color = p.text, fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Ссылка из бота или панели (Marzban, 3x-ui, Remnawave)", color = p.hint, fontSize = 13.sp)
                Field(url, { url = it }, "https://…", Modifier.fillMaxWidth(), mono = true)
                Field(name, { name = it }, "Название (необязательно)", Modifier.fillMaxWidth())
            }
        },
        containerColor = p.surface,
        shape = RoundedCornerShape(20.dp),
    )
}

/** A key-value row whose value is copied by a click. */
@Composable
private fun KVCopy(k: String, v: String) {
    val p = pal
    Row(
        Modifier.fillMaxWidth().press {
            Clip.copy(v)
            Notice.show("Скопировано: $v")
        }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(k, color = p.hint, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(0.42f))
        Text(
            v, color = p.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
            maxLines = 2, overflow = TextOverflow.Ellipsis, style = TNum, modifier = Modifier.weight(0.58f)
        )
        Spacer(Modifier.width(8.dp))
        Icon(Ico.Copy, contentDescription = "Скопировать", tint = p.hint, modifier = Modifier.size(14.dp))
    }
}

/** [testing]: this server is being checked right now, from here or from its row in the list. */
@Composable
private fun DetailPanel(s: Server, subs: List<Subscription>, dev: Boolean, st: Status, testing: Boolean, onClose: () -> Unit) {
    val p = pal
    var confirm by remember(s.id) { mutableStateOf(false) }
    val live = st.serverId == s.id && st.state != ConnState.STOPPED
    ScrollColumn(
        PaddingValues(start = PAGE_PAD, end = PAGE_PAD, top = PAGE_TOP, bottom = TAB_SPACE),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FlagBox(s.realCountry(), 42.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.cleanName(), color = p.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(s.protocolLabel() + " · " + s.network.uppercase(), color = p.hint, fontSize = 12.sp)
            }
            IconBtn(Ico.Back, "Назад", onClose)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(
                if (live) "Отключить" else "Подключить",
                { if (live) Engine.disconnect() else connectTo(s.id) },
                Modifier.weight(1f), primary = !live, color = if (live) Bad else Color.Unspecified, icon = Ico.Power
            )
            Btn(
                if (testing) "Проверяю…" else "Проверить",
                {
                    // one server: the honest check through the core, which also finds the real exit
                    Actions.go { Actions.testOne(s.id, 0) }
                },
                Modifier.weight(1f), icon = Ico.Activity, enabled = !testing, busy = testing
            )
        }
        Section("Задержка") {
            KV(
                if (s.pingKind == 0) "Через ядро" else Tester.KIND_NAMES[s.pingKind.coerceIn(0, 2)],
                Fmt.ms(s.delay), delayColor(s.delay)
            )
            if (dev && s.pingKind != 1) KV("TCP", Fmt.ms(s.tcpPing), delayColor(s.tcpPing))
            val stab = s.stability()
            KV("Стабильность", if (stab < 0) "" else "$stab% (" + s.successCount + " из " + (s.successCount + s.failCount) + ")")
            KV("Проверен", Fmt.ago(s.lastTested))
            if (s.lastError.isNotEmpty()) KV("Ошибка", s.lastError, Bad)
        }
        Section(
            "Реальный выход",
            footer = if (s.exitIp.isEmpty()) "Узнаётся при проверке через ядро: нажмите «Проверить»"
            else "Этот адрес видят сайты, когда вы подключены к серверу. Нажмите на IP, чтобы скопировать"
        ) {
            if (s.exitIp.isEmpty()) {
                KV("IP", "ещё не проверяли")
            } else {
                val claimed = s.countryCode()
                KVCopy("IP", s.exitIp)
                KV("Страна", if (s.exitCc.isEmpty()) "не определена" else ExitIp.countryName(s.exitCc), if (s.isFake()) Mid else Color.Unspecified)
                if (claimed.isNotEmpty()) KV("В названии", ExitIp.countryName(claimed))
                KV("Проверен", Fmt.ago(s.exitAt))
                if (s.isFake()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Icon(Ico.Alert, contentDescription = null, tint = Mid, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Сервер подписан как " + ExitIp.countryName(claimed) + ", а сайты увидят " + ExitIp.countryName(s.exitCc),
                            color = p.text, fontSize = 13.sp, lineHeight = 18.sp
                        )
                    }
                }
            }
        }
        val source = subs.firstOrNull { it.id == s.subId }?.name?.ifEmpty { null } ?: "добавлен вручную"
        val sec = s.security.lowercase()
        Section("Параметры") {
            KV("Протокол", s.protocolLabel())
            val header = if (s.headerType.isNotEmpty() && s.headerType != "none") " · " + s.headerType else ""
            KV("Транспорт", s.network.uppercase() + header)
            KV("Защита", s.securityLabel(), if (sec == "tls" || sec == "reality") Good else Mid)
            if (s.sni.isNotEmpty()) KVCopy("SNI", s.sni)
            KV("Источник", source)
            if (s.outbound.isNotEmpty()) KV("Конфиг", "Xray JSON, как в подписке")
        }
        if (dev) {
            Section("Подробно", trailing = { DevTag() }) {
                KVCopy("Адрес", s.address + ":" + s.port)
                KVIf("ID / пароль", mask(s.uuid), mono = true)
                KVIf("Шифрование", s.method, mono = true)
                KVIf("Flow", s.flow, mono = true)
                if (s.host.isNotEmpty()) KVCopy("Host", s.host)
                KVIf("Path", s.path, mono = true)
                KVIf("Service", s.serviceName, mono = true)
                KVIf("Mode", s.mode, mono = true)
                KVIf("Fingerprint", s.fingerprint, mono = true)
                KVIf("ALPN", s.alpn, mono = true)
                KVIf("Public key", mask(s.publicKey), mono = true)
                KVIf("Short ID", s.shortId, mono = true)
                KVIf("SpiderX", s.spiderX, mono = true)
                if (s.insecure) KV("allowInsecure", "да", Bad)
            }
        }
        val w = s.warnings()
        if (w.isNotEmpty()) {
            Section("Предупреждения") {
                w.forEach { msg ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Icon(Ico.Alert, contentDescription = null, tint = Mid, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(msg, color = p.text, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Ссылка", {
                Clip.copy(s.rawLink)
                Notice.show("Ссылка скопирована")
            }, Modifier.weight(1f), icon = Ico.Copy, enabled = s.rawLink.isNotEmpty())
            if (dev) {
                Btn("JSON", {
                    Clip.copy(runCatching { XrayConfig.outbound(s, Store.prefs.value, false).toString(2) }.getOrDefault(""))
                    Notice.show("JSON скопирован")
                }, Modifier.weight(1f), icon = Ico.Copy, color = Purple)
            }
        }
        // ping, stability and the real exit of this server only
        val tested = !s.isUntested || s.exitIp.isNotEmpty() || s.successCount + s.failCount > 0
        Btn("Сбросить результаты", {
            Store.resetTests(setOf(s.id))
            Notice.show("Результаты сервера сброшены")
        }, Modifier.fillMaxWidth(), icon = Ico.Clock, enabled = tested && !testing)
        Btn("Удалить сервер", { confirm = true }, Modifier.fillMaxWidth(), color = Bad, icon = Ico.Trash)
    }
    if (confirm) {
        ConfirmDialog(
            "Удалить сервер?",
            s.cleanName(),
            "Удалить",
            onConfirm = {
                confirm = false
                onClose()
                Store.remove(setOf(s.id))
            },
            onDismiss = { confirm = false }
        )
    }
}
