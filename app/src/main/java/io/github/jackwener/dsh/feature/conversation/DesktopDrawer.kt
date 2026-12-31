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
    val web: Boolean = false, val projectOnly: Boolean = false,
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
    return rows.values.sortedByDescending { it.updated }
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
    var projectOnly by remember { mutableStateOf(false) }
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
                projectOnly = caps?.dshScope == "root" && !caps.codex
                assistants = buildList {
                    if (caps == null || caps.dsh) add("dsh")
                    if (caps?.codex == true) add("codex")
                }
                val selected = rows.firstOrNull { it.id == browser.id }
                if (selected != null) browser.row = selected
                else if (browser.row != null && browser.verifiedGeneration == connection?.generation) browser.refresh++
                loading = false
                while (!host.webHost) {
                    kotlinx.coroutines.delay(15_000)
                    rows = browser.rows(chat)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = desktopError(e)
                rows = emptyList()
                projectOnly = false
                assistants = emptyList()
                if (error == "locked" || error == "hidden") browser.refresh++
            } finally { loading = false }
        }
    }
    val busy = loading || creating || state is RemoteState.Connecting
    DesktopDrawer(rows, browser.id, busy, state, error, assistants,
        web = host.webHost, projectOnly = projectOnly, refresh = {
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

internal fun LazyListScope.agentSessions(feed: DesktopDrawer, query: String, now: Long) {
    val matches = feed.rows.filter { it.title.contains(query, true) }
    if (matches.isEmpty() && !feed.loading && feed.error == null && feed.connection is RemoteState.Connected) item {
        Text(stringResource(when {
            query.isNotEmpty() -> R.string.desktop_no_match
            feed.projectOnly -> R.string.desktop_project_empty
            else -> R.string.desktop_empty
        }),
            Modifier.padding(10.dp), style = DshType.xs13, color = Dsh.colors.labelSecondary)
    }
    items(matches, key = { "desktop:session:" + it.id }) { row ->
        SessionLine(row.title, row.updated, if (row.running) RowStatus.Running else RowStatus.Idle,
            row.id == feed.selected, now, { feed.open(row) },
            marker = if (row.running) Dsh.colors.info to R.string.desktop_active else null)
    }
}

internal fun LazyListScope.desktopSessions(feed: DesktopDrawer, query: String, now: Long, folded: Set<String>, toggle: (String) -> Unit) {
    val projects = if (feed.web) desktopProjects(feed.rows, query) else emptyMap()
    item("desktop:source") {
        val c = Dsh.colors
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DIcon(R.drawable.sugar_desktop, size = 18.dp, tint = c.labelSecondary)
            Text(if (feed.web) "DSH Web" else stringResource(R.string.desktop_chats), Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary)
            if (feed.connection !is RemoteState.Connected) Text(remoteStateText(feed.connection), style = DshType.xxs12, color = c.labelSecondary)
        }
        if (feed.error != null) DesktopWarning(feed.error)
        else if (feed.web && !feed.loading && projects.isEmpty() && feed.connection is RemoteState.Connected) {
            Text(stringResource(if (query.isEmpty()) R.string.desktop_empty else R.string.desktop_no_match),
                Modifier.padding(10.dp), style = DshType.xs13, color = c.labelSecondary)
        }
    }
    if (!feed.web) return agentSessions(feed, query, now)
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
