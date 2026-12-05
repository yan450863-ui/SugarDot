package io.github.jackwener.dsh.feature.conversation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import io.github.jackwener.dsh.core.designsystem.LocalReducedMotion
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import io.github.jackwener.dsh.core.mainchat.ChatRecords
import io.github.jackwener.dsh.core.session.MainConversation
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.feature.browser.ReplyLinkBrowserActivity
import io.github.jackwener.dsh.feature.sessiondetails.ProjectPicker
import io.github.jackwener.dsh.feature.trajectory.TrajectoryView
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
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
    val c = Dsh.colors
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val rightDrawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val status by vm.rowStatus.collectAsStateWithLifecycle()
    val currentId by vm.currentId.collectAsStateWithLifecycle()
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
            rightDrawer.open()
            focusedDownloadId = id
        }
    }
    val retryDownload: (String) -> Unit = { id -> scope.launch { vm.downloads.retry(id) } }
    var recordsRequest by remember { mutableStateOf<ChatRecordsRequest?>(null) }
    var recordReceipt by remember { mutableStateOf<ChatRecordReceipt?>(null) }
    val pendingRecord by vm.requestedMainRecord.collectAsStateWithLifecycle()
    val displayRecords: (ChatRecordsRequest) -> Unit = { request ->
        if (MainConversation.isMain(vm.id) && vm.temporary.value == null) {
            focusManager.clearFocus()
            keyboard?.hide()
            recordsRequest = request
            scope.launch { if (drawer.isOpen) drawer.close(); rightDrawer.open() }
        }
    }
    LaunchedEffect(currentId, temporary, pendingRecord) {
        if (!MainConversation.isMain(currentId) || temporary != null) {
            if (recordsRequest != null) rightDrawer.close()
            recordsRequest = null
            recordReceipt = null
        } else pendingRecord?.let { id ->
            displayRecords(ChatRecordsRequest(id = id))
            vm.requestedMainRecord.value = null
        }
    }
    val leftActive = drawer.isOpen || drawer.targetValue == DrawerValue.Open
    val rightActive = rightDrawer.isOpen || rightDrawer.targetValue == DrawerValue.Open
    var hadRightDrawer by remember { mutableStateOf(false) }
    LaunchedEffect(rightActive) {
        if (hadRightDrawer && !rightActive) { focusedDownloadId = null; recordsRequest = null }
        hadRightDrawer = rightActive
    }
    BackHandler(rightActive) { scope.launch { rightDrawer.close() } }
    BackHandler(leftActive) {
        focusManager.clearFocus()
        keyboard?.hide()
        scope.launch { drawer.close() }
    }
    // Back in front with a conversation open (e.g. from the launcher after a background run): it is seen now.
    LifecycleResumeEffect(currentId) { vm.markSeen(); onPauseOrDispose {} }
    // Leaving the app: the floating ball / quick panel continues this conversation (#83); a new empty one is nothing to continue.
    val context = androidx.compose.ui.platform.LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        io.github.jackwener.dsh.core.session.PanelSession.leftApp(context, vm.id.takeIf { !vm.conversation.value.isEmpty })
    }
    val physicalDirection = LocalLayoutDirection.current
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        ModalNavigationDrawer(
            drawerState = rightDrawer,
            scrimColor = c.scrim,
            gesturesEnabled = rightDrawer.isOpen,
            drawerContent = {
                ModalDrawerSheet(Modifier.widthIn(max = 326.dp).fillMaxWidth(.91f),
                    drawerShape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp),
                    drawerContainerColor = c.sidebar, drawerTonalElevation = 0.dp, windowInsets = WindowInsets(0)) {
                    if (rightActive) CompositionLocalProvider(LocalLayoutDirection provides physicalDirection) {
                        val request = recordsRequest?.takeIf { MainConversation.isMain(currentId) && temporary == null }
                        if (request != null) ChatRecordsPanel(request, { scope.launch { rightDrawer.close() } }) {
                            recordReceipt = it
                            if (it.label != R.string.chat_missing) scope.launch { rightDrawer.close() }
                        } else BackgroundTaskDrawer(visibleDownloads, focusedDownloadId, { scope.launch { rightDrawer.close() } }, openDownload, retryDownload,
                            tasks = visibleTasks,
                            onOpenSession = { vm.open(it); scope.launch { rightDrawer.close() } },
                            onStopSession = { vm.stop(it) }, onContinueSession = { vm.continueTask(it) },
                            onDelete = { vm.taskDrawerHistory.hide(listOf(it)) },
                            onClearRead = { vm.taskDrawerHistory.hide(readTaskKeys) }, canClearRead = readTaskKeys.isNotEmpty(),
                            onInspectDownload = inspectDownload)
                    }
                }
            },
        ) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen && !rightActive,
        scrimColor = c.scrim,
        drawerContent = {
            ModalDrawerSheet(Modifier.widthIn(max = 326.dp).fillMaxWidth(.91f), drawerShape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp),
                drawerContainerColor = c.sidebar, drawerTonalElevation = 0.dp, windowInsets = androidx.compose.foundation.layout.WindowInsets(0)) {
                ProjectPicker(vm) { createProject, _, projectFeedback ->
                    val local = host == null
                    SessionDrawer(
                        sessions, status, currentId,
                        onNew = { vm.newSession(null); scope.launch { drawer.close() } },
                        onOpenMain = if (local) ({ vm.openMainConversation(); scope.launch { drawer.close() } }) else null,
                        onTemporary = if (local) ({ vm.openTemporary(); scope.launch { drawer.close() } }) else null,
                        onOpen = { vm.open(it); scope.launch { drawer.close() } },
                        onSettings = { section -> scope.launch { drawer.close() }; onSettings(section) },
                        onClose = { scope.launch { drawer.close() } },
                        onRename = vm::rename, onPin = vm::pin, onMute = vm::mute, onArchive = vm::archive, onDelete = vm::delete,
                        projectIndex = projectIndex.takeIf { local },
                        projectRepository = vm.workspaceRepository.takeIf { local },
                        onNewInProject = { projectId ->
                            if (projectId != null) vm.newSessionInProject(projectId) else vm.selectProject(null)
                            scope.launch { drawer.close() }
                        },
                        onCreateProject = createProject.takeIf { local },
                        projectFeedback = { if (local) projectFeedback() },
                        workspaceId = host,
                        hosts = hosts,
                        remoteStates = remoteStates,
                        onSwitchWorkspace = { vm.setWorkspace(it) },
                        drawerOpen = drawer.isOpen,
                    )
                }
            }
        },
    ) { CompositionLocalProvider(LocalLayoutDirection provides physicalDirection) {
        val threshold = with(LocalDensity.current) { 52.dp.toPx() }
        val handleSwipe: (Float) -> Unit = { distance ->
            if (!leftActive && !rightActive && kotlin.math.abs(distance) >= threshold) {
                focusManager.clearFocus()
                keyboard?.hide()
                scope.launch { if (distance > 0) drawer.open() else rightDrawer.open() }
            }
        }
        val latestSwipe by rememberUpdatedState(handleSwipe)
        Box(Modifier.fillMaxSize().then(if (leftActive || rightActive) Modifier else Modifier.pointerInput(threshold) {
            var distance = 0f
            detectHorizontalDragGestures(
                onDragStart = { distance = 0f },
                onDragEnd = { latestSwipe(distance) },
                onHorizontalDrag = { change, amount -> change.consume(); distance += amount },
            )
        })) {
        if (temporary != null) androidx.compose.runtime.key(temporary) {
            temporary?.let { chat -> TemporaryPane(chat, { vm.sendTemporary(chat) }, onMenu = { scope.launch { drawer.open() } }) }
        } else ConversationPane(vm, leftActive || rightActive, onMenu = {
            focusManager.clearFocus()
            keyboard?.hide()
            scope.launch { drawer.open() }
        }, onSettings = onSettings, onAutomation = onAutomation, downloads = visibleDownloads.filter { it.binding.sessionId == currentId },
            locateDownload = locateDownload, displayRecords = displayRecords,
            receipt = recordReceipt, onReceipt = { if (MainConversation.isMain(vm.id) && vm.temporary.value == null) recordReceipt = it })
        }
    } }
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
private fun ConversationPane(vm: HomeViewModel, drawerOpen: Boolean,
                             onMenu: () -> Unit, onSettings: (String?) -> Unit, onAutomation: () -> Unit,
                             downloads: List<BackgroundDownload>, locateDownload: (String) -> Unit,
                             displayRecords: (ChatRecordsRequest) -> Unit, receipt: ChatRecordReceipt?,
                             onReceipt: (ChatRecordReceipt?) -> Unit) {
    val c = Dsh.colors
    val currentId by vm.currentId.collectAsStateWithLifecycle()
    val mainConversation = MainConversation.isMain(currentId)
    val recordsScope = rememberCoroutineScope()
    val recordsContext = androidx.compose.ui.platform.LocalContext.current
    val receiptSink by rememberUpdatedState(onReceipt)
    val recordsController = remember { ChatRecordsController { receiptSink(it) } }
    val live by vm.live.collectAsStateWithLifecycle()
    val projection by vm.conversationBySession.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val view by vm.view.collectAsStateWithLifecycle()
    val prefill by vm.prefill.collectAsStateWithLifecycle()
    val lineage by vm.lineage.collectAsStateWithLifecycle()
    val artifacts by vm.workspaceArtifacts.collectAsStateWithLifecycle()
    val engineState by vm.engineState.collectAsStateWithLifecycle()
    val requestedFile by vm.requestedWorkspaceFile.collectAsStateWithLifecycle()
    var diagramDispatch by remember(currentId) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val composer = rememberComposerState(live.sessionId)
    composer.resolveWorkspace = { java.io.File(vm.ensureWorkspace(composer.sessionId).rootPath) }
    val takePicture = rememberSugarPhotoCapture(draftFor(currentId), view == SessionView.Chat) {
        vm.id.takeIf { vm.view.value == SessionView.Chat && vm.temporary.value == null }
    }
    // 编辑 / 重试 / 从这里分叉 (#2): each makes a new conversation (dsh's fork), shown right away.
    val actions = remember(vm, composer, mainConversation) {
        MessageActions(
            onEdit = { u -> u.messageId?.let { composer.edit(EditTarget(it, u.attachments), u.text) } },
            onRetry = { u -> u.messageId?.let { vm.resend(it, io.github.jackwener.dsh.core.session.ForkKind.Retry, u.text, emptyList(), u.attachments) } },
            onFork = { turns, t -> vm.fork(io.github.jackwener.dsh.core.session.Forks.nextMessageId(turns, t)) },
            canReplaceSource = !mainConversation,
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
    if (view == SessionView.Details) {
        io.github.jackwener.dsh.feature.sessiondetails.SessionDetailsView(vm, vm.workspaceRepository,
            onBack = vm::closeDetails)
        return
    }
    // The projection is built asynchronously. Feeding another session's rows to a restored list
    // can clamp its saved scroll position before its own rows arrive.
    val conv = projection?.second?.takeIf { projection?.first == currentId && live.sessionId == currentId }
    val empty = conv?.isEmpty == true && !live.running
    // …and 轨迹, a view of the same session (not a page): Back returns to 对话.
    // While the run waits on the user (approval / question / permission / takeover card) nothing is
    // happening, so stop the "working" animations: the UI settles to idle, which also lets
    // accessibility services and UI automation read the card's buttons.
    val waitingOnUser = live.approval != null || live.question != null || live.permission != null || live.takeover != null
    val reducedMotion = LocalReducedMotion.current
    val composerOutsideTap = remember(composer) { ComposerOutsideTap() }
    val modelPicker = remember(currentId, composer) { ModelPickerDock() }
    val pickerAllowed = conv != null && view == SessionView.Chat && !waitingOnUser
    val pickerOpen = pickerAllowed && modelPicker.open
    val density = LocalDensity.current
    val pickerHeight = with(density) { modelPicker.heightPx.toDp() }
    val ime = WindowInsets.ime
    val imeTarget = WindowInsets.imeAnimationTarget
    val navBars = WindowInsets.navigationBars
    val closeModelPicker = {
        focusManager.clearFocus()
        keyboard?.hide()
        modelPicker.dismiss()
    }
    val returnToEditor: () -> Unit = {
        modelPicker.returnToEditor()
        composer.focusRequest++
    }
    val browserContext = androidx.compose.ui.platform.LocalContext.current
    val openBrowser = {
        closeModelPicker()
        vm.browsers.acknowledgePanel(currentId)
        browserContext.startActivity(ReplyLinkBrowserActivity.sessionIntent(browserContext, currentId))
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
    BackHandler(pickerOpen && !drawerOpen, onBack = closeModelPicker)
    LaunchedEffect(pickerAllowed) {
        if (!pickerAllowed && (modelPicker.open || modelPicker.returningToEditor)) closeModelPicker()
    }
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
    CompositionLocalProvider(
        LocalReducedMotion provides (reducedMotion || waitingOnUser),
        LocalComposerOutsideTap provides composerOutsideTap,
        LocalModelPickerDock provides modelPicker,
    ) {
    Box(Modifier.fillMaxSize().chatBackground(empty).statusBarsPadding().navigationBarsPadding()
        .onSizeChanged { modelPicker.viewportHeightPx = it.height }) {
    val bottomSpace = when {
        pickerOpen -> Modifier.padding(bottom = with(density) { modelPicker.reservedHeightPx.toDp() })
        modelPicker.returningToEditor -> Modifier.windowInsetsPadding(
            ime.union(navBars.add(WindowInsets(bottom = modelPicker.reservedHeightPx))),
        )
        else -> Modifier.imePadding()
    }
    Column(with(composerOutsideTap) { Modifier.observe() }.fillMaxSize().then(bottomSpace)) {
        val title = if (mainConversation) stringResource(R.string.main_conversation) else live.title.takeIf { live.sessionId == currentId && !empty }.orEmpty().ifBlank {
            conv?.turns?.firstOrNull()?.user?.text?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.sugar_new_conversation)
        }
        ChatTopBar(title, onMenu, { if (view == SessionView.Trajectory) vm.closeDetails() else vm.openDetails() }) {
            // Remote mode (#51): which computer this conversation runs on, and its link.
            val remote by vm.remote.collectAsStateWithLifecycle()
            remote?.let { RemoteBadge(it, onDisconnect = { vm.disconnectRemote() }, onHostSettings = { onSettings("Remote") }) }
            if (mainConversation && live.hostId == null) {
                IconBtn(R.drawable.dsw_list_pen_outline, { displayRecords(ChatRecordsRequest()) },
                    size = 48.dp, iconSize = 20.dp, tint = c.labelPrimary,
                    contentDescription = stringResource(R.string.chat_records))
            }
            if (browserAvailable) {
                IconBtn(R.drawable.dsw_globe_outline, openBrowser,
                    size = 48.dp, iconSize = 20.dp, tint = c.labelPrimary,
                    contentDescription = stringResource(R.string.browser_title))
            }
        }
        val agentDisplay by vm.agentDisplay.collectAsStateWithLifecycle()
        agentDisplay?.takeIf { conv != null && live.running }?.let { AgentPreview(vm, it) }
        // Each conversation's list position and tail-following outlive 轨迹 and switching away (#76).
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                conv == null -> Unit
                view == SessionView.Trajectory -> TrajectoryView(vm)
                empty -> EmptyHero(vm, onQuickStart = { text ->
                    composer.text = text
                    composer.focusRequest++
                })
                else -> streams.SaveableStateProvider("chat/$currentId") {
                    ChatStream(conv, live, settings.workDetails, rememberLazyListState(), onInspect = vm::inspect, onRetry = vm::retry, onContinue = { vm.continueTask() }, onOpenSettings = { onSettings(it) }, modifier = Modifier.fillMaxSize(),
                        // Message versions create another session; the fixed main history stays one conversation.
                        actions = actions.takeIf { live.hostId == null && !mainConversation },
                        lineage = if (mainConversation) io.github.jackwener.dsh.core.session.Lineage() else lineage, onOpenSession = vm::open,
                        artifacts = artifacts?.takeIf { it.sessionId == currentId && live.hostId == null },
                        onVisualizeReply = { prompt ->
                            if (vm.id == currentId && vm.live.value.sessionId == currentId &&
                                !vm.live.value.running && diagramDispatch?.isActive != true) {
                                diagramDispatch = vm.send(prompt)
                            }
                        },
                        showRunStatusInStream = false, runOutlineReducedMotion = reducedMotion)
                }
            }
        }
        if (conv != null && view == SessionView.Chat) {
            if (mainConversation && receipt != null) {
                val undo = receipt.record?.takeIf { receipt.undo }?.let { row ->
                    {
                        recordsScope.launch {
                            try {
                                val removed = ChatRecords.remove(recordsContext, MainConversation.ID, row.id, expected = row)
                                onReceipt(ChatRecordReceipt(if (removed) R.string.chat_undone else R.string.chat_invalid))
                            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                            catch (_: Exception) { onReceipt(ChatRecordReceipt(R.string.chat_invalid)) }
                        }
                        Unit
                    }
                }
                ChatReceiptView(receipt, displayRecords, undo, { onReceipt(null) })
            }
            BottomDock(vm, composer, settings, live, conv, onAutomation, empty, onSettings, takePicture,
                engineState, agentDisplay != null, downloads, locateDownload, intercept = {
                    if (!mainConversation || vm.temporary.value != null || live.hostId != null ||
                        live.sessionId != vm.id || composer.editing != null) false
                    else {
                        val original = composer.text
                        recordsController.submit(recordsContext, vm.id, composer.sessionId, original,
                            composer.images.isNotEmpty() || composer.files.isNotEmpty(), recordsScope, displayRecords) {
                            if (composer.text == original && composer.images.isEmpty() && composer.files.isEmpty()) composer.clear()
                        }
                    }
                })
        }
        else if (view == SessionView.Trajectory && live.running) {
            Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                io.github.jackwener.dsh.core.designsystem.DButton(stringResource(R.string.stop_generating), { vm.stop(live.sessionId) },
                    variant = io.github.jackwener.dsh.core.designsystem.BtnVariant.Outline, icon = R.drawable.dsw_stop_fill)
            }
        }
    }
    if (pickerOpen) {
        val current by vm.model.collectAsStateWithLifecycle()
        val nativeAvailable by vm.nativeDeepSeekAvailable.collectAsStateWithLifecycle(initialValue = false)
        val modelPending by vm.modelChangePending.collectAsStateWithLifecycle()
        ModelPickerBackdrop(composerOutsideTap, onEdit = returnToEditor, onDismiss = closeModelPicker)
        SugarModelPicker(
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
    requestedFile?.takeIf { it.sessionId == currentId && view == SessionView.Chat }?.let { file ->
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

/** 对照稿 v1 home: the mascot and greeting, the conversation to pick up again, and a few ways to start. */
@Composable
private fun EmptyHero(vm: HomeViewModel, onQuickStart: (String) -> Unit) {
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val status by vm.rowStatus.collectAsStateWithLifecycle()
    val currentId by vm.currentId.collectAsStateWithLifecycle()
    val recent = remember(sessions, currentId) {
        sessions.filter { !MainConversation.isMain(it.id) && it.id != currentId && !it.archived && it.parentId == null && it.title.isNotBlank() }
            .maxByOrNull { it.updatedAt }
    }
    var hour by remember { mutableIntStateOf(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) }
    LifecycleResumeEffect(Unit) {
        hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        onPauseOrDispose {}
    }
    val prompt = when (hour) {
        in 0..4 -> R.string.sugar_prompt_night
        in 11..12 -> R.string.sugar_prompt_noon
        else -> R.string.sugar_prompt_day
    }
    // Remote mode (#51): the new conversation runs on this computer.
    val remote by vm.remote.collectAsStateWithLifecycle()
    HomeHero(R.string.sugar_default_greeting, prompt, remote?.host?.name, recent, recent?.let { status[it.id] } ?: RowStatus.Idle,
        onOpen = vm::open, onQuickStart = onQuickStart)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeHero(
    greeting: Int, prompt: Int, remoteHost: String?,
    recent: io.github.jackwener.dsh.core.data.SessionEntity?, recentStatus: RowStatus,
    onOpen: (String) -> Unit, onQuickStart: (String) -> Unit,
) {
    val c = Dsh.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val mascotSize = minOf(200.dp, (maxHeight * .45f).coerceAtLeast(100.dp))
    Column(Modifier.fillMaxWidth().heightIn(min = maxHeight).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        HomeMascot(mascotSize)
        Spacer(Modifier.height(12.dp))
        Text(stringResource(greeting), style = DshType.l20.copy(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight(600)), color = c.labelPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(stringResource(prompt), color = c.labelSecondary, style = DshType.s14, textAlign = TextAlign.Center)
        remoteHost?.let { name ->
            Text(stringResource(R.string.remote_hero, name), Modifier.padding(top = 8.dp), style = DshType.xs13, color = c.labelTertiary)
        }
        recent?.let { s ->
            HomeSection(stringResource(R.string.sugar_home_continue))
            val row = recentStatus
            val candy = when (row) {
                RowStatus.Running -> SugarCandy.Tool
                RowStatus.Approval, RowStatus.Question -> SugarCandy.Confirm
                RowStatus.Idle -> SugarCandy.Done
            }
            val state = when (row) {
                RowStatus.Running -> stringResource(R.string.reply_process_running)
                RowStatus.Approval, RowStatus.Question -> stringResource(R.string.waiting_approval)
                RowStatus.Idle -> null
            }
            val time = remember(s.updatedAt) { Fmt.relative(context, s.updatedAt) }
            val shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(shape).background(c.floating.copy(alpha = .88f))
                .pressable({ onOpen(s.id) }, shape).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SugarCandyMark(candy, 22.dp)
                Column(Modifier.weight(1f)) {
                    Text(s.title, style = DshType.s14m.copy(fontWeight = FontWeight(600)), color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(state, time).joinToString(" · "), style = DshType.xxs12, color = c.labelTertiary, maxLines = 1)
                }
                io.github.jackwener.dsh.core.designsystem.DIcon(R.drawable.dsw_chevron_right_outline, size = 16.dp, tint = c.labelTertiary)
            }
        }
        HomeSection(stringResource(R.string.sugar_home_quick))
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                Triple(R.string.sugar_quick_files, R.string.sugar_quick_files_prompt, SugarCandy.File),
                Triple(R.string.sugar_quick_research, R.string.sugar_quick_research_prompt, SugarCandy.Search),
                Triple(R.string.sugar_quick_script, R.string.sugar_quick_script_prompt, SugarCandy.Tool),
                Triple(R.string.sugar_quick_summary, R.string.sugar_quick_summary_prompt, SugarCandy.Context),
            ).forEach { (label, prompt, candy) ->
                val text = stringResource(prompt)
                Row(Modifier.heightIn(min = 44.dp).clip(CircleShape).background(c.floating.copy(alpha = .72f))
                    .pressable({ onQuickStart(text) }, CircleShape).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SugarCandyMark(candy, 15.dp)
                    Text(stringResource(label), style = DshType.xs13, color = c.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    }
}

@Composable
private fun HomeSection(title: String) {
    Text(title, Modifier.fillMaxWidth().padding(start = 4.dp, top = 24.dp, bottom = 8.dp),
        style = DshType.xxs12.copy(fontWeight = FontWeight(600)), color = Dsh.colors.labelTertiary)
}

/** Bottom dock: [todo dock | queue dock] above the composer slot (approval ▸ permission ▸ question ▸ composer). */
@Composable
private fun BottomDock(vm: HomeViewModel, composer: ComposerState, settings: Settings, live: SessionLive, conv: Conversation,
                       onAutomation: () -> Unit, empty: Boolean, onSettings: (String?) -> Unit, onTakePicture: () -> Unit,
                       engineState: io.github.jackwener.dsh.core.engine.EngineState, agentScreenActive: Boolean,
                       downloads: List<BackgroundDownload>, locateDownload: (String) -> Unit,
                       intercept: () -> Boolean) {
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (live.running) TodoDock(conv.todos, writtenThisTurn = conv.turns.lastOrNull()?.let { it.status == io.github.jackwener.dsh.core.session.TurnStatus.Running && it.todos != null } == true)
        QueueDock(live.queue, onEdit = { q -> vm.removeQueued(q.id); composer.text = q.text }, onDelete = { vm.removeQueued(it.id) }, onSendNow = { vm.sendQueuedNow(it.id) })
        if (live.running) Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            RunningIndicator(live, conv.turns.lastOrNull(), engineState, agentScreenActive, docked = true)
        }
        DownloadChips(downloads, locateDownload)
        Box(Modifier.padding(horizontal = 12.dp)) {
            ComposerSlot(vm, composer, settings, live, conv, hero = empty, onAutomation = onAutomation,
                sugarSettings = onSettings, onTakePicture = onTakePicture, intercept = intercept)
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
                 intercept: () -> Boolean = { false }, prepare: (String) -> String = { it }) {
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
        if (intercept()) return@send
        val text = prepare(composer.outgoingText(context))
        val images = composer.images.map { it.mime to it.base64 }
        val editing = composer.editing
        composer.clear()
        // 编辑 (#2): the edited message goes to a new version of the conversation.
        if (editing != null) vm.resend(editing.messageId, io.github.jackwener.dsh.core.session.ForkKind.Edit, text, images, editing.attachments)
        else vm.send(text, images, now = settings.busySend == io.github.jackwener.dsh.core.data.BusySend.Steer)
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
    val actions = ComposerActions(
        onNewSession = if (conv.isEmpty || MainConversation.isMain(live.sessionId)) null else ({ vm.newSession() }),
        onTrajectory = if (conv.isEmpty) null else ({ vm.view.value = SessionView.Trajectory }),
        onAutomation = onAutomation,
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
            composer, live.preset, vm::setPreset, model.choice, conv.contextTokens,
            onSend = send, onStop = { vm.stop(live.sessionId) }, running = live.running,
            onPlugins = { sugarSettings("Extensions") },
            onTakePicture = onTakePicture, actions = actions,
            modelNotice = modelNotice, remoteLabel = remote?.label,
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
            remoteLabel = remote?.label,
            nativeDeepSeekAvailable = nativeDeepSeekAvailable,
            honorDraftFocusRequests = honorDraftFocusRequests,
        )
    }
}
