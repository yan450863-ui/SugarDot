package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.mainchat.ChatRecords
import androidx.compose.material3.TextButton
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.jackwener.dsh.core.remote.DesktopRow
import io.github.jackwener.dsh.core.remote.RemoteState
import io.github.jackwener.dsh.core.remote.RemoteKind
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.ecosystem.BackgroundDownload
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.feature.browser.BrowserScreen
import io.github.jackwener.dsh.feature.browser.ReplyWebLink
import io.github.jackwener.dsh.core.designsystem.CapsulePreviewHost
import io.github.jackwener.dsh.feature.sessiondetails.ProjectPicker
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.SugarCandy
import io.github.jackwener.dsh.core.designsystem.SugarCandyMark
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.session.RowStatus

/**
 * The single home screen: the conversation, with the dsh sidebar as a modal drawer and a
 * 对话 / 轨迹 toggle for the same session.
 */
@Composable
fun HomeScreen(vm: HomeViewModel, onRemoteHost: (String?) -> Unit, onSettings: (String?) -> Unit, onAutomation: () -> Unit, onSetup: () -> Unit) {
    val menus = rememberHomeMenus()
    val drawerLayer = remember { DrawerLayer() }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val status by vm.rowStatus.collectAsStateWithLifecycle()
    val currentId by vm.currentId.collectAsStateWithLifecycle()
    val panelLive by vm.live.collectAsStateWithLifecycle()
    val panelComposer = rememberComposerState(panelLive.sessionId)
    var panelPage by rememberSaveable(currentId) { mutableStateOf(HeaderPage.Menu) }
    var recordId by rememberSaveable { mutableStateOf<String?>(null) }
    val openPanel: (HeaderPage) -> Unit = { target ->
        focusManager.clearFocus()
        keyboard?.hide()
        panelPage = target
        scope.launch { menus.show(HomeMenu.Right) }
    }
    val pendingRecord by io.github.jackwener.dsh.core.mainchat.ChatReminder.pendingRecord.collectAsStateWithLifecycle()
    LaunchedEffect(pendingRecord) {
        pendingRecord?.let {
            recordId = it
            openPanel(HeaderPage.Plans)
            io.github.jackwener.dsh.core.mainchat.ChatReminder.pendingRecord.compareAndSet(it, null)
        }
    }
    val homeLifecycle = LocalLifecycleOwner.current.lifecycle
    val shownSession by rememberUpdatedState(currentId)
    var linkDialog by remember { mutableStateOf<io.github.jackwener.dsh.core.ecosystem.LinkDialogRequest?>(null) }
    LaunchedEffect(vm, homeLifecycle) {
        homeLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.multiAppDiagnostics.dialogs.collect { request ->
                if (shownSession == request.sessionId && request.accepted.complete(true)) linkDialog = request
            }
        }
    }
    LaunchedEffect(currentId) { if (linkDialog?.sessionId != currentId) linkDialog = null }
    linkDialog?.takeIf { it.sessionId == currentId }?.let { request ->
        DDialog({ linkDialog = null }, stringResource(R.string.multi_app_title), buttons = {
            DButton(stringResource(R.string.close), { linkDialog = null })
            DButton(stringResource(R.string.settings), {
                linkDialog = null
                onSettings(io.github.jackwener.dsh.feature.settings.SettingsSection.MultiApp.name)
            })
        }) {
            request.checks.forEach { Text("${it.app.name} · ${it.state.label}", style = DshType.s14) }
        }
    }
    val temporary by vm.temporary.collectAsStateWithLifecycle()
    val host by vm.workspace.collectAsStateWithLifecycle()
    val hosts by vm.hosts.collectAsStateWithLifecycle()
    val remoteStates by vm.remoteStates.collectAsStateWithLifecycle()
    val desktop = hosts.firstOrNull { it.id == host && it.displayKind == RemoteKind.DshNext }
    val browser = remember(desktop?.id) { DesktopBrowse() }
    val inDesktop = desktop != null && browser.id != null
    fun showDesktop(row: DesktopRow) {
        if (desktop == null) return
        focusManager.clearFocus()
        keyboard?.hide()
        browser.select(row)
        vm.selectDesktop(desktop, row.id)
        scope.launch { menus.show(HomeMenu.Closed) }
    }
    fun openDesktop() {
        desktop ?: return
        focusManager.clearFocus()
        keyboard?.hide()
        scope.launch { menus.show(HomeMenu.Left) }
    }
    fun leaveDesktop() {
        browser.select(null)
        desktop?.let { vm.selectDesktop(it, null) }
    }
    LaunchedEffect(desktop?.id) {
        desktop ?: return@LaunchedEffect
        val saved = vm.desktopSession(desktop) ?: return@LaunchedEffect
        if (!browser.navigated) {
            browser.restore(saved)
        }
    }
    val projectIndex by vm.workspaceRepository.state.collectAsStateWithLifecycle()
    val downloads by vm.downloads.tasks.collectAsStateWithLifecycle()
    val tasks by vm.tasks.collectAsStateWithLifecycle()
    val taskMarks by vm.taskDrawerHistory.state.collectAsStateWithLifecycle()
    val visibleDownloads = downloads.filter { it.drawerKey !in taskMarks.hidden }
    val visibleTasks = tasks.filter { it.drawerKey !in taskMarks.hidden }
    val readTaskKeys = visibleDownloads.filter { it.clearable && it.drawerKey in taskMarks.read }.map { it.drawerKey } +
        visibleTasks.filter { it.clearable && (!it.session.unread || it.drawerKey in taskMarks.read) }.map { it.drawerKey }
    var openDownloadId by rememberSaveable { mutableStateOf<String?>(null) }
    var inspectDownloadId by rememberSaveable { mutableStateOf<String?>(null) }
    var focusedDownloadId by rememberSaveable { mutableStateOf<String?>(null) }
    val openDownload: (BackgroundDownload) -> Unit = {
        vm.taskDrawerHistory.markRead(it.drawerKey)
        openDownloadId = it.id
    }
    val inspectDownload: (BackgroundDownload) -> Unit = {
        if (it.clearable) vm.taskDrawerHistory.markRead(it.drawerKey)
        inspectDownloadId = it.id
    }
    val locateDownload: (String) -> Unit = { id ->
        focusManager.clearFocus()
        keyboard?.hide()
        scope.launch {
            panelPage = HeaderPage.Tasks
            menus.show(HomeMenu.Right)
            focusedDownloadId = id
        }
    }
    val retryDownload: (String) -> Unit = { id -> scope.launch { vm.downloads.retry(id) } }
    val leftActive by remember(menus) { derivedStateOf { menus.offset > 0f || menus.settledValue == HomeMenu.Left } }
    val rightActive by remember(menus) { derivedStateOf { menus.offset < 0f || menus.settledValue == HomeMenu.Right } }
    val detailView by vm.view.collectAsStateWithLifecycle()
    LaunchedEffect(detailView) {
        if (detailView == SessionView.Details) {
            panelPage = HeaderPage.Menu
            focusManager.clearFocus()
            keyboard?.hide()
            if (menus.settledValue != HomeMenu.Right) menus.show(HomeMenu.Right)
        }
    }
    var hadRightDrawer by remember { mutableStateOf(false) }
    LaunchedEffect(rightActive) {
        if (hadRightDrawer && !rightActive) {
            focusedDownloadId = null
            recordId = null
            if (vm.view.value == SessionView.Details) vm.closeDetails()
        }
        hadRightDrawer = rightActive
    }
    BackHandler(inDesktop && !leftActive && !rightActive) {
        leaveDesktop()
    }
    BackHandler(rightActive) {
        if (inDesktop) scope.launch { menus.show(HomeMenu.Closed) }
        else if (detailView == SessionView.Details) vm.closeDetails()
        else when (panelPage) {
            HeaderPage.Menu, HeaderPage.Agents, HeaderPage.Tasks -> scope.launch { menus.show(HomeMenu.Closed) }
            HeaderPage.PermissionHelp, HeaderPage.ConfirmFull -> panelPage = HeaderPage.Permission
            else -> panelPage = HeaderPage.Menu
        }
    }
    BackHandler(leftActive) {
        focusManager.clearFocus()
        keyboard?.hide()
        scope.launch { menus.show(HomeMenu.Closed) }
    }
    // Back in front with a conversation open (e.g. from the launcher after a background run): it is seen now.
    LifecycleResumeEffect(currentId, inDesktop) { if (!inDesktop) vm.markSeen(); onPauseOrDispose {} }
    // Leaving the app: the floating ball / quick panel continues this conversation (#83); a new empty one is nothing to continue.
    val context = androidx.compose.ui.platform.LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        io.github.jackwener.dsh.core.session.PanelSession.leftApp(context, vm.id.takeIf { !inDesktop && !vm.conversation.value.isEmpty })
    }
    CapsulePreviewHost {
        HomeMenus(menus, leftActive, rightActive, detailView == SessionView.Details,
            dismissLayer = drawerLayer::dismiss,
            onBeginSwipe = { fromChat, toRightMenu ->
                focusManager.clearFocus()
                keyboard?.hide()
                if (fromChat && toRightMenu) {
                    panelPage = if (temporary != null || vm.taskDrawerHistory.hasNews(visibleDownloads, visibleTasks)) {
                        HeaderPage.Tasks
                    } else HeaderPage.Menu
                }
            },
            left = {
                ProjectPicker(vm) { createProject, _, projectFeedback ->
                    val local = host == null
                    SessionDrawer(
                        sessions = sessions, status = status, currentId = currentId,
                        tasks = if (local) visibleTasks else emptyList(),
                        layer = drawerLayer,
                        onRemoteHost = { id -> scope.launch { menus.show(HomeMenu.Closed) }; onRemoteHost(id) },
                        onNew = { leaveDesktop(); vm.newSession(null); scope.launch { menus.show(HomeMenu.Closed) } },
                        onTemporary = if (local) ({ vm.openTemporary(); scope.launch { menus.show(HomeMenu.Closed) } }) else null,
                        onOpen = { leaveDesktop(); vm.open(it); scope.launch { menus.show(HomeMenu.Closed) } },
                        onSettings = { section -> scope.launch { menus.show(HomeMenu.Closed) }; onSettings(section) },
                        onRename = vm::rename, onPin = vm::pin, onMute = vm::mute, onArchive = vm::archive, onDelete = vm::delete,
                        projectIndex = projectIndex.takeIf { local },
                        projectRepository = vm.workspaceRepository.takeIf { local },
                        onNewInProject = { projectId ->
                            if (projectId != null) vm.newSessionInProject(projectId) else vm.selectProject(null)
                            scope.launch { menus.show(HomeMenu.Closed) }
                        },
                        onCreateProject = createProject.takeIf { local },
                        projectFeedback = { if (local) projectFeedback() },
                        desktop = desktop?.let { selected ->
                            rememberDesktopDrawer(vm, selected, remoteStates[selected.id] ?: RemoteState.Idle,
                                browser, leftActive, ::showDesktop)
                        },
                        workspaceId = host,
                        hosts = hosts,
                        remoteStates = remoteStates,
                        onSwitchWorkspace = { target ->
                            if (target != host) browser.select(null)
                            vm.setWorkspace(target)
                        },
                        onDisconnectHost = { id ->
                            if (desktop?.id == id) leaveDesktop()
                            vm.disconnectRemote(id)
                        },
                        drawerOpen = menus.settledValue == HomeMenu.Left,
                    )
                }
            },
            right = right@{
                if (desktop != null && inDesktop) {
                    val state = remoteStates[desktop.id] ?: RemoteState.Idle
                    val chat = remember(desktop.id, state) {
                        (state as? RemoteState.Connected)?.takeIf { it.desktop }?.let { vm.desktopChat(desktop.id, it) }
                    }
                    DesktopPanel(desktop, state, browser, chat, rightActive,
                        onExit = ::leaveDesktop,
                        onRefresh = { vm.connectRemote(desktop.id); browser.refresh++ },
                        close = { scope.launch { menus.show(HomeMenu.Closed) } })
                    return@right
                }
                val entries = remember(visibleDownloads, visibleTasks) { drawerTasks(visibleDownloads, visibleTasks) }
                SessionPanel(vm, panelPage, recordId, temporary == null,
                    command = { prefix ->
                        if (vm.view.value != SessionView.Chat) vm.closeDetails()
                        panelComposer.text = prefix + panelComposer.text.replaceFirst(Regex("^/(?:plan|goal)(?:\\s+|$)"), "")
                        scope.launch {
                            menus.show(HomeMenu.Closed)
                            if (vm.currentId.value == panelComposer.sessionId) panelComposer.focusRequest++
                        }
                    },
                    taskCount = entries.count { it.group != TaskGroup.Done },
                    onPage = { panelPage = it; recordId = null }, onSettings = onSettings,
                    close = { scope.launch { menus.show(HomeMenu.Closed) } }) {
                    val taskProjection by vm.conversationBySession.collectAsStateWithLifecycle()
                    if (menus.settledValue == HomeMenu.Right && menus.targetValue == HomeMenu.Right) {
                        LifecycleResumeEffect(visibleDownloads, visibleTasks) {
                            vm.taskDrawerHistory.markViewed(visibleDownloads, visibleTasks)
                            onPauseOrDispose {}
                        }
                    }
                    BackgroundTaskDrawer(entries, focusedDownloadId, openDownload, retryDownload,
                        projection = taskProjection,
                        onOpenSession = { vm.open(it); scope.launch { menus.show(HomeMenu.Closed) } },
                        onPauseSession = { vm.pauseTask(it) }, onStopSession = { vm.stop(it) }, onContinueSession = { vm.continueTask(it) },
                        onDelete = { vm.taskDrawerHistory.hide(listOf(it)) },
                        onClearRead = { vm.taskDrawerHistory.hide(it) }, readKeys = readTaskKeys,
                        onInspectDownload = inspectDownload)
                }
            },
        ) {
            if (desktop != null && inDesktop) androidx.compose.runtime.key(desktop.id) {
                fun reveal(menu: HomeMenu) {
                    focusManager.clearFocus()
                    keyboard?.hide()
                    scope.launch { menus.show(menu) }
                }
                DesktopPane(vm, desktop, remoteStates[desktop.id] ?: RemoteState.Idle, browser,
                    onMenu = { reveal(HomeMenu.Left) }, onPanel = { reveal(HomeMenu.Right) },
                    drawerOpen = leftActive || rightActive)
            } else if (temporary != null) androidx.compose.runtime.key(temporary) {
                temporary?.let { chat -> TemporaryPane(chat, { vm.sendTemporary(chat) }, onMenu = { scope.launch { menus.show(HomeMenu.Left) } }) }
            } else ConversationPane(vm, panelComposer, leftActive || rightActive, onMenu = {
                focusManager.clearFocus()
                keyboard?.hide()
                scope.launch { menus.show(HomeMenu.Left) }
            }, onSettings = onSettings, onAutomation = onAutomation, onSetup = onSetup,
                downloads = visibleDownloads.filter { it.binding.sessionId == currentId },
                locateDownload = locateDownload, onDesktop = if (desktop != null) ::openDesktop else null)
        }
    }
    val memoryNotice by ChatRecords.notice.collectAsStateWithLifecycle()
    memoryNotice?.takeIf { it.session == currentId && temporary == null && !inDesktop && !leftActive && !rightActive }?.let { change ->
        LaunchedEffect(change) {
            kotlinx.coroutines.delay(12000)
            ChatRecords.notice.compareAndSet(change, null)
        }
        Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = 64.dp), contentAlignment = Alignment.TopCenter) {
            androidx.compose.material3.Surface(shape = RoundedCornerShape(18.dp), color = Dsh.colors.floating, shadowElevation = 3.dp) {
                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(change.label, style = DshType.xs13, color = Dsh.colors.labelPrimary)
                    TextButton({ recordId = null; openPanel(HeaderPage.Memory) }) { Text("查看") }
                    TextButton({ scope.launch {
                        val success = runCatching { ChatRecords.undo(context, change) }.getOrDefault(false)
                        android.widget.Toast.makeText(context, if (success) "已撤销" else "记录已变化或空间不足，未撤销", android.widget.Toast.LENGTH_SHORT).show()
                    } }) { Text("撤销") }
                }
            }
        }
    }
    downloads.firstOrNull { it.id == inspectDownloadId }?.let { task ->
        DDialog({ inspectDownloadId = null }, task.name, buttons = {
            DButton(stringResource(R.string.close), { inspectDownloadId = null })
        }) {
            Text(stringResource(R.string.task_request_id, task.taskId ?: task.requestId), style = DshType.xs13)
            task.error?.let { Text(it, style = DshType.xs13) }
        }
    }
    downloads.firstOrNull { it.id == openDownloadId }?.let { task ->
        task.file?.let { path ->
            io.github.jackwener.dsh.feature.sessiondetails.WorkspaceFilePreview(
                vm.workspaceRepository, task.binding.sessionId, task.binding.rootPath, path,
                ensureReady = { vm.ensureWorkspace(task.binding.sessionId) }, onDismiss = { openDownloadId = null },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun composerBottomSpace(modelPicker: ModelPickerDock, pickerOpen: Boolean, drawerOpen: Boolean): Modifier {
    val density = LocalDensity.current
    val pickerHeight = with(density) { modelPicker.heightPx.toDp() }
    val ime = WindowInsets.ime
    val imeTarget = WindowInsets.imeAnimationTarget
    val navBars = WindowInsets.navigationBars
    LaunchedEffect(modelPicker, modelPicker.returningToEditor, density) {
        if (modelPicker.returningToEditor) {
            // Keep the old IME space through the gap before the next keyboard finishes opening.
            // A hardware keyboard (or a refused IME request) must not leave a blank area behind.
            withTimeoutOrNull(750L) {
                snapshotFlow {
                    val target = imeTarget.getBottom(density)
                    target > navBars.getBottom(density) && ime.getBottom(density) >= target
                }.first { it }
            }
            modelPicker.finishReturn()
        }
    }
    return when {
        drawerOpen -> Modifier
        pickerOpen -> Modifier.padding(bottom = pickerHeight)
        modelPicker.returningToEditor -> Modifier.windowInsetsPadding(
            ime.union(navBars.add(WindowInsets(bottom = modelPicker.reservedHeightPx))),
        )
        else -> Modifier.imePadding()
    }
}

@Composable
private fun ConversationPane(vm: HomeViewModel, composer: ComposerState, drawerOpen: Boolean,
                             onMenu: () -> Unit, onSettings: (String?) -> Unit, onAutomation: () -> Unit, onSetup: () -> Unit,
                             downloads: List<BackgroundDownload>, locateDownload: (String) -> Unit, onDesktop: (() -> Unit)?) {
    val c = Dsh.colors
    val currentId by vm.currentId.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val projection by vm.conversationBySession.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val view by vm.view.collectAsStateWithLifecycle()
    val prefill by vm.prefill.collectAsStateWithLifecycle()
    val lineage by vm.lineage.collectAsStateWithLifecycle()
    val artifacts by vm.workspaceArtifacts.collectAsStateWithLifecycle()
    val engineState by vm.engineState.collectAsStateWithLifecycle()
    val requestedFile by vm.requestedWorkspaceFile.collectAsStateWithLifecycle()
    composer.resolveWorkspace = { java.io.File(vm.ensureWorkspace(composer.sessionId).rootPath) }
    val takePicture = rememberSugarPhotoCapture(draftFor(currentId), view == SessionView.Chat) {
        vm.id.takeIf { vm.view.value == SessionView.Chat && vm.temporary.value == null }
    }
    // 编辑 / 重试 / 从这里分叉 (#2): each makes a new conversation (dsh's fork), shown right away.
    val actions = remember(vm, composer) {
        MessageActions(
            onEdit = { u -> u.messageId?.let { composer.edit(EditTarget(it, u.attachments), u.text) } },
            onRetry = { u -> u.messageId?.let { vm.resend(it, io.github.jackwener.dsh.core.session.ForkKind.Retry, u.text, emptyList(), u.attachments) } },
            onFork = { turns, t -> vm.fork(io.github.jackwener.dsh.core.session.Forks.nextMessageId(turns, t)) },
            canReplaceSource = true,
        )
    }
    LaunchedEffect(prefill, live.sessionId) {
        if (live.sessionId == vm.id) prefill?.let { composer.text = it; vm.prefill.value = null }
    }
    val streams = rememberSaveableStateHolder()
    val browserAvailable = live.hostId == null && live.sessionId == currentId
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    BackHandler(!drawerOpen && view != SessionView.Chat, onBack = vm::closeDetails)
    // The projection is built asynchronously. Feeding another session's rows to a restored list
    // can clamp its saved scroll position before its own rows arrive.
    val conv = projection?.second?.takeIf { projection?.first == currentId && live.sessionId == currentId }
    val empty = conv?.isEmpty == true && !live.running
    // …and 轨迹, a view of the same session (not a page): Back returns to 对话.
    val waitingOnUser = live.approval != null || live.question != null || live.permission != null || live.takeover != null
    val composerOutsideTap = remember(composer) { ComposerOutsideTap() }
    val modelPicker = remember(currentId, composer) { ModelPickerDock() }
    val pickerAllowed = conv != null && view == SessionView.Chat && !waitingOnUser && !drawerOpen
    val pickerOpen = pickerAllowed && modelPicker.open
    val density = LocalDensity.current
    val pickerHeight = with(density) { modelPicker.heightPx.toDp() }
    val closeModelPicker = {
        focusManager.clearFocus()
        keyboard?.hide()
        modelPicker.dismiss()
    }
    val returnToEditor: () -> Unit = {
        modelPicker.returnToEditor()
        composer.focusRequest++
    }
    val browserScope = rememberCoroutineScope()
    var browserOpen by rememberSaveable(currentId) { mutableStateOf(false) }
    var browserLink by rememberSaveable(currentId) { mutableStateOf<String?>(null) }
    val replyRequest = remember(browserLink) { browserLink?.let { ReplyWebLink(it, java.util.UUID.randomUUID().toString()) } }
    val openBrowser = {
        closeModelPicker()
        browserLink = null
        vm.browsers.acknowledgePanel(currentId)
        browserOpen = true
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestOpenBrowser by rememberUpdatedState(openBrowser)
    LaunchedEffect(lifecycle, currentId, browserAvailable, drawerOpen) {
        if (browserAvailable && !drawerOpen) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.browsers.panelRequests.collect { pending ->
                if (currentId in pending) {
                    vm.browsers.selectTab(currentId, currentId)
                    latestOpenBrowser()
                }
            }
        }
    }
    LaunchedEffect(requestedFile) {
        if (requestedFile?.sessionId == currentId) {
            closeModelPicker()
            browserOpen = false
        }
    }
    BackHandler(pickerOpen && !drawerOpen, onBack = closeModelPicker)
    LaunchedEffect(pickerAllowed) {
        if (!pickerAllowed && (modelPicker.open || modelPicker.returningToEditor)) closeModelPicker()
    }
    var boardId by rememberSaveable(currentId) { mutableStateOf<String?>(null) }
    val boardContext = androidx.compose.ui.platform.LocalContext.current
    boardId?.let { id ->
        if (live.sessionId == currentId && conv != null) androidx.compose.runtime.key(currentId, id) {
            BoardEditor(currentId, id, conv.canvas[id], { boardId = null }) { patch, photo ->
                if (photo != null && !addBitmap(boardContext, composer, photo) { vm.id == currentId }) return@BoardEditor false
                composer.text = composer.text.takeIf { it.isNotBlank() }?.let { "$it\n$patch" } ?: patch
                boardId = null
                composer.focusRequest++
                true
            }
        }
    }
    CompositionLocalProvider(
        LocalBoard provides if (live.hostId == null) ({ id: String -> boardId = id }) else null,
        LocalGraphBoard provides if (live.hostId == null) ({ graph: KnowledgeGraph ->
            val id = graph.draftId
            val prefs = boardContext.getSharedPreferences("board-drafts", 0)
            val key = "$currentId/$id/0"
            if (!prefs.contains(key)) prefs.edit().putString(key, kotlinx.serialization.json.Json.encodeToString(graph.toBoard())).apply()
            boardId = id
        }) else null,
        LocalComposerOutsideTap provides composerOutsideTap,
        LocalModelPickerDock provides modelPicker,
        LocalReplyLinkOpener provides { url ->
            closeModelPicker()
            browserLink = url
            browserOpen = true
        },
    ) {
    Box(Modifier.fillMaxSize()) {
        HomeBackdrop(welcome = empty && live.hostId == null)
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
            .onSizeChanged { modelPicker.viewportHeightPx = it.height }) {
    val bottomSpace = composerBottomSpace(modelPicker, pickerOpen, drawerOpen)
    Column(with(composerOutsideTap) { Modifier.observe() }.fillMaxSize().then(bottomSpace)) {
        val title = live.title.takeIf { live.sessionId == currentId && !empty }.orEmpty().ifBlank {
            conv?.turns?.firstOrNull()?.user?.text?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.sugar_new_conversation)
        }
        androidx.compose.runtime.key(currentId) {
            SessionHeaderPanel(vm, title, live, conv, onMenu, onSettings, openBrowser.takeIf { browserAvailable }, onDesktop)
        }
        val agentDisplay by vm.agentDisplay.collectAsStateWithLifecycle()
        val screenRoute by vm.screenRoute.collectAsStateWithLifecycle()
        agentDisplay?.takeIf { conv != null && live.running }?.let { AgentPreview(vm, it) }
        CompositionLocalProvider(LocalImageDraft provides composer.takeIf { live.sessionId == currentId && it.sessionId == currentId }) {
            ConversationBody(vm, currentId, live, conv, empty, composer, actions,
                lineage, artifacts, streams, onSettings, Modifier.weight(1f).fillMaxWidth(),
                animateHome = !drawerOpen && !browserOpen && !pickerOpen && boardId == null && !waitingOnUser)
        }
        if (conv != null) {
            if (!empty) Spacer(Modifier.height(6.dp))
            BottomDock(vm, composer, settings, live, conv, onAutomation, empty, onSettings, onSetup, takePicture,
                engineState, screenRoute, downloads, locateDownload)
        }
    }
    if (pickerOpen) {
        val current by vm.model.collectAsStateWithLifecycle()
        val nativeAvailable by vm.nativeDeepSeekAvailable.collectAsStateWithLifecycle(initialValue = false)
        val modelPending by vm.modelChangePending.collectAsStateWithLifecycle()
        ModelPickerBackdrop(composerOutsideTap, onEdit = returnToEditor, onDismiss = closeModelPicker)
        val remote by vm.remote.collectAsStateWithLifecycle()
        val connection = remote?.state as? RemoteState.Connected
        val remoteId = live.hostId
        if (remoteId != null) {
            if (!live.running && remoteId == remote?.hostId && connection?.phoneModels == true) {
                PhoneModelPanel(vm, remoteId, currentId, connection, pickerHeight, Modifier.align(Alignment.BottomCenter),
                    closeModelPicker) { if (modelPicker.reservedHeightPx > 0) returnToEditor() else closeModelPicker() }
            } else LaunchedEffect(Unit) { closeModelPicker() }
        } else SugarModelPicker(
            current, settings, pickerHeight, nativeAvailable, modelPending,
            onManage = { closeModelPicker(); onSettings("Model") },
            onConfirm = { provider, model, effort, effortChanged ->
                vm.confirmModelSelection(currentId, provider, model, effort, effortChanged)
                if (modelPicker.reservedHeightPx > 0) returnToEditor() else closeModelPicker()
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
    }
    }
    }
    if (browserOpen) BrowserScreen(
        controller = if (replyRequest != null) vm.browsers.replyLinks else vm.browsers,
        ownerId = if (replyRequest != null) "model-reply-link-viewer" else currentId,
        scope = browserScope,
        modifier = Modifier.fillMaxSize(),
        request = replyRequest,
        onCapture = if(replyRequest==null && composer.sessionId==currentId && !waitingOnUser && composer.images.isEmpty()) ({ image ->
            if (vm.currentId.value==composer.sessionId && composer.images.isEmpty()) {
                composer.images.add(image); composer.focusRequest++; browserOpen=false
            }
        }) else null,
        floating = true,
        onClose = { browserOpen = false },
    )
    requestedFile?.takeIf { it.sessionId == currentId && view == SessionView.Chat }?.let { file ->
        CompositionLocalProvider(LocalImageDraft provides composer.takeIf { it.sessionId == file.sessionId }) {
        io.github.jackwener.dsh.feature.sessiondetails.WorkspaceFilePreview(
            repository = vm.workspaceRepository,
            sessionId = file.sessionId,
            rootPath = file.rootPath,
            relativePath = file.relativePath,
            ensureReady = { vm.ensureWorkspace(file.sessionId) },
            onDismiss = { vm.requestedWorkspaceFile.compareAndSet(file, null) },
        )
        }
    }
}

@Composable
private fun ConversationBody(
    vm: HomeViewModel, currentId: String, live: SessionLive, conv: Conversation?,
    empty: Boolean, composer: ComposerState, actions: MessageActions,
    lineage: io.github.jackwener.dsh.core.session.Lineage, artifacts: WorkspaceArtifacts?,
    streams: androidx.compose.runtime.saveable.SaveableStateHolder, onSettings: (String?) -> Unit, modifier: Modifier,
    animateHome: Boolean,
) {
    // Each conversation's list position and tail-following outlive 轨迹 and switching away (#76).
    Box(modifier) {
        when {
            conv == null -> Unit
            empty -> EmptyHero(vm, animateHome, onQuickStart = { text ->
                composer.text = text
                composer.focusRequest++
            })
            else -> streams.SaveableStateProvider("chat/$currentId") {
                BuddyOverlay(vm, currentId, conv.turns.lastOrNull()?.startTime ?: Long.MAX_VALUE) {
                    ChatStream(conv, live, rememberLazyListState(), onRetry = vm::retry,
                        onContinue = { vm.continueTask() }, onOpenSettings = { onSettings(it) },
                        modifier = Modifier.fillMaxSize().layout { measurable, constraints ->
                            // The 44 dp title sits in a 60 dp bar: lift the fade across its 8 dp bottom gap.
                            val overlap = 8.dp.roundToPx()
                            val placeable = measurable.measure(constraints.offset(vertical = overlap))
                            layout(placeable.width, constraints.constrainHeight(placeable.height - overlap)) {
                                placeable.placeRelative(0, -overlap)
                            }
                        },
                        actions = actions.takeIf { live.hostId == null },
                        lineage = lineage, onOpenSession = vm::open,
                        artifacts = artifacts?.takeIf { it.sessionId == currentId && live.hostId == null },
                        showRunStatusInStream = false, fadeTopEdge = true)
                }
            }
        }
    }
}

@Composable
private fun EmptyHero(vm: HomeViewModel, animateHome: Boolean, onQuickStart: (String) -> Unit) {
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val status by vm.rowStatus.collectAsStateWithLifecycle()
    val currentId by vm.currentId.collectAsStateWithLifecycle()
    val recent = remember(sessions, currentId) {
        sessions.filter { it.id != currentId && !it.archived && it.parentId == null && it.title.isNotBlank() }
            .maxByOrNull { it.updatedAt }
    }
    val remote = vm.remote.collectAsStateWithLifecycle().value
    val recentStatus = recent?.let { status[it.id] } ?: RowStatus.Idle
    if (remote == null) {
        androidx.compose.runtime.key(currentId) {
            HomeStarlight(recent, recentStatus, animateHome = animateHome, onOpen = vm::open, onQuickStart = onQuickStart)
        }
    } else {
        HomeHero(remote.host?.name, recent, recentStatus, onOpen = vm::open, onQuickStart = onQuickStart)
    }
}

@Composable
private fun HomeHero(
    remoteHost: String?,
    recent: io.github.jackwener.dsh.core.data.SessionEntity?, recentStatus: RowStatus,
    onOpen: (String) -> Unit, onQuickStart: (String) -> Unit,
) {
    val c = Dsh.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    val shortcuts = remember {
        listOf(
            Triple(R.string.sugar_quick_files, R.string.sugar_quick_files_prompt, SugarCandy.File),
            Triple(R.string.sugar_quick_research, R.string.sugar_quick_research_prompt, SugarCandy.Search),
            Triple(R.string.sugar_quick_script, R.string.sugar_quick_script_prompt, SugarCandy.Tool),
            Triple(R.string.sugar_quick_summary, R.string.sugar_quick_summary_prompt, SugarCandy.Context),
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val compact = maxHeight < 390.dp
        val columns = if (maxWidth < 320.dp || LocalDensity.current.fontScale >= 1.5f) 1 else 2
        val viewportHeight = maxHeight
        val mascotSize = if (compact) 92.dp else (maxHeight * .28f).coerceIn(116.dp, 196.dp)
        val shortcutShape = RoundedCornerShape(14.dp)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = viewportHeight)
            .padding(horizontal = 16.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(1f))
            HomeMascot(mascotSize)
            Text(stringResource(R.string.sugar_default_greeting), Modifier.padding(top = 12.dp),
                style = if (compact) DshType.xl24 else DshType.display30, color = c.labelPrimary)
            remoteHost?.let { Text(stringResource(R.string.remote_hero, it), Modifier.padding(top = 6.dp),
                style = DshType.xs13, color = c.labelSecondary) }
            Spacer(Modifier.weight(1.5f))
            if (!compact) Column(Modifier.widthIn(max = 540.dp).fillMaxWidth().padding(top = 20.dp)
                .background(if (c.isDark) c.bgLayer1 else Color.White, RoundedCornerShape(22.dp)).padding(horizontal = 12.dp, vertical = 6.dp)) {
                recent?.let { session ->
                    val candy = when (recentStatus) {
                        RowStatus.Running -> SugarCandy.Tool
                        RowStatus.Approval, RowStatus.Question -> SugarCandy.Confirm
                        RowStatus.Idle -> SugarCandy.Done
                    }
                    val state = when (recentStatus) {
                        RowStatus.Running -> stringResource(R.string.reply_process_running)
                        RowStatus.Approval, RowStatus.Question -> stringResource(R.string.waiting_approval)
                        RowStatus.Idle -> null
                    }
                    val time = remember(session.updatedAt) { Fmt.relative(context, session.updatedAt) }
                    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).clip(shortcutShape)
                        .pressable({ onOpen(session.id) }, shortcutShape)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SugarCandyMark(candy, 18.dp)
                        Column(Modifier.weight(1f)) {
                            Text(session.title, style = DshType.s14m, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(state, time).joinToString(" · "), style = DshType.xxs12, color = c.labelSecondary)
                        }
                        io.github.jackwener.dsh.core.designsystem.DIcon(R.drawable.dsw_chevron_right_outline, size = 16.dp, tint = c.labelSecondary)
                    }
                    io.github.jackwener.dsh.core.designsystem.HDivider(Modifier.padding(horizontal = 8.dp))
                }
                shortcuts.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (label, prompt, candy) ->
                            val text = stringResource(prompt)
                            Row(Modifier.weight(1f).heightIn(min = 54.dp).clip(shortcutShape)
                                .pressable({ onQuickStart(text) }, shortcutShape).padding(horizontal = 8.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                SugarCandyMark(candy, 18.dp)
                                Text(stringResource(label), Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Bottom dock: [todo dock | queue dock] above the composer slot (approval ▸ permission ▸ question ▸ composer). */
@Composable
private fun BottomDock(vm: HomeViewModel, composer: ComposerState, settings: Settings, live: SessionLive, conv: Conversation,
                       onAutomation: () -> Unit, empty: Boolean, onSettings: (String?) -> Unit, onSetup: () -> Unit, onTakePicture: () -> Unit,
                       engineState: io.github.jackwener.dsh.core.engine.EngineState, screenRoute: io.github.jackwener.dsh.core.capability.ScreenRoute,
                       downloads: List<BackgroundDownload>, locateDownload: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (live.running) TodoDock(conv.todos, writtenThisTurn = conv.turns.lastOrNull()?.let { it.status == io.github.jackwener.dsh.core.session.TurnStatus.Running && it.todos != null } == true)
        QueueDock(live.queue, onEdit = { q ->
            vm.editQueued(q.id)?.let { text ->
                composer.text = if (composer.text.isEmpty()) text else text + "\n\n" + composer.text
                composer.focusRequest++
            }
        }, onDelete = { vm.removeQueued(it.id) }, onSendNow = { vm.sendQueuedNow(it.id) })
        if (live.running && !live.hasActionCard) Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            RunningIndicator(live, conv.turns.lastOrNull(), engineState, screenRoute, docked = true)
        }
        DownloadChips(downloads, locateDownload)
        if (settings.setupSkipped) {
            DButton(stringResource(R.string.setup_resume), onSetup, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                variant = io.github.jackwener.dsh.core.designsystem.BtnVariant.Outline)
        }
        Box(Modifier.padding(horizontal = 12.dp)) {
            ComposerSlot(vm, composer, settings, live, conv, hero = empty, onAutomation = onAutomation,
                sugarSettings = onSettings, onTakePicture = onTakePicture)
        }
    }
}

/** First non-null wins: permission card, approval card, question card, composer. */
@Composable
fun ComposerSlot(vm: ConversationController, composer: ComposerState, settings: Settings, live: SessionLive, conv: Conversation, hero: Boolean,
                 onAutomation: (() -> Unit)? = null, showChips: Boolean = true, canSendEmpty: Boolean = false,
                 sugarSettings: ((String?) -> Unit)? = null,
                 onTakePicture: (() -> Unit)? = null,
                 honorDraftFocusRequests: Boolean = true,
                 prepare: (String) -> String = { it }) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val modelChangePending by vm.modelChangePending.collectAsStateWithLifecycle()
    val model by vm.model.collectAsStateWithLifecycle()
    val remote by vm.remote.collectAsStateWithLifecycle()
    val nativeDeepSeekAvailable by vm.nativeDeepSeekAvailable.collectAsStateWithLifecycle(initialValue = false)
    // 工作目录 (#76): a folder of the agent's workspace, picked in the system folder picker (the DSH root).
    val workingDirectory by vm.workingDirectory.collectAsStateWithLifecycle()
    val home = remember { io.github.jackwener.dsh.core.platform.Workspace.home(context) }
    val pickFolder = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val dir = runCatching { java.io.File(vm.workspaceRepository.folderPath(uri)) }.getOrNull()?.takeIf { it.isDirectory }
        if (dir == null) android.widget.Toast.makeText(context, R.string.workdir_outside, android.widget.Toast.LENGTH_LONG).show()
        else vm.setWorkingDirectory(dir.path) { ok -> if (!ok) android.widget.Toast.makeText(context, R.string.workdir_failed, android.widget.Toast.LENGTH_LONG).show() }
    }
    val send: () -> Unit = send@{
        val space = io.github.jackwener.dsh.core.ecosystem.explicitJianSpace(composer.text.removePrefix("/goal ").removePrefix("/plan "))
        val outgoing = composer.outgoingText(context)
        val text = prepare(when {
            outgoing.startsWith("/plan ") -> "请为以下任务制定分步计划，先列出步骤和验收条件，等我确认后再执行。\n" + outgoing.removePrefix("/plan ")
            outgoing.startsWith("/goal ") -> "请以以下目标为准推进任务，说明完成标准，执行后核对结果。\n" + outgoing.removePrefix("/goal ")
            else -> outgoing
        })
        val images = composer.images.map { it.mime to it.base64 }
        val editing = composer.editing
        composer.clear()
        // 编辑 (#2): the edited message goes to a new version of the conversation.
        if (editing != null) vm.resend(editing.messageId, io.github.jackwener.dsh.core.session.ForkKind.Edit, text, images, editing.attachments, space)
        else vm.send(text, images, space = space, now = settings.busySend == io.github.jackwener.dsh.core.data.BusySend.Steer)
    }
    // Queued messages the run never sent (stopped / failed) come back into the composer.
    LaunchedEffect(live.sessionId, live.restoredDraft) {
        val draft = live.restoredDraft ?: return@LaunchedEffect
        composer.text = listOf(draft, composer.text).filter { it.isNotBlank() }.joinToString("\n\n")
        vm.consumeRestoredDraft()
    }
    val modelNotice = live.model?.takeIf { model.fellBack }?.let {
        stringResource(R.string.session_model_gone, modelLabel(it.model), modelLabel(model.choice.model))
    }
    val connected = remote?.state as? io.github.jackwener.dsh.core.remote.RemoteState.Connected
    val host = live.hostId
    val phonePicker: (@Composable () -> Unit)? = if (host != null && host == remote?.hostId && connected?.phoneModels == true) {
        { PhonePicker(vm, host, live.sessionId, connected, live.running) }
    } else null
    val actions = ComposerActions(
        onNewSession = if (conv.isEmpty) null else ({ vm.newSession() }),
        onAutomation = onAutomation,
        onPlan = { composer.text = planDraft(composer.text, true); composer.focusRequest++ },
        onGoal = { composer.text = "/goal " + composer.text.removePrefix("/plan ").removePrefix("/goal ") ; composer.focusRequest++ },
        onWorkingDirectory = if (remote != null) null else ({
            val ws = io.github.jackwener.dsh.core.platform.Workspace
            val selectedPath = workingDirectory ?: vm.workspaceRepository.rootDirectory().path
            val sharedRoot = android.os.Environment.getExternalStorageDirectory().path
            val start = if (selectedPath.startsWith("$sharedRoot/")) android.provider.DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", "primary:" + selectedPath.removePrefix("$sharedRoot/"))
            else ws.documentUri(context, java.io.File(selectedPath))
            runCatching { pickFolder.launch(start ?: ws.rootDocumentUri(context)) }
                .onFailure { android.widget.Toast.makeText(context, R.string.workspace_no_files_app, android.widget.Toast.LENGTH_LONG).show() }
        }),
        workingDirectory = workingDirectory?.takeIf { remote == null }?.let { io.github.jackwener.dsh.core.platform.Workspace.displayPath(home.path, it) },
    )
    when {
        live.takeover != null -> TakeoverCard(live.takeover) { vm.answerTakeover(live.takeover.requestKey, it) }
        live.permission != null -> PermissionCard(live.permission) { vm.answerPermission(live.permission.requestKey, it) }
        live.approval != null -> ApprovalCard(live.approval) { vm.approve(live.approval, it) }
        live.question != null -> QuestionCard(live.question, onSubmit = { vm.answer(live.question, it) }, onSkip = { vm.skipQuestion(live.question) })
        sugarSettings != null && onTakePicture != null -> SugarComposer(
            composer, model.choice,
            onSend = send, onStop = { vm.stop(live.sessionId) }, running = live.running,
            onTakePicture = onTakePicture, actions = actions,
            modelNotice = modelNotice, remoteLabel = remote?.label, phonePicker = phonePicker,
            nativeDeepSeekAvailable = nativeDeepSeekAvailable,
        )
        else -> Composer(
            composer, live.running, live.preset, vm::setPreset, model.choice, settings.providers, vm::setModel, conv.contextTokens,
            onSend = send,
            onStop = { vm.stop(live.sessionId) },
            // #53: this conversation's own model is gone; the next message runs on the default.
            modelNotice = modelNotice,
            hero = hero,
            actions = actions,
            showChips = showChips,
            canSendEmpty = canSendEmpty,
            modelChangePending = modelChangePending,
            remoteLabel = remote?.label, phonePicker = phonePicker,
            nativeDeepSeekAvailable = nativeDeepSeekAvailable,
            honorDraftFocusRequests = honorDraftFocusRequests,
        )
    }
}
