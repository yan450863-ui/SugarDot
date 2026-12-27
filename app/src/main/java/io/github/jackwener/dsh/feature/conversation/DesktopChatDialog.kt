package io.github.jackwener.dsh.feature.conversation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import io.github.jackwener.dsh.core.remote.DesktopModel
import io.github.jackwener.dsh.core.remote.DesktopReply
import io.github.jackwener.dsh.core.remote.RemoteState
import io.github.jackwener.dsh.core.remote.mergePage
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
            "command" -> R.string.desktop_command_error
            "model" -> R.string.desktop_model_error
            "permission" -> R.string.desktop_permission_failed
            "uncertain" -> R.string.desktop_uncertain
            else -> R.string.desktop_failed
        }), style = DshType.xs13, color = c.labelPrimary)
    }
}

@Composable
internal fun ColumnScope.DesktopConversation(chat: DesktopChat, id: String, browser: DesktopBrowse, connection: RemoteState.Connected,
                                              onPanel: () -> Unit, forget: () -> Unit, onList: () -> Unit, drawerOpen: Boolean) {
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    val speaker = rememberReadAloud(id)
    val mutex = remember { Mutex() }
    var history by remember { mutableStateOf<DesktopReply?>(null) }
    var models by remember { mutableStateOf(emptyList<DesktopModel>()) }
    var commands by remember { mutableStateOf(emptyList<String>()) }
    var busy by remember { mutableStateOf(false) }
    var sendingDraft by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf("") }
    val lifecycle = LocalLifecycleOwner.current
    val codex = id.startsWith("codex:")
    val draft = browser.drafts[id] ?: DesktopDraft()
    fun edit(value: String) {
        if (!sendingDraft && value.length <= 32_000) browser.drafts[id] = (browser.drafts[id] ?: DesktopDraft()).edit(value)
    }

    suspend fun read(older: Boolean = false) {
        val current = history
        val page = chat.request("read", id) {
            if (older) put("before", current?.messages?.firstOrNull()?.seq ?: 0L)
        }
        currentCoroutineContext().ensureActive()
        val atLatest = scroll.firstVisibleItemIndex == 0 && scroll.firstVisibleItemScrollOffset == 0
        history = current?.mergePage(page, older) ?: page
        if (!older && current != null && atLatest && current.messages.lastOrNull()?.seq != page.messages.lastOrNull()?.seq) {
            scroll.requestScrollToItem(0)
        }
        val visible = checkNotNull(history)
        browser.session = DesktopSummary(visible.selected, visible.running, visible.messages.size, visible.summary,
            visible.messages.lastOrNull { it.role == "user" || it.role == "assistant" }?.stats, visible.messages, visible.more,
            visible.permissions, visible.preview, visible.folder)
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
        val index = latest.messages.indexOfFirst { it.seq == target }
        if (index >= 0) scroll.requestScrollToItem(latest.messages.lastIndex - index + if (latest.running) 1 else 0)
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
                                status.filesAllowed != null && previous.preview in listOf("available", "grant") &&
                                    status.filesAllowed != (previous.preview == "available") ||
                                status.controlsAllowed == false && previous.permissions?.writable == true) read()
                            if (error == "offline" || error == "unavailable") error = null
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
    val page = history
    val route = page?.selected?.let { selected ->
        models.firstOrNull { it.model == selected.model && it.provider == selected.provider }?.copy(effort = selected.effort) ?: selected
    }
    LaunchedEffect(route, browser.session?.selected) {
        if (route != null && browser.verifiedGeneration == connection.generation && browser.id == id && browser.session?.selected != route)
            browser.session = browser.session?.copy(selected = route)
    }
    val enabled = page != null && !page.running && !busy && error != "uncertain"
    val permissions = page?.permissions
    DisposableEffect(browser, id, connection.generation, enabled, permissions) {
        val setter: ((PermissionPreset) -> Unit)? =
            if (enabled && permissions?.writable == true) ({ preset ->
                if (!busy && browser.id == id && browser.verifiedGeneration == connection.generation &&
                    permissions == history?.permissions && preset.id in permissions.options && preset.id != permissions.current) {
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
        if (!enabled || latestDrawer) return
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
    if (page == null || error != null) DesktopStrip(browser.row?.project?.takeIf { page != null && it.isNotBlank() } ?: connection.cwd,
        busy || page == null && error == null, page?.running == true, codex, onPanel, {
            error = null
            browser.refresh++
        }, shared = page != null)
    else if (busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
    error?.let { DesktopWarning(it) }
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
        CompositionLocalProvider(LocalComposerOutsideTap provides outside, LocalModelPickerDock provides dock) {
            Column(with(outside) { Modifier.observe() }.fillMaxSize().then(bottomSpace)) {
                if (page.messages.isEmpty() && !page.running) {
                    DesktopEmpty(stringResource(if (codex) R.string.desktop_codex_scope else R.string.desktop_approval), Modifier.weight(1f))
                } else DesktopMessages(page, scroll, speaker, busy, Modifier.weight(1f)) { action { read(true) } }
                DesktopComposer(draft.text, ::edit, route, enabled, sendingDraft, codex, { choose("models") }, { choose("commands") },
                    commands.takeIf { menu == "commands" }.orEmpty(), { menu = "" }, focusRequest, { focusRequest++ }) {
                    val sending = draft.submitting()
                    val text = sending.text.trim()
                    if (!enabled || text.isEmpty() || busy) return@DesktopComposer
                    browser.drafts[id] = sending
                    action(write = true, sending = true) {
                        val result = chat.request(if (text.startsWith('/')) "execute" else "send", id) {
                            put("text", text)
                            put("requestId", checkNotNull(sending.requestId))
                        }
                        check(result.accepted)
                        browser.drafts.remove(id)
                        read()
                        scroll.scrollToItem(0)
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

/** Short threads start under the header. Long threads open at their newest message. */
@Composable
internal fun DesktopMessages(page: DesktopReply, scroll: LazyListState, speaker: ReadAloud,
                             busy: Boolean, modifier: Modifier, older: () -> Unit) {
    val scope = rememberCoroutineScope()
    val picker = remember(scroll) { TurnPickerState() }
    // The wheel numbers turns in chronological order. The list keeps its newest item at index zero.
    val newest = page.messages.lastIndex + if (page.running) 1 else 0
    val starts = remember(page.messages, page.more) { lazy {
        if (page.more) emptyList() else page.messages.indices.filter { page.messages[it].role == "user" }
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
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
            if (page.running) item { Text(stringResource(R.string.desktop_running), Modifier.padding(vertical = 10.dp),
                style = DshType.xs13, color = ChatPalette.mutedInk) }
            items(page.messages.asReversed(), key = { it.seq }) { DesktopBubble(it, speaker) }
            if (page.more) item {
                DButton(stringResource(R.string.desktop_older), older, Modifier.fillMaxWidth(), BtnVariant.Ghost, enabled = !busy)
            }
        }
        TurnPicker(picker, scroll, starts, Modifier.align(Alignment.CenterEnd).offset(y = (-28).dp),
            chronologicalIndex = { newest - it }) { target ->
            scope.launch { scroll.scrollToItem((newest - target).coerceAtLeast(0)) }
        }
    }
}
