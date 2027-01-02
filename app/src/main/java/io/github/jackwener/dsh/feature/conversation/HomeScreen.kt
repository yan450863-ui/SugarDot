package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.mainchat.ChatRecords
import io.github.jackwener.dsh.core.session.IntentKind
import io.github.jackwener.dsh.core.session.MissionAction
import io.github.jackwener.dsh.core.session.taskIntent
import io.github.jackwener.dsh.core.session.taskStatusQuery
import io.github.jackwener.dsh.core.session.taskDraft
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.TextButton
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.toArgb
import io.github.jackwener.dsh.core.feedback.RepositoryAccess
import io.github.jackwener.dsh.core.platform.Browser
import kotlinx.coroutines.CompletableDeferred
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
import io.github.jackwener.dsh.core.session.ApprovalOutcome
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.feature.settings.ConnectionFeedback
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.LocalSkin
import io.github.jackwener.dsh.core.designsystem.LocalWallInk
import io.github.jackwener.dsh.core.designsystem.findActivity
import io.github.jackwener.dsh.core.designsystem.LocalDshColors
import io.github.jackwener.dsh.core.designsystem.composerPadding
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
fun HomeScreen(vm: HomeViewModel, onSettings: (String?) -> Unit, onAutomation: () -> Unit) {
    val menus = rememberHomeMenus()
    val drawerLayer = remember { DrawerLayer() }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val status by vm.rowStatus.collectAsStateWithLifecycle()
    val currentId by vm.currentId.collectAsStateWithLifecycle()
    val panelLive = vm.live.collectAsStateWithLifecycle()
    val (panelId, panelHost, panelRunning) = remember(panelLive) {
        derivedStateOf { panelLive.value.let { Triple(it.sessionId, it.hostId, it.running) } }
    }.value
    if (panelHost == null && panelId == currentId)
        PhoneRequests(vm, currentId, panelRunning)
    val panelComposer = rememberComposerState(panelId)
    val board = rememberSaveable(currentId) { mutableStateOf<String?>(null) }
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
    val browserContext = androidx.compose.ui.platform.LocalContext.current
    val browserColors by rememberUpdatedState(Dsh.colors)
    var repoReturn by remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    val manageRepos = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        repoReturn?.complete(Unit)
        repoReturn = null
    }
    LaunchedEffect(vm, homeLifecycle) {
        homeLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.repositoryAccess.openKeychain.collect { request ->
                if (shownSession != request.sessionId || !request.accepted.isActive) return@collect
                if (request.returned == null) {
                    if (request.accepted.complete(true)) onSettings("github-connect")
                } else {
                    val intent = Browser.signInIntent(browserContext, RepositoryAccess.MANAGE_REPOS,
                        browserColors.isDark, browserColors.bgBase.toArgb())
                    val opened = try { manageRepos.launch(intent); true }
                        catch (_: android.content.ActivityNotFoundException) { false }
                        catch (_: SecurityException) { false }
                    if (opened) repoReturn = request.returned
                    request.accepted.complete(opened)
                }
            }
        }
    }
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
    val allPairedHosts by vm.hosts.collectAsStateWithLifecycle()
    val hosts = allPairedHosts.filter { it.workspaceHost }
    val remoteStates by vm.remoteStates.collectAsStateWithLifecycle()
    val desktop = hosts.firstOrNull { it.id == host && (it.desktopBridge || it.webHost) }
    if (desktop?.desktopBridge == true) {
        ConnectionFeedback(desktop.id, remoteStates[desktop.id] ?: RemoteState.Idle, desktop = true)
    }
    val browser = remember(desktop?.id) { DesktopBrowse() }
    val inDesktop = desktop != null && (desktop.webHost || !browser.phoneChat)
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
        if (desktop?.webHost != true) return@LaunchedEffect
        val saved = vm.desktopSession(desktop) ?: return@LaunchedEffect
        if (!browser.navigated) {
            browser.restore(saved)
        }
    }
    val projectIndex by vm.workspaceRepository.state.collectAsStateWithLifecycle()
    val downloads by vm.downloads.tasks.collectAsStateWithLifecycle()
    val tasks by vm.tasks.collectAsStateWithLifecycle()
    val taskMarks by vm.taskDrawerHistory.state.collectAsStateWithLifecycle()
    val visibleDownloads = downloads.filter {
        temporary == null && it.binding.sessionId == currentId && it.drawerKey !in taskMarks.hidden
    }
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
    if (!inDesktop && temporary == null && !leftActive && !rightActive && detailView == SessionView.Chat && panelId == currentId) {
        val currentTask = visibleTasks.firstOrNull { it.session.id == currentId }
        val chips = visibleDownloadChips(visibleDownloads, System.currentTimeMillis())
        LifecycleResumeEffect(currentTask?.visitKey, chips.map { it.drawerKey }) {
            vm.taskDrawerHistory.markForeground(currentTask, chips)
            onPauseOrDispose {}
        }
    }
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
            panelPage = HeaderPage.Menu
            focusedDownloadId = null
            recordId = null
            if (vm.view.value == SessionView.Details) vm.closeDetails()
        }
        hadRightDrawer = rightActive
    }
    BackHandler(inDesktop && (browser.id != null || desktop?.webHost == false) && !leftActive && !rightActive) {
        if (browser.id != null) leaveDesktop() else vm.setWorkspace(null)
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
    val desktopFeed = desktop?.let { selected ->
        rememberDesktopDrawer(vm, selected, remoteStates[selected.id] ?: RemoteState.Idle,
            browser, leftActive || (inDesktop && browser.id == null), ::showDesktop)
    }
    val webFeed = desktopFeed?.takeIf { it.web }
    CapsulePreviewHost {
        HomeMenus(menus, leftActive, rightActive, detailView == SessionView.Details,
            dismissLayer = drawerLayer::dismiss,
            onBeginSwipe = { fromChat, toRightMenu ->
                focusManager.clearFocus()
                keyboard?.hide()
                if (fromChat && toRightMenu) {
                    panelPage = if (temporary != null || vm.taskDrawerHistory.hasNews(visibleDownloads, visibleTasks, currentId)) {
                        HeaderPage.Tasks
                    } else HeaderPage.Menu
                }
            },
            left = {
                ProjectPicker(vm) { createProject, _, projectFeedback ->
                    val local = host == null
                    val update by vm.updater.state.collectAsStateWithLifecycle()
                    val newer = update.manifest?.let { it.versionCode > vm.updater.installedVersionCode } == true
                    SessionDrawer(
                        onUpdate = if (newer && !vm.updater.localOnly) vm.updater::showPrompt else null,
                        sessions = if (webFeed != null) emptyList() else sessions, status = status, currentId = currentId,
                        tasks = if (local) visibleTasks else emptyList(),
                        layer = drawerLayer,
                        onNew = {
                            if (webFeed != null) webFeed.create("dsh")
                            else if (host == null || hosts.any { it.id == host && !it.webHost }) {
                                leaveDesktop(); browser.phoneChat = true; vm.newSession(null); scope.launch { menus.show(HomeMenu.Closed) }
                            }
                        },
                        onTemporary = if (local) ({ vm.openTemporary(); scope.launch { menus.show(HomeMenu.Closed) } }) else null,
                        onOpen = { leaveDesktop(); browser.phoneChat = true; vm.open(it); scope.launch { menus.show(HomeMenu.Closed) } },
                        onSettings = { section -> scope.launch { menus.show(HomeMenu.Closed) }; onSettings(section) },
                        onRename = vm::rename, onPin = vm::pin, onMove = vm::moveSessionToProject, onArchive = vm::archive, onDelete = vm::delete, onBatch = vm::batchSessions,
                        projectIndex = projectIndex.takeIf { local },
                        projectRepository = vm.workspaceRepository.takeIf { local },
                        onNewInProject = { projectId ->
                            if (projectId != null) vm.newSessionInProject(projectId) else vm.selectProject(null)
                            scope.launch { menus.show(HomeMenu.Closed) }
                        },
                        onCreateProject = createProject.takeIf { local },
                        projectFeedback = { if (local) projectFeedback() },
                        desktop = desktopFeed,
                        workspaceId = host,
                        hosts = hosts,
                        remoteStates = remoteStates,
                        onSwitchWorkspace = { target ->
                            browser.select(null)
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
                        onExit = { leaveDesktop(); if (desktop.webHost) openDesktop() },
                        onRefresh = { vm.connectRemote(desktop.id); browser.refresh++ },
                        close = { scope.launch { menus.show(HomeMenu.Closed) } })
                    return@right
                }
                val entries = remember(visibleDownloads, visibleTasks) { drawerTasks(visibleDownloads, visibleTasks) }
                SessionPanel(vm, panelPage, recordId, temporary == null,
                    openBoard = { id ->
                        if (vm.view.value != SessionView.Chat) vm.closeDetails()
                        board.value = id
                        scope.launch { menus.show(HomeMenu.Closed) }
                    },
                    command = { prefix ->
                        if (vm.view.value != SessionView.Chat) vm.closeDetails()
                        panelComposer.text = taskDraft(panelComposer.text, if (prefix.trim() == "/goal") IntentKind.Goal else IntentKind.Plan)
                        scope.launch {
                            menus.show(HomeMenu.Closed)
                            if (vm.currentId.value == panelComposer.sessionId) panelComposer.focusRequest++
                        }
                    },
                    taskCount = vm.taskDrawerHistory.unseenCount(visibleDownloads, visibleTasks, currentId),
                    onPage = { panelPage = it; recordId = null }, onSettings = onSettings,
                    close = { scope.launch { menus.show(HomeMenu.Closed) } }) {
                    val taskProjection by vm.conversationBySession.collectAsStateWithLifecycle()
                    if (menus.settledValue == HomeMenu.Right && menus.targetValue == HomeMenu.Right) {
                        LifecycleResumeEffect(visibleDownloads, visibleTasks) {
                            vm.taskDrawerHistory.markViewed(visibleDownloads, visibleTasks, allDownloads = downloads)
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
                    drawerOpen = leftActive || rightActive, feed = desktopFeed)
            } else if (host != null && hosts.none { it.id == host }) {
                DesktopEmpty(stringResource(R.string.loading), Modifier.fillMaxSize())
            } else if (temporary != null) androidx.compose.runtime.key(temporary) {
                temporary?.let { chat -> TemporaryPane(chat, { vm.sendTemporary(chat) }, vm::stopTemporary, onMenu = { scope.launch { menus.show(HomeMenu.Left) } }) }
            } else ConversationPane(vm, panelComposer, board, leftActive || rightActive, onMenu = {
                focusManager.clearFocus()
                keyboard?.hide()
                scope.launch { menus.show(HomeMenu.Left) }
            }, onSettings = onSettings, onAutomation = onAutomation,
                downloads = visibleDownloads,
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
    DownloadDialogs(vm, visibleDownloads, openDownloadId, inspectDownloadId) {
        openDownloadId = null
        inspectDownloadId = null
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
private fun ConversationPane(vm: HomeViewModel, composer: ComposerState, board: androidx.compose.runtime.MutableState<String?>, drawerOpen: Boolean,
                             onMenu: () -> Unit, onSettings: (String?) -> Unit, onAutomation: () -> Unit,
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
    var splitHtml by remember(currentId) { mutableStateOf<String?>(null) }
    var fullHtml by remember(currentId, splitHtml) { mutableStateOf(false) }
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
        if (live.sessionId == vm.id) prefill?.let { composer.text = it; composer.focusRequest++; vm.prefill.value = null }
    }
    val streams = rememberSaveableStateHolder()
    val browserAvailable = live.hostId == null && live.sessionId == currentId
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    BackHandler(!drawerOpen && view != SessionView.Chat, onBack = vm::closeDetails)
    // The projection is built asynchronously. Feeding another session's rows to a restored list
    // can clamp its saved scroll position before its own rows arrive.
    val conv = projection?.second?.takeIf { projection?.first == currentId && live.sessionId == currentId }
    val empty = conv?.isEmpty == true && !live.running && composer.outgoing == null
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
    var boardId by board
    val boardContext = androidx.compose.ui.platform.LocalContext.current
    boardId?.let { id ->
        if (live.hostId == null && conv != null && composer.sessionId == currentId) androidx.compose.runtime.key(currentId, id) {
            BoardEditor(composer, id, conv.canvas[id], { vm.id == currentId }, live.running) { boardId = null }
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
        val homeMotion = rememberHomeMotion()
        val period = rememberHomePeriod(empty)
        val ink = HomeBackdrop(empty, period, homeMotion)
        if (ink.top != Color.Unspecified && !drawerOpen && !browserOpen && boardId == null &&
            requestedFile == null && view == SessionView.Chat && !fullHtml) {
            val host = androidx.compose.ui.platform.LocalView.current
            val dark = Dsh.colors.isDark
            androidx.compose.runtime.DisposableEffect(host, ink.top, dark) {
                val bars = host.context.findActivity()?.window?.let { androidx.core.view.WindowCompat.getInsetsController(it, host) }
                bars?.isAppearanceLightStatusBars = ink.top == Color.Black
                onDispose { bars?.isAppearanceLightStatusBars = !dark }
            }
        }
        val unobstructed = !drawerOpen && !browserOpen && !pickerOpen && boardId == null && !waitingOnUser
        GitHubStarPrompt(vm.updater, idle = empty && unobstructed && view == SessionView.Chat &&
            composer.isEmpty && composer.quote == null && prefill == null && requestedFile == null)
        val headerColors = if (empty) homeColors(period) else Dsh.colors
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
            .onSizeChanged { modelPicker.viewportHeightPx = it.height }) {
    val bottomSpace = composerBottomSpace(modelPicker, pickerOpen, drawerOpen)
    Column(with(composerOutsideTap) { Modifier.observe() }.fillMaxSize().then(bottomSpace)) {
        val title = live.title.takeIf { live.sessionId == currentId && !empty }.orEmpty().ifBlank {
            conv?.turns?.firstOrNull()?.user?.text?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.sugar_new_conversation)
        }
        if (!fullHtml) androidx.compose.runtime.key(currentId) {
            CompositionLocalProvider(LocalDshColors provides headerColors, LocalWallInk provides ink) {
                SessionHeaderPanel(vm, title, live, conv, onMenu, onSettings, openBrowser.takeIf { browserAvailable }, onDesktop)
            }
            ThemeTrialBar()
        }
        splitHtml?.let { html ->
            BackHandler(!drawerOpen && requestedFile == null && !pickerOpen) {
                if (fullHtml) fullHtml = false else splitHtml = null
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DButton(stringResource(if (fullHtml) R.string.user_msg_collapse else R.string.html_full), { fullHtml = !fullHtml })
                DButton(stringResource(R.string.close), { splitHtml = null })
            }
            io.github.jackwener.dsh.feature.sessiondetails.StaticHtmlPreview(html, Modifier.weight(1f).fillMaxWidth(), interactive = true)
        }
        if (!fullHtml) {
        val agentDisplay by vm.agentDisplay.collectAsStateWithLifecycle()
        agentDisplay?.takeIf { conv != null && live.running }?.let { AgentPreview(vm, it) }
        CompositionLocalProvider(LocalWallInk provides ink) {
            CompositionLocalProvider(LocalImageDraft provides composer.takeIf { live.sessionId == currentId && it.sessionId == currentId }) {
                ConversationBody(vm, currentId, live, conv, empty, actions,
                    lineage, artifacts, streams, onSettings, Modifier.weight(1f).fillMaxWidth(),
                    period = period, homeMotion = homeMotion,
                    animateHome = unobstructed)
            }
            if (conv != null) {
                if (!empty) Spacer(Modifier.height(6.dp))
                BottomDock(vm, composer, settings, live, conv, onAutomation, empty, onSettings, takePicture,
                    downloads, locateDownload)
            }
        }
        }
    }
    if (pickerOpen) {
        val current by vm.model.collectAsStateWithLifecycle()
        val nativeAvailable by vm.nativeDeepSeekAvailable.collectAsStateWithLifecycle(initialValue = false)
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
            current, vm.fastRoute(currentId), settings, pickerHeight, nativeAvailable,
            onManage = { closeModelPicker(); onSettings("Model") },
            onConfirm = { provider, model, effort, effortChanged, fast ->
                vm.confirmModelSelection(currentId, provider, model, effort, effortChanged, fast)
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
        val statuses by vm.rowStatus.collectAsStateWithLifecycle()
        val index by vm.workspaceRepository.state.collectAsStateWithLifecycle()
        io.github.jackwener.dsh.feature.sessiondetails.WorkspaceFilePreview(
            repository = vm.workspaceRepository,
            sessionId = file.sessionId,
            rootPath = file.rootPath,
            relativePath = file.relativePath,
            forcePreview = file.preview,
            onSplit = { splitHtml = it },
            canMove = !live.running && index.bindings.values.none { binding ->
                binding.rootPath == file.rootPath && statuses[binding.sessionId]?.let { it != RowStatus.Idle } == true
            },
            onMoved = { artifacts?.let { it.fileRevision++ } },
            ensureReady = { vm.ensureWorkspace(file.sessionId) },
            onDismiss = { vm.requestedWorkspaceFile.compareAndSet(file, null) },
        )
        }
    }
}

@Composable
private fun ConversationBody(
    vm: HomeViewModel, currentId: String, live: SessionLive, conv: Conversation?,
    empty: Boolean, actions: MessageActions,
    lineage: io.github.jackwener.dsh.core.session.Lineage, artifacts: WorkspaceArtifacts?,
    streams: androidx.compose.runtime.saveable.SaveableStateHolder, onSettings: (String?) -> Unit, modifier: Modifier,
    animateHome: Boolean, period: HomePeriod, homeMotion: Boolean,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val navigation = remember(context) { context.getSharedPreferences("conversation-navigation", 0) }
    val recentKey = "recent/${live.hostId.orEmpty()}"
    var visitedChat by rememberSaveable(recentKey) { mutableStateOf(false) }
    LaunchedEffect(currentId, recentKey, conv?.isEmpty) {
        if (conv?.isEmpty == false) {
            visitedChat = true
            navigation.edit().putString(recentKey, currentId).apply()
        }
    }
    // Each conversation's list position and tail-following outlive 轨迹 and switching away (#76).
    Box(modifier) {
        AnimatedVisibility(visible = empty,
            enter = if (homeMotion && visitedChat) fadeIn(tween(300)) + scaleIn(tween(380), initialScale = .86f)
                else EnterTransition.None,
            exit = if (homeMotion) fadeOut(tween(280)) + slideOutVertically(tween(320)) { -it / 5 } +
                scaleOut(tween(320), targetScale = .65f) else ExitTransition.None) {
            // Keep the outgoing greeting and task tied to the home that is fading out.
            val homeId = remember { currentId }
            val lastId = remember { navigation.getString(recentKey, null) }
            val returning = remember { visitedChat }
            EmptyHero(vm, homeId, animateHome, lastId, returning, period, homeMotion, empty)
        }
        if (conv != null && !empty) {
            streams.SaveableStateProvider("chat/$currentId") {
                val mission by vm.mission.collectAsStateWithLifecycle()
                val plan = mission?.takeIf { it.session == currentId && live.sessionId == currentId && live.hostId == null }
                val planTurn = plan?.replyAnchor(conv)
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
                        showRunStatusInStream = false, fadeTopEdge = true,
                        planCardTurn = planTurn,
                        planCard = { if (plan != null && planTurn != null) PlanCardHost(vm, plan, live.running || live.hasActionCard) })
                }
            }
        }
    }
}

internal fun recentHomeTask(sessions: List<SessionEntity>, currentId: String, lastId: String?): SessionEntity? {
    val available = sessions.filter { it.id != currentId && !it.archived && it.parentId == null && it.title.isNotBlank() }
    return available.firstOrNull { it.id == lastId } ?: available.maxByOrNull { it.updatedAt }
}

@Composable
private fun EmptyHero(vm: HomeViewModel, currentId: String, animateHome: Boolean, lastId: String?,
                      returning: Boolean, period: HomePeriod, homeMotion: Boolean, visible: Boolean) {
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val status by vm.rowStatus.collectAsStateWithLifecycle()
    val recent = remember(sessions, currentId, lastId) { recentHomeTask(sessions, currentId, lastId) }
    val recentStatus = recent?.let { status[it.id] } ?: RowStatus.Idle
    HomeStarlight(recent, recentStatus, animateHome = animateHome, returning = returning,
        period = period, motionEnabled = homeMotion, onOpen = { if (visible) vm.open(it) })
}

@Composable
private fun BottomDock(vm: HomeViewModel, composer: ComposerState, settings: Settings, live: SessionLive, conv: Conversation,
                       onAutomation: () -> Unit, empty: Boolean, onSettings: (String?) -> Unit, onTakePicture: () -> Unit,
                       downloads: List<BackgroundDownload>, locateDownload: (String) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        QueueDock(live.queue, onEdit = { q ->
            vm.editQueued(q.id)?.let { text ->
                composer.restoreMessage(text)
                composer.focusRequest++
            }
        }, onDelete = { vm.removeQueued(it.id) }, onSendNow = { vm.sendQueuedNow(it.id) })
        DownloadChips(downloads, locateDownload)
        Box(Modifier.fillMaxWidth()) {
            Box(Modifier.composerPadding(LocalSkin.current, live.hasActionCard)) {
                ComposerSlot(vm, composer, settings, live, conv, hero = empty, onAutomation = onAutomation,
                    sugarSettings = onSettings, onTakePicture = onTakePicture, inlinePlan = !empty)
            }
            if (live.running) {
                RunningIndicator(live, conv.turns.lastOrNull(), docked = true,
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 16.dp).offset(y = (-22).dp).zIndex(1f))
            }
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
                 inlinePlan: Boolean = false,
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
    val needsModel = live.hostId == null && model.retiredRoute
    val missionState by vm.mission.collectAsStateWithLifecycle()
    val task = missionState?.takeIf { it.session == live.sessionId && live.hostId == null }
    val intent = remember(composer.text) { taskIntent(composer.text) }
    var expanded by rememberSaveable(live.sessionId, task?.id, task?.phase, task?.revision) {
        mutableStateOf(false)
    }
    var conflict by remember(live.sessionId, task?.ticket) { mutableStateOf(false) }
    var sending by remember(live.sessionId) { mutableStateOf(false) }
    fun notice(id: Int) = android.widget.Toast.makeText(context, id, android.widget.Toast.LENGTH_LONG).show()
    fun operate(op: MissionAction, value: String = "") {
        val key = live.sessionId
        if (sending || vm.id != key || task == null) return
        sending = true
        vm.taskAction(key, task, op, value = value) { ok ->
            sending = false
            if (!ok) notice(R.string.pg_stale)
        }
    }
    fun choose(kind: IntentKind) {
        if (kind == IntentKind.Goal && task?.goal == true && composer.text.isBlank()) expanded = true
        else { composer.text = taskDraft(composer.text, kind); composer.focusRequest++ }
    }
    fun dispatch(op: MissionAction?) {
        if (sending || vm.id != live.sessionId) return
        if (needsModel) { notice(R.string.sugar_select_model); return }
        val draft = composer.text
        val source = composer.outgoingText(context)
        val outgoing = prepare(source)
        val images = composer.images.map { it.mime to it.base64 }
        val space = io.github.jackwener.dsh.core.ecosystem.explicitJianSpace(intent?.body ?: draft)
        val stamp = composer.draftRevision
        sending = true
        vm.taskAction(live.sessionId, task, op, outgoing, draft, images, space) { ok ->
            sending = false
            if (ok && stamp == composer.draftRevision && composer.outgoingText(context) == source &&
                images == composer.images.map { it.mime to it.base64 }) composer.clear()
            if (!ok) notice(R.string.pg_stale)
        }
    }
    val send: () -> Unit = send@{
        if (sending || vm.id != live.sessionId) return@send
        if (composer.editing == null && intent != null && live.hostId != null) { notice(R.string.pg_remote); return@send }
        if (composer.editing == null && intent?.body?.isBlank() == true) {
            if (intent.kind == IntentKind.Goal && task?.goal == true) { expanded = true; composer.text = "" }
            else composer.focusRequest++
            return@send
        }
        if (composer.editing == null) {
            val plain = composer.text.trim().lowercase().trimEnd('。','！','!', '.')
            if (task != null && !task.terminal) {
                val control = when (plain) {
                    "暂停","先停一下","先暂停","先别动","先讨论","先别执行","暂停一下","先不做了","pause","пауза" -> MissionAction.Pause
                    "重新规划","replan","перепланировать" -> MissionAction.Replan
                    "转为目标","switch to goal" -> MissionAction.Promote
                    "停止","取消","停止任务","取消目标","取消任务","取消计划","stop","cancel","остановить" -> MissionAction.Cancel
                    "继续","恢复","continue","resume","продолжить" -> MissionAction.Resume
                    "启动目标","start goal","запустить цель" -> MissionAction.Goal
                    "执行计划","run plan","выполнить план" -> MissionAction.Execute
                    else -> null
                }
                val bare = composer.files.isEmpty() && composer.images.isEmpty() && composer.components.isEmpty() && composer.quote == null
                if (bare && (control != null || taskStatusQuery(plain) || plain in setOf("可以","好","ok"))) {
                    expanded = true
                    if (control == null) composer.text = ""
                    else if (task.transition(control) != null ||
                        control == MissionAction.Replan && task.active && !task.reviewing) {
                        val revision = composer.draftRevision
                        sending = true
                        vm.taskAction(live.sessionId, task, control) { ok ->
                            sending = false
                            if (ok && revision == composer.draftRevision) composer.clear()
                            if (!ok) notice(R.string.pg_stale)
                        }
                    }
                    return@send
                }
                if (live.running || task.active) { notice(R.string.pg_busy); return@send }
                if (intent?.kind == IntentKind.Goal) { conflict = true; return@send }
                if (task.reviewing || intent?.kind == IntentKind.Plan || task.issue == "input") {
                    dispatch(MissionAction.Revise)
                    return@send
                }
            }
            if (intent != null) {
                if (live.running) notice(R.string.pg_busy) else dispatch(null)
                return@send
            }
        }
        if (needsModel) {
            android.widget.Toast.makeText(context, R.string.sugar_select_model, android.widget.Toast.LENGTH_SHORT).show()
            return@send
        }
        val space = io.github.jackwener.dsh.core.ecosystem.explicitJianSpace(composer.text.removePrefix("/goal ").removePrefix("/plan "))
        val outgoing = composer.outgoingText(context)
        // Keep the mode command intact so the engine can enforce read-only planning.
        val text = prepare(outgoing)
        val images = composer.images.map { it.mime to it.base64 }
        val editing = composer.editing
        if (editing == null && !live.running) {
            if (composer.outgoing?.failed == false) return@send
            composer.outgoing = OutgoingMessage(text, images.size, conv.turns.lastOrNull { it.user != null }?.user?.seq)
        }
        val picked = composer.images.toList()
        composer.clear()
        // 编辑 (#2): the edited message goes to a new version of the conversation.
        if (editing != null) vm.resend(editing.messageId, io.github.jackwener.dsh.core.session.ForkKind.Edit, text, images, editing.attachments, space)
        else vm.send(text, images, space = space, now = settings.busySend == io.github.jackwener.dsh.core.data.BusySend.Steer, picked = picked)
    }
    // Queued messages the run never sent (stopped / failed) come back into the composer.
    LaunchedEffect(live.sessionId, live.restoredDraft) {
        val draft = live.restoredDraft ?: return@LaunchedEffect
        composer.restoreMessage(draft, queued = true)
        vm.consumeRestoredDraft()
    }
    val modelNotice = if (needsModel) stringResource(R.string.sugar_select_model)
    else live.model?.takeIf { model.fellBack && !retiredPhoneRoute(it.provider, it.model) }?.let {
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
        onPlan = { choose(IntentKind.Plan) },
        onGoal = { choose(IntentKind.Goal) },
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
    val cardContext = androidx.compose.ui.platform.LocalContext.current
    var receipt by remember(live.sessionId, live.runStartedAt) { mutableStateOf<String?>(null) }
    val reply: (String) -> Boolean = { text ->
        val card = live.takeover ?: live.permission ?: live.approval ?: live.question
        val sent = card != null && vm.messageFromCard(live.sessionId, card, text)
        if (sent) receipt = cardContext.getString(R.string.card_skipped)
        sent
    }
    if (conflict) androidx.compose.material3.AlertDialog(
        onDismissRequest = { conflict = false },
        title = { Text(stringResource(R.string.pg_conflict)) },
        confirmButton = { TextButton({ conflict = false; dispatch(MissionAction.Revise) }) { Text(stringResource(R.string.pg_adjust)) } },
        dismissButton = { TextButton({ conflict = false; dispatch(MissionAction.Replace) }) { Text(stringResource(R.string.pg_replace)) } },
    )
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!live.hasActionCard && task != null && composer.editing == null &&
            task.showControls && !(inlinePlan && task.awaitingPlan && task.replyAnchor(conv) != null)) {
            PlanGoalPanel(task, expanded, { expanded = it }, {
                expanded = false
                if (!task.reviewing) composer.text = taskDraft(composer.text, IntentKind.Plan)
                composer.focusRequest++
                notice(R.string.pg_adjust_hint)
            }, ::operate)
        }
        if (!live.hasActionCard && composer.editing == null && intent != null && composer.text.trimStart().startsWith("/")) {
            ModeLabel(intent.kind) { composer.text = taskDraft(composer.text.trimStart(), null) }
        }
        if (!live.hasActionCard) receipt?.let { PromptReceipt(it) }
        when {
            live.takeover != null -> TakeoverCard(live.takeover, reply) { vm.answerTakeover(live.takeover.requestKey, it) }
            live.permission != null -> PermissionCard(live.permission, reply) { vm.answerPermission(live.permission.requestKey, it) }
            live.approval != null -> ApprovalCard(live.approval, reply) { outcome ->
                if (vm.approve(live.approval, outcome)) receipt = cardContext.getString(when (outcome) {
                    ApprovalOutcome.AllowOnce -> R.string.card_allowed_once
                    ApprovalOutcome.AllowTurn -> R.string.approval_allow_turn
                    ApprovalOutcome.Reject -> R.string.tool_rejected
                })
            }
            live.question != null -> QuestionCard(live.question, onSubmit = { answers ->
                if (vm.answer(live.question, answers)) {
                    val skipped = answers.values.count { it.first.isEmpty() && it.second.isNullOrBlank() }
                    receipt = if (skipped == answers.size) cardContext.getString(R.string.card_skipped)
                        else cardContext.getString(R.string.card_answer_count, answers.size - skipped, skipped)
                }
            }, onSkip = {
                if (vm.skipQuestion(live.question)) receipt = cardContext.getString(R.string.card_skipped)
            })
            sugarSettings != null && onTakePicture != null -> SugarComposer(
                composer, model.choice,
                onSend = send, onStop = { vm.stop(live.sessionId) }, running = live.running,
                onTakePicture = onTakePicture, actions = actions,
                modelNotice = modelNotice, remoteLabel = remote?.label, phonePicker = phonePicker,
                nativeDeepSeekAvailable = nativeDeepSeekAvailable,
            )
            else -> Composer(
                composer, live.running, live.preset, { vm.setPreset(live.sessionId, it) }, model.choice, settings.providers, vm::setModel, conv.contextTokens,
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
                permissionDefault = settings.defaultPreset.takeIf {
                    io.github.jackwener.dsh.core.session.usesLocalPermissionDefault(live.sessionId, live.hostId)
                },
                followsDefault = live.presetOverride == null &&
                    io.github.jackwener.dsh.core.session.usesLocalPermissionDefault(live.sessionId, live.hostId),
                onFollow = { vm.setPreset(live.sessionId, null) },
            )
        }
    }
}
