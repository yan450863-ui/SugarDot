package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontFamily
import io.github.jackwener.dsh.core.remote.uploadIssue
import io.github.jackwener.dsh.core.remote.DesktopApproval
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.remote.DesktopChat
import io.github.jackwener.dsh.core.remote.DesktopDraft
import io.github.jackwener.dsh.core.remote.DesktopFailure
import io.github.jackwener.dsh.core.remote.DesktopMetrics
import io.github.jackwener.dsh.core.remote.DesktopModel
import io.github.jackwener.dsh.core.remote.DesktopReply
import io.github.jackwener.dsh.core.remote.RemoteState
import io.github.jackwener.dsh.core.remote.mergePage
import io.github.jackwener.dsh.core.remote.withLive
import io.github.jackwener.dsh.core.remote.DesktopLive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.put

internal suspend fun desktopError(error: Exception, writing: Boolean = false): String {
    currentCoroutineContext().ensureActive()
    return (error as? DesktopFailure)?.reason ?: if (writing) "uncertain" else "unavailable"
}

@Composable
internal fun DesktopWarning(reason: String) {
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
        .background(c.selectedFill.copy(alpha = .55f), Radius.lg).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        StateDot(DotKind.Warn)
        Text(stringResource(when (reason) {
            "locked" -> R.string.desktop_locked
            "unsupported" -> R.string.desktop_upgrade
            "hidden" -> R.string.desktop_hidden
            "busy" -> R.string.desktop_busy
            "writer" -> R.string.desktop_writer
            "inbox_denied" -> R.string.desktop_inbox_denied
            "files-locked", "outside" -> R.string.desktop_upload_outside
            "upload_unsupported" -> R.string.desktop_upload_unsupported
            "pick_failed" -> R.string.desktop_pick_failed
            "upload_failed" -> R.string.desktop_upload_failed
            "upload_size" -> R.string.desktop_upload_size
            "turn_failed" -> R.string.desktop_turn_failed
            "command" -> R.string.desktop_command_error
            "model" -> R.string.desktop_model_error
            "permission" -> R.string.desktop_permission_failed
            "expired" -> R.string.desktop_request_expired
            "uncertain" -> R.string.desktop_uncertain
            "refresh_failed" -> R.string.sd_rule_failed
            else -> R.string.desktop_failed
        }), style = DshType.xs13, color = c.labelPrimary)
    }
}

private val attachmentErrors = setOf("pick_failed", "upload_failed", "upload_size", "inbox_denied",
    "outside", "files-locked", "upload_unsupported")

// Only the list sees this preview. Acknowledged sends use the normal bubble until history catches up.
internal data class DesktopOutgoing(val prompt: DesktopPrompt, val after: Long?, val accepted: Boolean = false)

@Composable
internal fun ColumnScope.DesktopConversation(chat: DesktopChat, id: String, browser: DesktopBrowse, connection: RemoteState.Connected,
                                              onPanel: () -> Unit, forget: () -> Unit, onList: () -> Unit, drawerOpen: Boolean, cleartext: Boolean = false) {
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    val speaker = rememberReadAloud(id)
    val mutex = remember { Mutex() }
    var history by remember { mutableStateOf<DesktopReply?>(null) }
    var models by remember { mutableStateOf(emptyList<DesktopModel>()) }
    var commands by remember { mutableStateOf(emptyList<String>()) }
    var busy by remember { mutableStateOf(false) }
    var sendingDraft by remember { mutableStateOf(false) }
    var outgoing by remember(id, connection.generation) { mutableStateOf<DesktopOutgoing?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf("") }
    val lifecycle = LocalLifecycleOwner.current
    val codex = !connection.web && id.startsWith("codex:")
    val expanded = remember(id) { androidx.compose.runtime.mutableStateMapOf<Long, Boolean>() }
    var live by remember(id, chat) { mutableStateOf<DesktopLive?>(null) }
    LaunchedEffect(id, chat, lifecycle) {
        if (codex) lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            chat.listen(id) { live = it }
        }
    }
    val draft = browser.drafts[id] ?: DesktopDraft()
    val feedback = rememberFeedback()
    val resolverContext = androidx.compose.ui.platform.LocalContext.current
    val resolver = resolverContext.contentResolver
    var transferred by remember(id) { mutableStateOf<Long?>(null) }
    // A local selection belongs only to the conversation that launched the picker.
    var picking by remember(id, connection.generation) { mutableStateOf(false) }
    var selecting by remember(id, connection.generation) { mutableStateOf(false) }
    fun updateDraft(value: DesktopDraft) {
        if (outgoing?.accepted == false) outgoing = null
        browser.drafts[id] = value
    }
    fun acceptSelection(uri: android.net.Uri?, photo: Boolean) {
        if (!picking) return
        picking = false
        if (uri == null || sendingDraft || browser.id != id || browser.verifiedGeneration != connection.generation) return
        selecting = true
        scope.launch {
            try {
                val file = selectedUpload(resolver, uri, photo)
                if (browser.id == id && !sendingDraft && browser.verifiedGeneration == connection.generation) {
                    updateDraft((browser.drafts[id] ?: DesktopDraft()).attach(file))
                    if (error in attachmentErrors) error = null
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (browser.id == id && browser.verifiedGeneration == connection.generation)
                    error = (e as? DesktopFailure)?.reason ?: "pick_failed"
            } finally { selecting = false }
        }
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) {
        acceptSelection(it, photo = true)
    }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        acceptSelection(it, photo = false)
    }
    fun pickOnPhone(photo: Boolean) {
        if (picking || selecting || sendingDraft || browser.id != id) return
        picking = true
        try {
            if (photo) photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            else documents.launch(arrayOf("*/*"))
        } catch (_: android.content.ActivityNotFoundException) {
            picking = false
            error = "pick_failed"
        }
    }
    fun edit(value: String) {
        if (!sendingDraft && value.length <= 32_000) updateDraft((browser.drafts[id] ?: DesktopDraft()).edit(value))
    }

    suspend fun read(older: Boolean = false) {
        val current = history
        val page = chat.request("read", id) {
            if (codex && !older) { put("stream", 1); put("syncPolicy", 1) }
            if (older) put("before", current?.webBefore ?: current?.messages?.firstOrNull()?.seq ?: 0L)
        }
        currentCoroutineContext().ensureActive()
        val atLatest = scroll.firstVisibleItemIndex == 0 && scroll.firstVisibleItemScrollOffset == 0
        history = current?.mergePage(page, older) ?: page
        if (!older && current != null && atLatest && current.messages.lastOrNull()?.seq != page.messages.lastOrNull()?.seq) {
            scroll.requestScrollToItem(0)
        }
        val visible = checkNotNull(history)
        val sent = outgoing
        if (!older && sent?.accepted == true) {
            if (visible.messages.any { it.role == "user" && (sent.after == null || it.seq > sent.after) }) outgoing = null
            if (error == "refresh_failed") error = null
        }
        val metrics = if (!visible.running && visible.failure == "turn_failed")
            (visible.summary ?: DesktopMetrics()).copy(result = "failed") else visible.summary
        browser.session = DesktopSummary(visible.selected, visible.running, visible.messages.size, metrics,
            visible.messages.lastOrNull { it.role == "user" || it.role == "assistant" }?.stats, visible.messages, visible.more,
            visible.permissions, visible.preview, visible.folder, visible.downloads, browser.session?.progress.takeIf { visible.running })
        browser.verifiedGeneration = connection.generation
    }
    suspend fun fail(e: Exception, write: Boolean) {
        error = desktopError(e, write)
        if (error == "hidden" || error == "locked") {
            history = null
            browser.verifiedGeneration = null
            browser.row = null
            browser.session = null
            browser.jumpTo = null
            browser.olderRequested = false
            browser.drafts.remove(id)
            outgoing = null
            menu = ""
            speaker.close()
            forget()
        }
    }
    fun action(write: Boolean = false, sending: Boolean = false, operation: suspend () -> Unit) {
        if (busy) return
        menu = ""
        busy = true
        sendingDraft = sending
        error = null
        scope.launch {
            try { mutex.withLock { operation() } }
            catch (failure: Exception) { fail(failure, write) }
            finally { busy = false; sendingDraft = false }
        }
    }

    DisposableEffect(browser, id, connection.generation) {
        onDispose {
            if (browser.id == id && browser.verifiedGeneration == connection.generation) {
                browser.session = null
                browser.jumpTo = null
                browser.olderRequested = false
            }
        }
    }
    LaunchedEffect(browser.olderRequested, busy) {
        if (browser.olderRequested && !busy) {
            try { mutex.withLock { if (history?.more == true) read(true) } }
            catch (failure: Exception) { fail(failure, false) }
            finally { browser.olderRequested = false }
        }
    }
    LaunchedEffect(drawerOpen, browser.jumpTo) {
        if (drawerOpen) return@LaunchedEffect
        val target = browser.jumpTo ?: return@LaunchedEffect
        browser.jumpTo = null
        val latest = history ?: return@LaunchedEffect
        val rows = desktopReplyRows(latest.messages, codex)
        val index = rows.indexOfFirst { it.contains(target) }
        if (index >= 0) {
            if (rows[index].process.any { it.seq == target }) expanded[rows[index].key] = true
            val extra = (if (latest.needsToolRow()) 1 else 0) + (if (outgoing != null) 1 else 0)
            scroll.requestScrollToItem(rows.lastIndex - index + extra)
        }
    }
    // New transports have no trusted history. Never queue a write in the resume path.
    LaunchedEffect(chat, browser.refresh, lifecycle) {
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                // Codex and older bridges require a fresh list on a replacement channel before reading by ID.
                val needsList = (codex || !chat.assistants) && (browser.row == null ||
                    browser.verifiedGeneration != null && browser.verifiedGeneration != connection.generation)
                if (needsList) {
                    val match = browser.rows(chat, find = id).firstOrNull() ?: throw DesktopFailure("hidden")
                    currentCoroutineContext().ensureActive()
                    browser.row = match
                }
                mutex.withLock {
                    read()
                    if (error == "unavailable" || error == "offline" || error == "busy") error = null
                }
                if (browser.row == null) {
                    // Resolve the display label independently. Older conversations need not be on page one.
                    try {
                        val match = browser.rows(chat, find = id).firstOrNull()
                        currentCoroutineContext().ensureActive()
                        if (match != null && browser.id == id) browser.row = match
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        if (e is DesktopFailure && (e.reason == "locked" || e.reason == "hidden")) throw e
                    }
                }
                while (true) {
                    delay(if (history?.running == true) 1200L else 3500L)
                    if (busy) continue
                    try {
                        mutex.withLock {
                            val status = chat.request("status", id)
                            val previous = history
                            if (status.filesAllowed == false && previous?.preview == "available") {
                                browser.session = browser.session?.copy(preview = "grant")
                            }
                            if (previous == null || status.running != previous.running || status.cursor != null && status.cursor != previous.cursor ||
                                status.uploadAllowed != null && status.uploadAllowed != previous.uploadAllowed ||
                                status.filesAllowed != null && previous.preview in listOf("available", "grant") &&
                                    status.filesAllowed != (previous.preview == "available") ||
                                status.controlsAllowed == false && previous.permissions?.writable == true ||
                                codex && status.fullAllowed != null && status.fullAllowed !=
                                    (previous.permissions?.options?.contains(PermissionPreset.Full.id) == true) ||
                                codex && status.controlsAllowed == true && previous.permissions?.writable != true) read()
                            if (error == "offline" || error == "unavailable") error = null
                            if (error == "inbox_denied" && status.uploadAllowed == true) error = null
                        }
                    } catch (e: Exception) {
                        val reason = desktopError(e)
                        if (reason != "offline" && reason != "unavailable" && reason != "busy") throw e
                        if (error == null && reason != "busy") error = reason
                    }
                }
            } catch (failure: Exception) { fail(failure, false) }
        }
    }
    val page = history?.withLive(live)
    val phase = page?.routePhase()
    val routeClock = remember(id) { DesktopRouteClock() }
    LaunchedEffect(id, phase) {
        val progress = routeClock.observe(phase, System.currentTimeMillis())
        if (browser.id == id) browser.session = browser.session?.copy(progress = progress)
    }
    var decisionReceipt by remember(id, page?.liveTurn) { mutableStateOf<Int?>(null) }
    val route = page?.selected?.let { selected ->
        models.firstOrNull { it.model == selected.model && it.provider == selected.provider }?.copy(effort = selected.effort) ?: selected
    }
    LaunchedEffect(route, browser.session?.selected) {
        if (route != null && browser.verifiedGeneration == connection.generation && browser.id == id && browser.session?.selected != route)
            browser.session = browser.session?.copy(selected = route)
    }
    val enabled = page != null && !page.running && !busy && !selecting && error != "uncertain"
    val permissions = page?.permissions
    DisposableEffect(browser, id, connection.generation, enabled, permissions) {
        val setter: ((PermissionPreset) -> Unit)? =
            if (enabled && permissions != null && (permissions.writable || permissions.requestAccess)) ({ preset ->
                if (!busy && browser.id == id && browser.verifiedGeneration == connection.generation &&
                    permissions == history?.permissions && preset.id != permissions.current) {
                    if (preset.id !in permissions.options && permissions.requestAccess) action {
                        check(chat.request("requestAccess", id) { put("preset", preset.id) }.accepted)
                        feedback.show(resolverContext.getString(R.string.desktop_check_pc), error = true)
                    } else
                    action(write = true) {
                        chat.request("permission", id) {
                            put("preset", preset.id)
                            put("expected", permissions.current)
                            if (preset == PermissionPreset.Full) put("confirmFull", true)
                        }
                        read()
                        if (history?.permissions?.current != preset.id) throw DesktopFailure("permission")
                    }
                }
            }) else null
        browser.onPermission = setter
        onDispose { if (browser.onPermission === setter) browser.onPermission = null }
    }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val nav = WindowInsets.navigationBars
    var focusRequest by remember { mutableIntStateOf(0) }
    val dock = remember { ModelPickerDock() }
    var loadingModels by remember { mutableStateOf(false) }
    var modelReload by remember { mutableIntStateOf(0) }
    var modelReadAt by remember { mutableStateOf<Long?>(null) }
    val latestDrawer by rememberUpdatedState(drawerOpen)
    fun dismissPicker() { menu = ""; dock.dismiss() }
    fun returnToEditor() {
        menu = ""
        dock.returnToEditor()
        focusRequest++
    }
    fun choose(kind: String) {
        if (connection.web || !enabled || latestDrawer) return
        if (kind == "models") {
            // Reserve the IME immediately, before the catalog round-trip. Dismissing cancels the read.
            dock.show((ime.getBottom(density) - nav.getBottom(density)).coerceAtLeast(0),
                with(density) { 320.dp.roundToPx() })
            focus.clearFocus()
            keyboard?.hide()
            if (modelReadAt?.let { android.os.SystemClock.elapsedRealtime() - it >= 30_000 } == true) models = emptyList()
            loadingModels = models.isEmpty()
            menu = kind
        } else action {
            commands = chat.request("commands", id).commands
            if (commands.isEmpty()) throw DesktopFailure("command")
            if (!latestDrawer) menu = kind
        }
    }
    LaunchedEffect(menu, modelReload, browser.refresh) {
        if (menu != "models") return@LaunchedEffect
        val last = modelReadAt
        if (last != null && android.os.SystemClock.elapsedRealtime() - last < 30_000 && models.isNotEmpty()) return@LaunchedEffect
        loadingModels = true
        try {
            val entries = chat.request("models", id).models.filterNot { it.stale }
            currentCoroutineContext().ensureActive()
            models = entries
            modelReadAt = android.os.SystemClock.elapsedRealtime()
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            models = emptyList()
            if (failure is DesktopFailure && failure.reason in listOf("locked", "hidden")) fail(failure, false)
        } finally {
            loadingModels = false
        }
    }
    BackHandler(menu == "models" && !drawerOpen, onBack = ::dismissPicker)
    LaunchedEffect(drawerOpen, browser.panelRequest, page?.running) {
        if (drawerOpen || page?.running == true) {
            dismissPicker()
            if (page?.running == true) browser.panelRequest = null
        } else browser.panelRequest?.let { request ->
            browser.panelRequest = null
            if (enabled) choose(request)
        }
    }
    if (page == null || (error != null && error != "writer")) DesktopStrip(browser.row?.project?.takeIf { page != null && it.isNotBlank() } ?: connection.cwd,
        busy || page == null && error == null, page?.running == true, codex, onPanel, {
            error = null
            browser.refresh++
        }, shared = page != null, web = connection.web)
    else if (busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
    (error ?: page?.failure)?.let { DesktopWarning(it) }
    if (page == null) {
        DesktopEmpty(stringResource(if (error == null) R.string.loading else R.string.desktop_chats), Modifier.weight(1f)) {
            if (error != null) DButton(stringResource(R.string.back), onList, variant = BtnVariant.Outline)
        }
        return
    }
    val outside = remember { ComposerOutsideTap() }
    val pickerOpen = menu == "models" && dock.open && !drawerOpen
    val bottomSpace = composerBottomSpace(dock, pickerOpen, drawerOpen)
    Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { dock.viewportHeightPx = it.height }) {
        val openFile = rememberDesktopFileOpener(chat, id, page.preview, page.downloads)
        CompositionLocalProvider(LocalComposerOutsideTap provides outside, LocalModelPickerDock provides dock,
            LocalReplyFileOpener provides openFile) {
            Column(with(outside) { Modifier.observe() }.fillMaxSize().then(bottomSpace)) {
                if (outgoing == null && page.messages.isEmpty() && !page.running && !page.more) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        HomeBackdrop(welcome = true)
                        HomeStarlight(null, io.github.jackwener.dsh.core.session.RowStatus.Idle, onOpen = {},
                            onQuickStart = { edit(if (draft.text.isBlank()) it else draft.text + "\n" + it) },
                            animateHome = !drawerOpen && !pickerOpen)
                    }
                } else DesktopMessages(chat, id, page, scroll, speaker, codex, expanded, busy, Modifier.weight(1f),
                    outgoing, sendingDraft) { action { read(true) } }
                if (connection.web && page.running) {
                    DButton(stringResource(R.string.remote_web_stop), {
                        if (!busy && browser.id == id && history?.running == true) action(write = true) {
                            chat.request("interrupt", id)
                            read()
                        }
                    }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !busy)
                }
                if (codex && !pickerOpen && (permissions != null || page.interruptible)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (page.interruptible && page.liveTurn != null) {
                            val turn = page.liveTurn
                            DButton(stringResource(R.string.desktop_stop_own), {
                                if (history?.liveTurn == turn) action { chat.request("interrupt", id) { put("turn", turn) }; read() }
                            }, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !busy)
                        }
                        if (permissions != null) {
                            var open by remember(permissions, page.running) { mutableStateOf(false) }
                            var menuPage by remember(open) { mutableStateOf(HeaderPage.Permission) }
                            val current = PermissionPreset.of(permissions.current)
                            Box {
                                DButton(stringResource(if (permissions.codex) R.string.desktop_phone_access_label else R.string.desktop_access_label,
                                    stringResource(if (current == PermissionPreset.Ask) R.string.desktop_project_write else sugarPermissionLabel(current))),
                                    { open = true }, variant = BtnVariant.Ghost, size = BtnSize.Sm)
                                DMenu(open, { open = false }, Modifier.width(296.dp)) {
                                    val choices = permissions.presets()
                                    SessionControlCard(menuPage, current, { if (enabled) browser.onPermission?.invoke(it) },
                                        false, null, ContextMeter(0, 0), "", { menuPage = it }, { open = false },
                                        choices = choices, writable = enabled && (permissions.writable || permissions.requestAccess), desktop = true, codex = true, directPolicy = permissions.persistent, requestAccess = permissions.requestAccess)
                                    if (menuPage == HeaderPage.Permission) DesktopPolicyNote(permissions)
                                }
                            }
                        }
                    }
                }
                if (codex && page.approval == null) decisionReceipt?.let { PromptReceipt(stringResource(it)) }
                if (codex && page.approval != null && page.running) {
                    val request = page.approval
                    key(request.key) {
                        val applied = PermissionPreset.entries.firstOrNull { it.id == permissions?.applied }
                        ApprovalCard(request, applied, !busy && error == null) { decision ->
                            if (history?.approval?.key == request.key && browser.id == id && !busy) action {
                                try {
                                    val acknowledged = chat.request("approve", id) {
                                        put("key", request.key)
                                        put("decision", decision)
                                    }.accepted
                                    if (acknowledged) {
                                        decisionReceipt = when (decision) {
                                            "accept" -> R.string.card_allowed_once
                                            "acceptForSession" -> R.string.approval_allow_session
                                            else -> R.string.tool_rejected
                                        }
                                        history = history?.copy(approval = null)
                                    }
                                } finally { read() }
                            }
                        }
                    }
                } else {
                if (page.running) Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    val tool = page.activeTools.lastOrNull()
                    val status = if (tool != null) tool.title.ifBlank { stringResource(R.string.desktop_tool_running) }
                        .let { if (tool.detail.isBlank() || it == tool.detail) it else stringResource(R.string.run_tool, it, tool.detail) }
                        .lineSequence().first()
                    else stringResource(phase?.label ?: R.string.run_waiting_model)
                    DockedRunStatus(status, true)
                }
                val sendingMessage = sendingDraft && outgoing?.accepted == false
                DesktopComposer(if (sendingMessage) "" else draft.text, ::edit, route, enabled,
                    sendingDraft || selecting, codex, { choose("models") }, { choose("commands") },
                    commands.takeIf { menu == "commands" }.orEmpty(), { menu = "" }, focusRequest, { focusRequest++ },
                    web = connection.web, cleartext = cleartext,
                    pickPhoto = { pickOnPhone(true) }, pickFile = { pickOnPhone(false) },
                    fileName = draft.file?.name, attachment = {
                        if (draft.file != null) DesktopUploadChip(draft.file, transferred, busy || selecting) {
                            updateDraft(draft.attach(null))
                            if (error in attachmentErrors) error = null
                        }
                    }) {
                    val sending = draft.submitting()
                    val text = sending.text.trim()
                    if (!enabled || text.isEmpty() && sending.file == null || busy || browser.id != id ||
                        browser.verifiedGeneration != connection.generation) return@DesktopComposer
                    val command = !connection.web && text.startsWith('/')
                    updateDraft(sending)
                    if (!command) {
                        outgoing = DesktopOutgoing(DesktopPrompt(listOfNotNull(sending.file?.name), text), page.messages.lastOrNull()?.seq)
                        scroll.requestScrollToItem(0)
                    }
                    action(write = true, sending = true) {
                        var file = sending.file
                        // Recheck a stale denial only on explicit send. Picking never contacts the desktop.
                        if (file != null) {
                            if (history?.uploadIssue() != null) {
                                try { read() } catch (e: Exception) {
                                    currentCoroutineContext().ensureActive()
                                    fail(e, write = false)
                                    return@action
                                }
                            }
                            if (browser.id != id || browser.verifiedGeneration != connection.generation) return@action
                            val target = history ?: return@action
                            target.uploadIssue()?.let { error = it; return@action }
                            if (target.running) { error = "busy"; return@action }
                        }
                        if (file != null && file.receipt == null) {
                            transferred = 0L
                            try {
                                file = chat.transferFile(id, resolver, file) { transferred = it }
                                browser.drafts[id] = sending.copy(file = file)
                            } catch (e: Exception) {
                                currentCoroutineContext().ensureActive()
                                throw (e as? DesktopFailure ?: DesktopFailure("upload_failed"))
                            } finally { transferred = null }
                        }
                        if (browser.id != id || browser.verifiedGeneration != connection.generation) return@action
                        val result = chat.request(if (command) "execute" else "send", id) {
                            file?.let { put("uploadId", checkNotNull(it.receipt)) }
                            put("text", text)
                            put("requestId", checkNotNull(sending.requestId))
                            if (codex && permissions?.persistent == true) put("expectedPolicy", permissions.current)
                            if (codex && permissions?.current == PermissionPreset.Full.id) put("confirmFull", true)
                        }
                        check(result.accepted)
                        browser.drafts.remove(id)
                        if (browser.id != id || browser.verifiedGeneration != connection.generation) return@action
                        if (!command) outgoing = outgoing?.copy(accepted = true)
                        try { read() } catch (e: Exception) {
                            fail(e, write = false)
                            if (!command && history != null) error = "refresh_failed"
                            return@action
                        }
                        if (command) scroll.scrollToItem(0)
                    }
                }
                }
            }
        }
        if (pickerOpen) {
            ModelPickerBackdrop(outside, ::returnToEditor, ::dismissPicker)
            val pickerHeight = with(density) { dock.heightPx.toDp() }
            if (models.isEmpty()) {
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(pickerHeight)
                    .background(ChatPalette.composer, Radius.lg).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    IconBtn(R.drawable.dsw_close_outline, ::dismissPicker, Modifier.align(Alignment.End),
                        contentDescription = stringResource(R.string.close))
                    Spacer(Modifier.weight(1f))
                    if (loadingModels) Spinner(22.dp, Dsh.colors.info) else {
                        Text(stringResource(R.string.desktop_model_error), style = DshType.s14, color = workMuted)
                        DButton(stringResource(R.string.desktop_refresh), { modelReload++ }, variant = BtnVariant.Outline)
                    }
                    Spacer(Modifier.weight(1f))
                }
            } else RemoteModelPicker(current = route, models = models, height = pickerHeight,
                modifier = Modifier.align(Alignment.BottomCenter), onDismiss = ::dismissPicker,
                onConfirm = { model ->
                    if (dock.reservedHeightPx > 0) returnToEditor() else dismissPicker()
                    if (!enabled || loadingModels || route?.provider == model.provider && route.model == model.model && route.effort == model.effort)
                        return@RemoteModelPicker
                    action(true) {
                        val actual = chat.request("select", id) {
                            put("provider", model.provider)
                            put("model", model.model)
                            put("effort", model.effort)
                        }.selected
                        read()
                        if (actual?.provider != model.provider || actual.model != model.model ||
                            (model.effort.isNotEmpty() && actual.effort != model.effort)) throw DesktopFailure("model")
                    }
                })
        }
    }
}

@Composable
private fun ApprovalCard(request: DesktopApproval, applied: PermissionPreset?, enabled: Boolean, decide: (String) -> Unit) {
    val colors = Dsh.colors
    val title = if (request.kind == "file") R.string.desktop_review_file else R.string.desktop_review_command
    Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).padding(horizontal = 12.dp, vertical = 6.dp)
        .background(colors.inputMajor, Radius.lg).border(1.dp, colors.borderL2, Radius.lg).verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val policy = when (applied) {
            null -> "Codex"
            PermissionPreset.Ask -> stringResource(R.string.desktop_project_write)
            else -> stringResource(sugarPermissionLabel(applied))
        }
        PromptHeader(stringResource(title), policy) {
            PromptButton(stringResource(R.string.desktop_review_deny), enabled) { decide("decline") }
            PromptButton(stringResource(R.string.desktop_review_once), enabled, primary = true) { decide("accept") }
        }
        Text(request.cwd, color = colors.labelSecondary, style = DshType.xxs12m)
        if (request.reason.isNotBlank()) Text(request.reason, color = colors.labelPrimary, style = DshType.xs13)
        Text(request.detail, fontFamily = FontFamily.Monospace, color = colors.labelPrimary, style = DshType.xs13)
        if (request.network.isNotBlank()) Text(request.network, color = colors.labelPrimary, style = DshType.xs13)
        if (request.grantRoot.isNotBlank()) Text(stringResource(R.string.desktop_review_root, request.grantRoot),
            color = colors.labelPrimary, style = DshType.xs13)
        Text(stringResource(R.string.desktop_review_warning), color = colors.labelSecondary, style = DshType.xs13)
        if (request.session) DButton(stringResource(R.string.desktop_review_session), { decide("acceptForSession") },
            Modifier.fillMaxWidth(), variant = BtnVariant.Outline, enabled = enabled)
    }
}

@Composable
internal fun DesktopMessages(chat: DesktopChat, id: String, page: DesktopReply, scroll: LazyListState, speaker: ReadAloud,
                             codex: Boolean, expanded: MutableMap<Long, Boolean>,
                             busy: Boolean, modifier: Modifier, outgoing: DesktopOutgoing?, sending: Boolean, older: () -> Unit) {
    val scope = rememberCoroutineScope()
    val picker = remember(scroll) { TurnPickerState() }
    // The wheel numbers turns in chronological order. The list keeps its newest item at index zero.
    val rows = remember(page.messages, codex) { desktopReplyRows(page.messages, codex) }
    val separateTool = page.needsToolRow()
    val newest = rows.lastIndex + (if (separateTool) 1 else 0) + (if (outgoing != null) 1 else 0)
    val starts = remember(rows, page.more) { lazy {
        if (page.more) emptyList() else rows.indices.filter { rows[it].message.role == "user" }
    } }
    val track = remember(scroll, starts, newest) { object : NestedScrollConnection {
        private var before = 0
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            before = newest - scroll.firstVisibleItemIndex
            return Offset.Zero
        }
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (consumed.y != 0f && !picker.visible) picker.onMove(before, newest - scroll.firstVisibleItemIndex,
                source == NestedScrollSource.UserInput, starts)
            return Offset.Zero
        }
    } }
    Box(modifier.fillMaxWidth()) {
        LazyColumn(Modifier.fillMaxSize().nestedScroll(track), state = scroll, reverseLayout = true, verticalArrangement = Arrangement.Top,
            contentPadding = PaddingValues(horizontal = LocalSkin.current.margin.dp, vertical = 8.dp)) {
            if (outgoing != null) item(key = "outgoing") {
                DesktopUserBubble(outgoing.prompt, failed = if (outgoing.accepted) null else !sending)
            }
            if (separateTool) item(key = "active-tool") {
                val pending = io.github.jackwener.dsh.core.remote.DesktopMessage(Long.MIN_VALUE, "assistant", "", phase = "commentary")
                val open = expanded[pending.seq] ?: true
                DesktopProcessSummary(DesktopReplyRow(pending), page.activeTools, true, open) { expanded[pending.seq] = !open }
            }
            items(rows.asReversed(), key = { it.key }) { row ->
                val current = page.running && row === rows.lastOrNull() && row.message.role != "user" && row.message.role != "command"
                val open = expanded[row.key] ?: (current && !row.hasBody)
                DesktopBubble(row, speaker, current, open, if (current) page.activeTools else emptyList()) {
                    expanded[row.key] = !open
                }
                if (page.preview == "available") {
                    val attachments = (row.process + row.message).flatMap { it.attachments }.distinctBy { it.path }
                    for (file in attachments) key(file.path) { DesktopAttachmentCard(chat, id, file, page.downloads) }
                }
            }
            if (page.more) item {
                DButton(stringResource(R.string.desktop_older), older, Modifier.fillMaxWidth(), BtnVariant.Ghost, enabled = !busy)
            }
        }
        TurnPicker(picker, scroll, starts, Modifier.align(Alignment.CenterEnd).offset(y = (-60).dp),
            chronologicalIndex = { newest - it }) { target ->
            scope.launch { scroll.scrollToItem((newest - target).coerceAtLeast(0)) }
        }
    }
}
