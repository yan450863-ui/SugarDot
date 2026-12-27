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
    val refresh: () -> Unit, val create: (String) -> Unit, val open: (DesktopRow) -> Unit,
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
    DesktopDrawer(rows, browser.id, busy, state, error, assistants, refresh = {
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

internal fun LazyListScope.desktopSessions(feed: DesktopDrawer, query: String, now: Long, folded: Set<String>, toggle: (String) -> Unit) {
    val matches = feed.rows.filter { it.title.contains(query, true) || it.project.contains(query, true) }
    item("desktop:source") {
        val c = Dsh.colors
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DIcon(R.drawable.sugar_desktop, size = 18.dp, tint = c.labelSecondary)
            Text(stringResource(R.string.desktop_chats), Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary)
            if (feed.connection !is RemoteState.Connected) Text(remoteStateText(feed.connection), style = DshType.xxs12, color = c.labelSecondary)
            else if (feed.error == null && feed.assistants.isNotEmpty()) {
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
        else if (!feed.loading && matches.isEmpty() && feed.connection is RemoteState.Connected) {
            Text(stringResource(if (query.isEmpty()) R.string.desktop_empty else R.string.desktop_no_match),
                Modifier.padding(10.dp), style = DshType.xs13, color = c.labelSecondary)
        }
    }
    val projects = matches.groupBy { if (it.assistant == "codex") "Codex · " + it.project else it.project }
    for ((project, entries) in projects) {
        val expanded = query.isNotEmpty() || project !in folded
        if (query.isEmpty()) item("desktop:project:" + project) {
            DrawerGroupHeader(project.ifBlank { stringResource(R.string.remote_workspace) }, expanded, { toggle(project) })
        }
        if (expanded) items(entries, key = { "desktop:session:" + it.id }) { row ->
            Box(Modifier.padding(start = if (query.isEmpty()) 16.dp else 0.dp)) {
                SessionLine(row.title, row.updated, if (row.running) RowStatus.Running else RowStatus.Idle,
                    row.id == feed.selected, now, { feed.open(row) },
                    marker = if (row.running) Dsh.colors.info to R.string.desktop_active else null)
            }
        }
    }
}
