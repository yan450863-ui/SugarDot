package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.remote.*
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.feature.settings.remoteStateText
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put

internal data class DesktopDrawer(
    val rows: List<DesktopRow>, val selected: String?, val loading: Boolean,
    val connection: RemoteState, val error: String?, val assistants: List<String>,
    val chooseFolder: (() -> Unit)? = null, val web: Boolean = false, val refresh: () -> Unit, val create: (String) -> Unit, val open: (DesktopRow) -> Unit,
)

/** List, never create or send, when the user opens or refreshes the sidebar. */
internal suspend fun readDesktopRows(assistants: Boolean, find: String? = null, list: suspend (Int) -> DesktopReply): List<DesktopRow> {
    val offsets = mutableSetOf<Int>()
    val rows = linkedMapOf<String, DesktopRow>()
    var offset = 0
    do {
        if (offset < 0 || !offsets.add(offset)) throw DesktopFailure("unavailable")
        val page = list(offset)
        for (row in page.sessions) {
            if (row.id == "codex:new" || row.id.isBlank()) continue
            if (find != null && row.id != find) continue
            val entry = if (assistants) row.withoutBridgePrefix() else row
            if (find != null) return listOf(entry)
            rows.putIfAbsent(row.id, entry)
        }
        offset = page.next ?: break
    } while (true)
    return rows.values.toList()
}

@Composable
internal fun rememberDesktopDrawer(vm: HomeViewModel, host: RemoteHost, state: RemoteState,
                                   browser: DesktopBrowse, visible: Boolean, open: (DesktopRow) -> Unit): DesktopDrawer = key(host.id, state) {
    val connection = state as? RemoteState.Connected
    val chat = remember { connection?.takeIf { it.desktop }?.let { vm.desktopChat(host.id, it) } }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var rows by remember { mutableStateOf(emptyList<DesktopRow>()) }
    var creating by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(if (connection != null && chat == null) "unsupported" else null) }
    var assistants by remember { mutableStateOf(emptyList<String>()) }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(chat, visible, revision, lifecycle) {
        if (chat == null || !visible) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            loading = true
            error = null
            try {
                val caps = if (chat.assistants) chat.request("capabilities") else null
                if (caps != null && caps.version != 2) throw DesktopFailure("unsupported")
                rows = browser.rows(chat)
                assistants = buildList {
                    if (caps == null || caps.dsh) add("dsh")
                    if (caps?.codex == true) add("codex")
                }
                val selected = rows.firstOrNull { it.id == browser.id }
                if (selected != null) browser.row = selected
                else if (browser.row != null && browser.verifiedGeneration == connection?.generation) browser.refresh++
            } catch (e: Exception) {
                error = desktopError(e)
                rows = emptyList()
                assistants = emptyList()
                if (error == "locked" || error == "hidden") browser.refresh++
            } finally { loading = false }
        }
    }
    val busy = loading || creating || state is RemoteState.Connecting
    var choosing by remember { mutableStateOf(false) }
    if (choosing && chat != null && assistants.isNotEmpty()) ProjectPicker(chat, assistants, { choosing = false }) { id, label, assistant ->
        choosing = false
        open(DesktopRow(id, "", label, false, System.currentTimeMillis(), assistant))
    }
    DesktopDrawer(rows, browser.id, busy, state, error, assistants,
        chooseFolder = if (!host.webHost && chat != null) ({ choosing = true }) else null,
        web = host.webHost, refresh = {
        if (!busy) {
            if (chat == null) vm.connectRemote(host.id) else revision++
            browser.refresh++
        }
    }, create = { assistant ->
        if (chat != null && !creating && !loading && assistant in assistants) {
            creating = true
            scope.launch {
                try {
                    val id = checkNotNull(chat.request("create") { if (chat.assistants) put("assistant", assistant) }.id)
                    open(DesktopRow(id, "", checkNotNull(connection).cwd, false, System.currentTimeMillis(), assistant))
                } catch (e: Exception) { error = desktopError(e, writing = true) }
                finally { creating = false }
            }
        }
    }, open = open)
}

internal fun desktopProjects(rows: List<DesktopRow>, query: String): Map<Pair<String, String>, List<DesktopRow>> =
    rows.asSequence().filter { it.title.contains(query, true) || it.project.contains(query, true) }
        .sortedByDescending { it.updated }
        .groupBy { it.assistant to if (it.assistant == "codex") it.project.removePrefix("Codex · ") else it.project }

internal fun LazyListScope.desktopSessions(feed: DesktopDrawer, query: String, now: Long, folded: Set<String>, toggle: (String) -> Unit) {
    val projects = desktopProjects(feed.rows, query)
    item("desktop:source") {
        val c = Dsh.colors
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DIcon(R.drawable.sugar_desktop, size = 18.dp, tint = c.labelSecondary)
            Text(if (feed.web) "DSH Web" else stringResource(R.string.desktop_chats), Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary)
            if (feed.connection !is RemoteState.Connected) Text(remoteStateText(feed.connection), style = DshType.xxs12, color = c.labelSecondary)
            else if (!feed.web && feed.error == null && feed.assistants.isNotEmpty()) {
                feed.chooseFolder?.let { choose ->
                    IconBtn(R.drawable.dsw_folder_open_outline, choose, size = 40.dp, iconSize = 18.dp,
                        enabled = !feed.loading, contentDescription = stringResource(R.string.pc_choose))
                }
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconBtn(R.drawable.dsw_new_chat_outline, {
                        if (feed.assistants.size > 1) menu = true else feed.create(feed.assistants.single())
                    }, size = 40.dp, iconSize = 17.dp, enabled = !feed.loading,
                        contentDescription = stringResource(R.string.desktop_create))
                    DMenu(menu, { menu = false }) {
                        feed.assistants.forEach { name ->
                            MenuItem(if (name == "codex") "Codex" else "DSH NEXT", { menu = false; feed.create(name) })
                        }
                    }
                }
            }
        }
        if (feed.error != null) DesktopWarning(feed.error)
        else if (!feed.loading && projects.isEmpty() && feed.connection is RemoteState.Connected) {
            Text(stringResource(if (query.isEmpty()) R.string.desktop_empty else R.string.desktop_no_match),
                Modifier.padding(10.dp), style = DshType.xs13, color = c.labelSecondary)
        }
    }
    val mixed = projects.keys.map { it.first }.distinct().size > 1
    val duplicates = projects.keys.groupingBy { it.second.desktopFolder() }.eachCount()
    for ((source, entries) in projects) {
        val (assistant, path) = source
        val group = "$assistant:$path"
        val leaf = path.desktopFolder()
        val label = if ((duplicates[leaf] ?: 0) > 1) path else leaf
        val expanded = query.isNotEmpty() || group !in folded
        item("desktop:project:$group") {
            val title = label.ifBlank { stringResource(R.string.remote_workspace) }
            val name = if (!mixed) title else (if (assistant == "codex") "Codex · " else "DSH · ") + title
            if (query.isEmpty()) DrawerGroupHeader(name, expanded, { toggle(group) }) {
                Text(entries.size.toString(), style = DshType.xxs12m, color = Dsh.colors.labelSecondary)
            } else Text("$name · "+entries.size, Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                style = DshType.xs13m, color = Dsh.colors.labelSecondary)
        }
        if (expanded) items(entries, key = { "desktop:session:" + it.id }) { row ->
            Box(Modifier.padding(start = 16.dp)) {
                SessionLine(row.title, row.updated, if (row.running) RowStatus.Running else RowStatus.Idle,
                    row.id == feed.selected, now, { feed.open(row) },
                    marker = if (row.running) Dsh.colors.info to R.string.desktop_active else null)
            }
        }
    }
}

@Composable
private fun ProjectPicker(chat: DesktopChat, sources: List<String>, close: () -> Unit,
                          open: (String, String, String) -> Unit) {
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf(sources.first()) }
    var root by remember(source) { mutableStateOf<DesktopFile?>(null) }
    var path by remember(source) { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    val label = listOfNotNull(root?.name, path.takeIf { it.isNotBlank() }).joinToString("/")
    fun back() {
        when {
            creating -> Unit
            path.isNotEmpty() -> path = path.substringBeforeLast('/', "")
            root != null -> root = null
            else -> close()
        }
    }
    key(source, root, path) {
        var items by remember { mutableStateOf(emptyList<DesktopFile>()) }
        var offset by remember { mutableIntStateOf(0) }
        var next by remember { mutableStateOf<Int?>(null) }
        var loading by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf<String?>(null) }
        suspend fun request(action: String) = chat.request(action) {
            put("assistant", source)
            root?.let { put("project", checkNotNull(it.path).toInt()) }
            put("path", path)
            put("offset", offset)
        }
        LaunchedEffect(offset) {
            loading = true
            try {
                val result = request("projectFolders")
                items = items + result.files
                next = result.next
            } catch (e: Exception) { error = desktopError(e) }
            finally { loading = false }
        }
        DDialog(::back, stringResource(R.string.pc_choose), buttons = {
            DButton(stringResource(R.string.cancel), close, variant = BtnVariant.Outline, enabled = !creating)
            DButton(stringResource(R.string.desktop_create), {
                creating = true
                scope.launch {
                    try { open(checkNotNull(request("createInFolder").id), label, source) }
                    catch (e: Exception) { error = desktopError(e, writing = true) }
                    finally { creating = false }
                }
            }, enabled = root != null && !loading && !creating && error == null)
        }) {
            if (sources.size > 1) Row {
                sources.forEach { name -> DButton(if (name == "codex") "Codex" else "DSH NEXT", { source = name },
                    variant = if (source == name) BtnVariant.Primary else BtnVariant.Ghost, enabled = !creating) }
            }
            if (root != null) SettingsRow(label, onClick = { if (!creating) back() },
                leading = { SettingsRowIcon(R.drawable.dsw_chevron_left_outline) })
            if (creating || loading) Spinner(18.dp)
            if (error != null) Text(stringResource(R.string.pc_folder_error), color = Dsh.colors.error)
            else if (!creating) {
                if (items.isEmpty() && !loading) Text(stringResource(R.string.pc_no_children))
                for (item in items) SettingsRow(item.name, onClick = {
                    if (root == null) root = item else path = if (path.isEmpty()) item.name else "$path/${item.name}"
                }, leading = { SettingsRowIcon(R.drawable.dsw_folder_open_outline) })
                next?.let { more -> DButton(stringResource(R.string.pc_more), { offset = more }, enabled = !loading, variant = BtnVariant.Ghost) }
            }
        }
    }
}
