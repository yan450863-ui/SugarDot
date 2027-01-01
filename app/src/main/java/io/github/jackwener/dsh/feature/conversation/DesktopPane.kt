package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.mainchat.RecordKind
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.remote.*
import io.github.jackwener.dsh.feature.browser.BrowserScreen
import io.github.jackwener.dsh.feature.browser.ReplyWebLink
import io.github.jackwener.dsh.feature.browser.replyLinkUrl
import io.github.jackwener.dsh.feature.settings.RemoteStateDot
import io.github.jackwener.dsh.feature.settings.remoteStateText
import io.github.jackwener.dsh.feature.settings.remoteSummary
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.put

internal data class DesktopSummary(val selected: DesktopModel?, val running: Boolean, val messages: Int,
    val metrics: DesktopMetrics? = null, val latest: DesktopStats? = null,
    val timeline: List<DesktopMessage> = emptyList(), val more: Boolean = false,
    val permissions: DesktopPermissions? = null, val preview: String? = null, val folder: String? = null, val downloads: Boolean = false,
    val progress: RouteProgress? = null)

/** Host-scoped navigation and pending edits only. Never persist remote messages. */
internal class DesktopBrowse {
    var id by mutableStateOf<String?>(null)
        private set
    var row by mutableStateOf<DesktopRow?>(null)
    var verifiedGeneration by mutableStateOf<Int?>(null)
    var refresh by mutableIntStateOf(0)
    var phoneChat by mutableStateOf(false)
    var navigated = false
        private set
    var session by mutableStateOf<DesktopSummary?>(null)
    var panelRequest by mutableStateOf<String?>(null)
    var jumpTo by mutableStateOf<Long?>(null)
    var olderRequested by mutableStateOf(false)
    var onPermission by mutableStateOf<((PermissionPreset) -> Unit)?>(null)
    val drafts = mutableStateMapOf<String, DesktopDraft>()

    // The bridge resets its pagination cursor when another list starts on the same connection.
    private val pages = Mutex()
    suspend fun rows(chat: DesktopChat, find: String? = null) = pages.withLock {
        readDesktopRows(chat.assistants, find) { offset -> chat.request("list") { put("offset", offset) } }
    }

    fun select(item: DesktopRow?) {
        phoneChat = false
        navigated = true
        if (id != item?.id) {
            verifiedGeneration = null
            session = null
            panelRequest = null
            jumpTo = null
            olderRequested = false
            onPermission = null
        }
        row = item
        id = item?.id
    }

    fun restore(saved: String) { id = saved }
}

internal fun String.desktopFolder(): String = trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifBlank { this }

@Composable
internal fun DesktopPane(vm: HomeViewModel, host: RemoteHost, state: RemoteState, browser: DesktopBrowse,
                         onMenu: () -> Unit, onPanel: () -> Unit, drawerOpen: Boolean, feed: DesktopDrawer? = null) {
    val id = browser.id
    val row = browser.row.takeIf { state is RemoteState.Connected && state.generation == browser.verifiedGeneration }
    val title = when {
        !row?.title.isNullOrBlank() -> row.title
        id == null || host.webHost -> host.displayName
        else -> stringResource(R.string.desktop_chats)
    }
    val session = browser.session.takeIf { state is RemoteState.Connected && state.generation == browser.verifiedGeneration }
    val scope = rememberCoroutineScope()
    var web by remember(id, (state as? RemoteState.Connected)?.generation) { mutableStateOf(false) }
    var request by remember(id) { mutableStateOf<ReplyWebLink?>(null) }
    val openLink: (String) -> Unit = remember(id) { { url ->
        replyLinkUrl(url)?.let { request = ReplyWebLink(it, java.util.UUID.randomUUID().toString()); web = true }
    } }
    CompositionLocalProvider(LocalReplyLinkOpener provides openLink) {
    Column(Modifier.fillMaxSize().chatBackground().statusBarsPadding().navigationBarsPadding().displayCutoutPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        ChatTopBar(title, onMenu, trailing = {
            if (session != null) key(id, browser.verifiedGeneration) { DesktopControls(session, browser.onPermission) }
        }, right = {
            if (session != null) IconBtn(R.drawable.dsw_globe_outline, { request = null; web = true }, size = 48.dp,
                iconSize = 20.dp, contentDescription = stringResource(R.string.browser_title))
        })
        Column(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
            when {
                state !is RemoteState.Connected -> DesktopEmpty(host.remoteSummary(state), Modifier.weight(1f)) {
                    val connecting = state is RemoteState.Connecting
                    DButton(stringResource(if (connecting) R.string.remote_cancel_connect else R.string.remote_reconnect), {
                        if (connecting) vm.disconnectRemote(host.id) else vm.connectRemote(host.id)
                    }, variant = if (connecting) BtnVariant.Outline else BtnVariant.Primary)
                }
                !state.desktop -> DesktopEmpty(stringResource(R.string.desktop_upgrade), Modifier.weight(1f))
                id == null && feed != null && !feed.web -> {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        DButton(stringResource(R.string.sugar_new_conversation), { feed.assistants.singleOrNull()?.let(feed.create) },
                            enabled = !feed.loading && feed.assistants.size == 1)
                        Spacer(Modifier.weight(1f))
                        if (feed.loading) Spinner(18.dp) else IconBtn(R.drawable.dsw_refresh_outline, feed.refresh,
                            size = 48.dp, iconSize = 18.dp, contentDescription = stringResource(R.string.desktop_refresh))
                    }
                    feed.error?.let { DesktopWarning(it) }
                    var query by remember { mutableStateOf("") }
                    DInput(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        placeholder = stringResource(R.string.search_sessions))
                    val (folded, toggleFolder) = rememberSessionFolders(host.id)
                    val now = remember(feed.rows) { System.currentTimeMillis() }
                    LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 12.dp)) {
                        agentSessions(feed, query.trim(), now, folded, toggleFolder)
                    }
                }
                id == null && feed != null -> DesktopEmpty(stringResource(R.string.remote_web_choose), Modifier.weight(1f)) {
                    if (feed.loading) Spinner(18.dp)
                    feed.error?.let { DesktopWarning(it) }
                    DButton(stringResource(R.string.sessions), onMenu, variant = BtnVariant.Outline)
                    DButton(stringResource(R.string.sugar_new_conversation), { feed.create("dsh") },
                        enabled = !feed.loading && "dsh" in feed.assistants)
                    if (feed.error != null) DButton(stringResource(R.string.desktop_refresh), feed.refresh, variant = BtnVariant.Ghost)
                }
                id != null -> key(state.generation) {
                    val chat = remember { vm.desktopChat(host.id, state) }
                    key(id) {
                        DesktopConversation(chat, id, browser, state, onPanel,
                            forget = { vm.selectDesktop(host, null) }, onList = onMenu, drawerOpen = drawerOpen || web, cleartext = host.webRoot.startsWith("http:"))
                    }
                }
            }
        }
    }
    if (web && session != null) BrowserScreen(vm.browsers.replyLinks, "model-reply-link-viewer", scope,
        Modifier.fillMaxSize(), request = request, floating = true, onClose = { web = false; request = null })
    }
}

@Composable
internal fun DesktopEmpty(label: String, modifier: Modifier, action: @Composable () -> Unit = {}) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
        HomeMascot(54.dp)
        Text(label, Modifier.widthIn(max = 310.dp), style = DshType.s14, color = ChatPalette.mutedInk, textAlign = TextAlign.Center)
        action()
    }
}

@Composable
internal fun DesktopStrip(project: String, busy: Boolean, running: Boolean, codex: Boolean, onPanel: () -> Unit,
                          onRefresh: () -> Unit, shared: Boolean = true, web: Boolean = false) {
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).pressable(onPanel, Radius.lg).heightIn(min = 44.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            DIcon(R.drawable.sugar_desktop, size = 17.dp, tint = ChatPalette.mutedInk)
            Text(if (web) "DSH Web" else if (codex) "Codex" else "DSH NEXT", style = DshType.xxs12m, color = ChatPalette.mutedInk)
            if (project.isNotBlank()) {
                Text("/", style = DshType.xxs12, color = c.labelTertiary)
                Text(project.desktopFolder(), Modifier.weight(1f, fill = false), style = DshType.xxs12m, color = c.labelPrimary,
                    maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            }
            DIcon(R.drawable.dsw_chevron_down_outline, size = 10.dp, tint = c.labelTertiary)
        }
        if (busy) Spinner(15.dp, c.info) else {
            StateDot(if (!shared) DotKind.Idle else if (running) DotKind.Info else DotKind.Done, 7.dp)
            Text(stringResource(if (!shared) R.string.remote_state_connected else if (running) R.string.desktop_active else R.string.desktop_shared),
                Modifier.padding(start = 6.dp).widthIn(max = 106.dp), style = DshType.xxs12, color = ChatPalette.mutedInk,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconBtn(R.drawable.dsw_refresh_outline, onRefresh, size = 44.dp, iconSize = 17.dp, enabled = !busy,
            contentDescription = stringResource(R.string.desktop_refresh))
    }
}

@Composable
internal fun DesktopPanel(host: RemoteHost, state: RemoteState, browser: DesktopBrowse, chat: DesktopChat?, visible: Boolean,
                          onExit: () -> Unit, onRefresh: () -> Unit, close: () -> Unit) {
    val feedback = rememberFeedback()
    val context = LocalContext.current
    val session = browser.session.takeIf { state is RemoteState.Connected && state.generation == browser.verifiedGeneration }
    val row = browser.row.takeIf { session != null }
    val id = browser.id
    val codex = id?.startsWith("codex:") == true
    val folder = session?.folder ?: row?.project?.takeIf { it.isNotBlank() } ?: (state as? RemoteState.Connected)?.cwd?.desktopFolder()
    var page by remember(host.id, id, browser.verifiedGeneration) { mutableStateOf(HeaderPage.Menu) }
    val notes = page == HeaderPage.Notes
    var folderPath by remember(id, page, session?.preview, session?.folder) { mutableStateOf("") }
    var selectedFile by remember(id, page, session?.preview, session?.folder) { mutableStateOf<DesktopFile?>(null) }
    var finding by remember(host.id, id) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    fun back() {
        focus.clearFocus()
        when {
            selectedFile != null -> selectedFile = null
            page == HeaderPage.Files && folderPath.isNotBlank() -> folderPath = folderPath.substringBeforeLast('/', "")
            else -> { page = HeaderPage.Menu; finding = false }
        }
    }
    val detail = page != HeaderPage.Menu || finding
    LaunchedEffect(session == null, visible) { if (session == null || !visible) { page = HeaderPage.Menu; finding = false } }
    BackHandler(visible && detail, onBack = ::back)
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 62.dp), verticalAlignment = Alignment.CenterVertically) {
            if (detail && session != null) IconBtn(R.drawable.dsw_chevron_left_outline, ::back, contentDescription = stringResource(R.string.back))
            Text(stringResource(when {
                finding -> R.string.desktop_find
                notes -> R.string.desktop_notebook
                page == HeaderPage.Files -> R.string.header_workspace
                page == HeaderPage.Usage -> R.string.header_usage
                page == HeaderPage.Route -> R.string.work_route
                else -> R.string.header_info
            }),
                Modifier.weight(1f).padding(start = 6.dp), style = DshType.base16m, color = workInk)
            if (!detail && session?.timeline?.isNotEmpty() == true) {
                IconBtn(R.drawable.dsw_search_outline, { finding = true }, size = 48.dp, iconSize = 19.dp,
                    contentDescription = stringResource(R.string.desktop_find))
            }
            IconBtn(R.drawable.dsw_close_outline, { close() }, size = 48.dp, contentDescription = stringResource(R.string.close))
        }
        if (finding && session != null) {
            DesktopFinder(session, browser.olderRequested, older = { browser.olderRequested = true }) { seq ->
                browser.jumpTo = seq
                back()
                close()
            }
            return@Column
        }
        if (notes && id != null && session != null) {
            // Local notebook only, kept separate for each computer and original thread.
            ChatRecordsPanel(ChatRecordsRequest(RecordKind.NOTE, notebookSession = "desktop:" + host.id + ":" + id, includeLegacy = false)) { result ->
                feedback.show(context.getString(result.label), error = result.label == io.github.jackwener.dsh.R.string.chat_missing)
            }
            return@Column
        }
        if (page == HeaderPage.Files && visible && session != null && id != null && chat != null) {
            key(chat, id, session.preview, session.folder) {
                DesktopFiles(chat, id, session.preview, folderPath, selectedFile, session.downloads,
                    { folderPath = it }, { selectedFile = it }, { browser.refresh++ })
            }
            return@Column
        }
        if (page == HeaderPage.Usage || page == HeaderPage.Route) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (session != null && page == HeaderPage.Route) DesktopRoute(session, true) {}
                else session?.metrics?.let { DesktopMeters(it, session.latest) { browser.refresh++ } }
            }
            return@Column
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            WorkHeading(row?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.desktop_chats),
                if (session == null) remoteStateText(state) else stringResource(R.string.desktop_counts, session.messages)) {
                if (session != null) Row(Modifier.heightIn(min = 44.dp).pressable({ page = HeaderPage.Notes }, Radius.md)
                    .padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    DIcon(R.drawable.dsw_flat_list_outline, size = 17.dp, tint = Dsh.colors.link)
                    Text(stringResource(R.string.chat_note), style = DshType.xs13m, color = Dsh.colors.link)
                }
            }
            if (session != null) {
                if (!host.webHost) {
                    DesktopContext(session) { browser.panelRequest = "models"; close() }
                    DesktopRoute(session, false) { page = HeaderPage.Route }
                }
                session.metrics?.let { info ->
                    DesktopUsageEntry(info, session.latest) { page = HeaderPage.Usage }
                    DesktopProgress(info)
                }
                if (!folder.isNullOrBlank()) {
                    val preview = chat != null && session.preview in listOf("available", "grant")
                    WorkEnvironment(if (host.webHost) "DSH Web" else if (codex) "Codex" else "DSH NEXT", folder, null, showExternal = false,
                        onOpen = if (preview) ({ page = HeaderPage.Files }) else null)
                }
            }
            WorkCard {
                WorkTitle(R.drawable.sugar_desktop, host.displayName) { RemoteStateDot(state) }
                if (session != null) Text(stringResource(when {
                    host.webHost -> R.string.remote_web_disconnected
                    codex -> R.string.desktop_codex_scope
                    session.running -> R.string.desktop_running
                    else -> R.string.desktop_approval
                }), color = workMuted, style = DshType.xs13)
                else Text(host.remoteSummary(state), style = DshType.xs13, color = workMuted)
            }
            SettingsCard {
                if (session != null && !host.webHost && !codex && !session.running) {
                    PanelItem(R.drawable.sugar_command_symbol, stringResource(R.string.desktop_command)) {
                        browser.panelRequest = "commands"; close()
                    }
                }
                if (state !is RemoteState.Connecting) PanelItem(R.drawable.dsw_refresh_outline,
                    stringResource(R.string.remote_refresh_connection)) { close(); onRefresh() }
                PanelItem(R.drawable.dsw_chevron_left_outline, stringResource(if (host.webHost) R.string.remote_web_return else R.string.desktop_leave)) { close(); onExit() }
            }
        }
    }
}

/** Search only the text already shared with this phone. A blank query is a compact question index. */
internal fun desktopMatches(items: List<DesktopMessage>, keyword: String): List<DesktopMessage> {
    val query = keyword.trim()
    return items.asReversed().filter { item ->
        if (query.isEmpty()) item.role == "user" || item.role == "command" else item.mobileText().contains(query, ignoreCase = true)
    }
}

@Composable
private fun ColumnScope.DesktopFinder(session: DesktopSummary, loading: Boolean, older: () -> Unit, select: (Long) -> Unit) {
    var query by remember { mutableStateOf("") }
    DInput(query, { query = it.take(160) }, placeholder = stringResource(R.string.desktop_find_hint),
        trailing = { if (query.isNotEmpty()) IconBtn(R.drawable.dsw_close_outline, { query = "" }, contentDescription = stringResource(R.string.close)) })
    val matches = remember(query, session.timeline) { desktopMatches(session.timeline, query) }
    LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(matches, key = { it.seq }) { item ->
            WorkCard(Modifier.pressable({ select(item.seq) }, Radius.lg)) {
                val user = item.role == "user" || item.role == "command"
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (user) R.string.desktop_you else R.string.model), Modifier.weight(1f),
                        style = DshType.xxs12m, color = if (user) workBlue else workMuted)
                    item.stats?.let { stats ->
                        Text(compactReplyTokens(stats.usage.asUsage().total) + " Token", style = DshType.xxxs11, color = workMuted)
                    }
                }
                val display = remember(item) { item.mobileText() }
                val start = (display.indexOf(query.trim(), ignoreCase = true) - 18).coerceAtLeast(0)
                val text = display.substring(start, minOf(start + 200, display.length)).replace('\n', ' ')
                Text((if (start > 0) "…" else "") + text, style = DshType.s14, color = workInk,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        if (matches.isEmpty()) item { Text(stringResource(R.string.desktop_no_match), Modifier.padding(12.dp), color = workMuted, style = DshType.s14) }
        if (session.more) item {
            DButton(stringResource(if (loading) R.string.loading else R.string.desktop_older), older,
                Modifier.fillMaxWidth(), BtnVariant.Outline, enabled = !loading)
        }
    }
}
