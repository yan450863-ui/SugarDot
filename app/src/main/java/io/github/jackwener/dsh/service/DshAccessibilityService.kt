package io.github.jackwener.dsh.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.annotation.RequiresApi
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.core.capability.AgentScreen
import io.github.jackwener.dsh.core.capability.BackgroundIme
import io.github.jackwener.dsh.core.capability.canWriteText
import io.github.jackwener.dsh.core.capability.CapabilityHub
import io.github.jackwener.dsh.core.capability.Frame
import io.github.jackwener.dsh.core.capability.UiElement
import io.github.jackwener.dsh.core.capability.WheelItem
import io.github.jackwener.dsh.core.capability.WheelPlan
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.trigger.TriggerEvents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import kotlin.coroutines.resume
import javax.inject.Inject

/**
 * Screen reading and input. Also reports foreground-app changes for "app opened" automations
 * and for the quick panel's "current page" context.
 */
@AndroidEntryPoint
class DshAccessibilityService : AccessibilityService() {
    internal val diveSignals = io.github.jackwener.dsh.core.capability.DiveSignals()
    @Inject lateinit var controlStore: SessionStore
    @Inject lateinit var controlHub: CapabilityHub
    @Inject lateinit var controlSettings: SettingsRepository
    @Inject lateinit var agentScreen: AgentScreen
    @Volatile internal var backgroundIme: BackgroundIme? = null
        private set

    @RequiresApi(33)
    override fun onCreateInputMethod(): android.accessibilityservice.InputMethod = object : android.accessibilityservice.InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            backgroundIme = null
            if (attribute.packageName != packageName && !bindEditor(attribute) && Build.VERSION.SDK_INT >= 34) {
                android.os.Handler(mainLooper).postDelayed({
                    if (currentInputStarted && currentInputEditorInfo === attribute && backgroundIme == null) bindEditor(attribute)
                }, 180)
            }
        }

        private fun bindEditor(attribute: EditorInfo): Boolean {
            val owner = backgroundOwner(attribute)
            if (owner == null) return false
            val ic = currentInputConnection ?: return false
            backgroundIme = BackgroundIme(owner, attribute, "a11y_ime",
                { currentInputStarted && currentInputEditorInfo === attribute },
                { ic.getSurroundingText(it, it, 0) }, { start, end -> ic.setSelection(start, end) },
                { ic.commitText(it, 1, null) })
            diveSignals.changed()
            return true
        }

        override fun onFinishInput() { backgroundIme = null }
    }

    internal fun backgroundOwner(info: EditorInfo): BackgroundIme.Owner? {
        if (Build.VERSION.SDK_INT < 34 || !::agentScreen.isInitialized) return null
        return runCatching { BackgroundIme.owner(this, info) }.getOrNull()?.takeIf { it.display == Display.DEFAULT_DISPLAY || it.display in agentScreen.displays.value.values }
    }
    internal var controlOverlay: ScreenControlOverlay? = null
        private set
    internal val showsControlOverlay: Boolean get() = controlOverlay != null
    internal val controlOccupiesTop get() = controlOverlay?.occupiesTop == true

    internal suspend fun <T> withoutControlOverlay(block: suspend () -> T): T {
        val overlay = controlOverlay ?: return block()
        return overlay.withoutOverlay(block)
    }

    /** One shared thread for screenshot callbacks (a new executor per capture leaked a thread each time). */
    private val shotExecutor = Executors.newSingleThreadExecutor()
    private val quickWindowExecutor = Executors.newSingleThreadExecutor()
    private val quickScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var quickSourceUpdate: Job? = null

    internal data class QuickSource(val windowId: Int, val packageName: String)
    private data class TimedQuickSource(val source: QuickSource?, val observedAt: Long)
    private var foregroundQuickSource: TimedQuickSource? = null
    private var explicitQuickSource: Pair<String, TimedQuickSource>? = null

    override fun onServiceConnected() {
        instance = this
        AccessibilityRecovery.connected(this)
        controlOverlay?.close()
        controlOverlay = ScreenControlOverlay(this, quickScope, controlStore, controlHub, controlSettings, agentScreen.userTakeovers)
        FloatingBallService.onControlOverlayChanged()
        if (Build.VERSION.SDK_INT >= 30) updateQuickSource()
    }
    override fun onUnbind(intent: android.content.Intent?): Boolean {
        backgroundIme = null
        AppTeaching.disconnect(this)
        if (instance === this) instance = null
        closeControlOverlay()
        quickSourceUpdate?.cancel()
        foregroundQuickSource = null
        explicitQuickSource = null
        AccessibilityRecovery.disconnected(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        backgroundIme = null
        AppTeaching.disconnect(this)
        if (instance === this) instance = null
        closeControlOverlay()
        quickScope.cancel()
        quickWindowExecutor.shutdown()
        shotExecutor.shutdown()
        super.onDestroy()
    }

    private fun closeControlOverlay() {
        val overlay = controlOverlay ?: return
        controlOverlay = null
        overlay.close()
        FloatingBallService.onControlOverlayChanged()
    }
    override fun onInterrupt() = AppTeaching.disconnect(this)

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        controlOverlay?.clearMark()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        controlOverlay?.onScreenEvent(event)
        if (io.github.jackwener.dsh.feature.settings.KeychainWindow.active) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> diveSignals.changed()
        }
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED || event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) AppTeaching.onEvent(this, event)
        if (Build.VERSION.SDK_INT >= 30 && (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)) updateQuickSource()
        // A click on the user's own screen: what opens there next is the user's doing (AgentScreen.pullBack).
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            val pkg = event.packageName?.toString()
            if (pkg != packageName && clickedOnMain(event, pkg)) lastMainClickAt = android.os.SystemClock.elapsedRealtime()
            return
        }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName || pkg == _foreground.value || pkg == SYSTEM_UI || pkg in imePackages()) return
        // Only a real app window counts as "opened": dialogs, the shade, keyboards and overlays from
        // other packages also send state changes.
        val active = runCatching { windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && (it.isActive || it.isFocused) } }.getOrNull()
        val activePkg = active?.root?.packageName?.toString()
        if (activePkg != null && activePkg != pkg) return
        _foreground.value = pkg
        TriggerEvents.appOpened(pkg)
    }

    @RequiresApi(30)
    private suspend fun quickSourceAtFocus(): QuickSource? = readQuickWindows { windows ->
        quickForegroundWindow(windows)?.let(::quickSourceOf)
    }

    internal fun quickForegroundWindow(windows: List<AccessibilityWindowInfo>): AccessibilityWindowInfo? =
        windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
            ?: windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }.maxByOrNull { it.layer }

    @RequiresApi(30)
    private fun updateQuickSource() {
        quickSourceUpdate?.cancel()
        val observedAt = SystemClock.elapsedRealtime()
        quickSourceUpdate = quickScope.launch {
            val source = quickSourceAtFocus()
            // QuickActivity's focus is expected; keep the previous external identity during launch.
            if (source?.packageName != packageName) foregroundQuickSource = TimedQuickSource(source, observedAt)
        }
    }

    /** Only the launch carrying this one-shot token may use the floating ball's source. */
    internal suspend fun markQuickPanelLaunch(): String {
        val token = UUID.randomUUID().toString()
        val observedAt = SystemClock.elapsedRealtime()
        val source = if (Build.VERSION.SDK_INT >= 30) readQuickWindows { windows ->
            val app = quickForegroundWindow(windows) ?: return@readQuickWindows null
            val remembered = foregroundQuickSource
            quickSourceOf(app) ?: remembered?.source?.takeIf {
                it.windowId == app.id && observedAt - remembered.observedAt in 0..500
            }
        } else null
        explicitQuickSource = token to TimedQuickSource(source?.takeUnless { it.packageName == packageName }, observedAt)
        return token
    }

    internal fun consumeQuickPanelSource(token: String?): QuickSource? {
        val now = SystemClock.elapsedRealtime()
        if (token != null) {
            val explicit = explicitQuickSource?.takeIf { it.first == token }?.second ?: return null
            explicitQuickSource = null
            return explicit.source.takeIf { now - explicit.observedAt <= 2_000 }
        }
        val recent = foregroundQuickSource ?: return null
        return recent.source.takeIf { now - recent.observedAt <= 2_000 }
    }

    @RequiresApi(30)
    internal suspend fun isQuickSourceFocused(source: QuickSource): Boolean = quickSourceAtFocus() == source

    @RequiresApi(30)
    internal suspend fun focusedMainApp(): String? = quickSourceAtFocus()?.packageName

    internal fun quickSourceOf(window: AccessibilityWindowInfo): QuickSource? {
        if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) return null
        val root = if (Build.VERSION.SDK_INT >= 33) window.getRoot(0) else window.root
        val pkg = root?.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return null
        return QuickSource(window.id, pkg)
    }

    /** Root lookups can block in Android IPC. Keep them off the UI thread and stop awaiting promptly. */
    @RequiresApi(30)
    internal suspend fun <T> readQuickWindows(read: (List<AccessibilityWindowInfo>) -> T): T? =
        withTimeoutOrNull(250L) {
            suspendCancellableCoroutine { continuation ->
                try {
                    val task = quickWindowExecutor.submit {
                        if (continuation.isActive) {
                            val result = runCatching {
                                read(windowsOnAllDisplays.get(Display.DEFAULT_DISPLAY).orEmpty())
                            }.getOrNull()
                            continuation.resume(result)
                        }
                    }
                    continuation.invokeOnCancellation { task.cancel(false) }
                } catch (_: RejectedExecutionException) {
                    continuation.resume(null)
                }
            }
        }

    /** The event's display is API 33+; before that, a click counts as the user's when its app has a window on the main screen. */
    private fun clickedOnMain(event: AccessibilityEvent, pkg: String?): Boolean = when {
        Build.VERSION.SDK_INT >= 33 -> event.displayId == Display.DEFAULT_DISPLAY
        Build.VERSION.SDK_INT >= 30 -> runCatching {
            windowsOnAllDisplays.get(Display.DEFAULT_DISPLAY).orEmpty().any { it.root?.packageName?.toString() == pkg }
        }.getOrDefault(false)
        else -> false
    }

    private fun imePackages(): Set<String> = runCatching {
        getSystemService(InputMethodManager::class.java).enabledInputMethodList.map { it.packageName }.toSet()
    }.getOrDefault(emptySet())

    /**
     * Snapshot of a screen as a flat element list (parallel to the live nodes). App windows come first
     * (the focused one names the package); system UI (status bar, shade) follows, marked as such;
     * keyboards, accessibility overlays and DSH's own windows (floating ball, quick panel) are left out
     * unless DSH is the only app on screen.
     */
    fun snapshot(displayId: Int = Display.DEFAULT_DISPLAY): ScreenSnapshot {
        if (io.github.jackwener.dsh.feature.settings.KeychainWindow.active)
            return ScreenSnapshot(displayId, null, emptyList(), emptyList())
        val nodes = ArrayList<AccessibilityNodeInfo>()
        val elements = ArrayList<UiElement>()
        if (Build.VERSION.SDK_INT < 30) {
            val root = rootInActiveWindow
            root?.let { walk(it, 0, false, nodes, elements) }
            return ScreenSnapshot(displayId, root?.packageName?.toString(), elements, nodes, root?.windowId)
        }
        val wins = windowsOnAllDisplays.get(displayId).orEmpty().mapNotNull { w -> w.root?.let { w to it } }
        val apps = wins.filter { it.first.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val others = apps.filter { it.second.packageName?.toString() != packageName }
        val shownApps = (others.ifEmpty { apps }).sortedByDescending { it.first.isActive || it.first.isFocused }
        val system = wins.filter { it.first.type == AccessibilityWindowInfo.TYPE_SYSTEM && it.second.packageName?.toString() != packageName }
        shownApps.forEach { (_, root) -> walk(root, 0, false, nodes, elements) }
        system.forEach { (_, root) -> walk(root, 0, true, nodes, elements) }
        val pkg = shownApps.firstOrNull()?.second?.packageName?.toString() ?: wins.firstOrNull()?.second?.packageName?.toString()
        return ScreenSnapshot(displayId, pkg, elements, nodes, shownApps.firstOrNull()?.first?.id)
    }

    /** Check the requested display now. Do not walk the UI tree or reuse an earlier foreground event. */
    internal fun launchPackage(displayId: Int): String? {
        if (instance !== this || io.github.jackwener.dsh.feature.settings.KeychainWindow.active) return null
        if (Build.VERSION.SDK_INT < 30) return if (displayId == Display.DEFAULT_DISPLAY)
            rootInActiveWindow?.packageName?.toString() else null
        val windows = windowsOnAllDisplays.get(displayId).orEmpty()
        val front = quickForegroundWindow(windows)
            ?: windows.singleOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        return front?.root?.packageName?.toString()
    }

    /** Launch previews are limited to one foreground app. Do not merge the system UI,
     * keyboard, other activities or screenshots into an app_launch result. */
    internal fun launchSnapshot(displayId: Int, expected: String): ScreenSnapshot? {
        if (Build.VERSION.SDK_INT < 30 || instance !== this ||
            io.github.jackwener.dsh.feature.settings.KeychainWindow.active) return null
        val app = windowsOnAllDisplays.get(displayId).orEmpty()
            .singleOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: return null
        if (!app.isFocused && !app.isActive) return null
        val root = app.root ?: return null
        if (root.packageName?.toString() != expected || expected == packageName || expected == SYSTEM_UI) return null
        val nodes = ArrayList<AccessibilityNodeInfo>()
        val elements = ArrayList<UiElement>()
        walk(root, 0, false, nodes, elements)
        if (nodes.isEmpty() || nodes.any { it.isPassword || it.windowId != app.id ||
                it.packageName?.toString() != expected }) return null
        return ScreenSnapshot(displayId, expected, elements, nodes, app.id)
    }

    /**
     * Presses the keyboard's action key (Enter / Search / Go / Send) in the focused field: the
     * accessibility IME-enter action (API 30+), then the accessibility service's own input connection
     * (API 33+), then DSH 输入法 when it is the current keyboard. False when none applied.
     */
    fun pressImeAction(search: Boolean): Boolean {
        val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (Build.VERSION.SDK_INT >= 30 && focused != null &&
            focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return true
        if (Build.VERSION.SDK_INT >= 33 && backgroundIme == null) inputMethod?.let { im ->
            val ic = im.currentInputConnection
            if (ic != null) {
                val declared = (im.currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
                val action = when {
                    search -> EditorInfo.IME_ACTION_SEARCH
                    declared != EditorInfo.IME_ACTION_NONE && declared != EditorInfo.IME_ACTION_UNSPECIFIED -> declared
                    else -> EditorInfo.IME_ACTION_DONE
                }
                ic.performEditorAction(action); return true // void: the editor gets it if a field is connected
            }
        }
        return DshInputMethodService.instance?.editorAction(search) == true
    }

    /** Edit only the checked field. A failed or uncertain result never dispatches a second delete. */
    fun deleteBackward(n: AccessibilityNodeInfo, displayId: Int): String? {
        if (!n.refresh() || !n.isFocused || !n.isEditable || n.isPassword || !n.isEnabled || !n.isVisibleToUser) return null
        val snapshot = snapshot(displayId)
        if (snapshot.windowId != n.windowId || snapshot.packageName != n.packageName?.toString() ||
            snapshot.nodes.singleOrNull { it.isEditable && it.isFocused } != n) return null
        val text = io.github.jackwener.dsh.core.capability.TextInput.shownText(n) ?: return null
        val (next, cursor) = io.github.jackwener.dsh.core.capability.TextInput.deleteRange(
            text, n.textSelectionStart, n.textSelectionEnd) ?: return null
        val accepted = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next)
        })
        if (!accepted) return null
        if (n.refresh() && n.isFocused && n.text?.toString() == next)
            n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, android.os.Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
            })
        return next
    }

    private fun walk(n: AccessibilityNodeInfo, depth: Int, system: Boolean, out: MutableList<AccessibilityNodeInfo>, els: MutableList<UiElement>) {
        if (!n.isVisibleToUser) return
        val text = n.text?.toString()?.take(120)
        val desc = n.contentDescription?.toString()?.take(120)
        val writable = n.canWriteText
        val interesting = !text.isNullOrBlank() || !desc.isNullOrBlank() || n.isClickable || writable || n.isScrollable || n.isCheckable
        var d = depth
        if (interesting && depth < 40) {
            out += n
            val r = Rect().also(n::getBoundsInScreen)
            val flags = buildList {
                if (n.isClickable || n.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) add("click")
                if (n.isLongClickable) add("long"); if (writable) add("edit")
                if (n.isScrollable) add("scroll"); if (n.isCheckable) add(if (n.isChecked) "checked" else "unchecked")
                if (!n.isEnabled) add("disabled"); if (n.isFocused) add("focused")
                if (n.isSelected) add("selected")
                if (android.os.Build.VERSION.SDK_INT >= 28 && n.isHeading) add("heading")
                if (isWheel(n)) add("wheel")
            }
            els += UiElement(n.className?.toString()?.substringAfterLast('.') ?: "View", text, desc, n.viewIdResourceName?.substringAfter(":id/"),
                r.centerX(), r.centerY(), depth, flags, writable, system)
            d = depth + 1
        }
        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, d, system, out, els) }
    }

    /** A picker wheel (screen_set_wheel sets it): only checked for scrollable nodes and picker/wheel classes. */
    private fun isWheel(n: AccessibilityNodeInfo): Boolean {
        val cls = n.className?.toString() ?: return false
        if (!n.isScrollable && !cls.contains("Picker") && !cls.contains("Wheel", ignoreCase = true) && !cls.contains("LoopView")) return false
        return runCatching { WheelPlan.looksLikeWheel(cls, n.isScrollable, textItems(n, maxDepth = 3, limit = 20).map { it.first }) }.getOrDefault(false)
    }

    /** Whether a keyboard is showing on [displayId] (something there takes text input). */
    fun imeShown(displayId: Int = Display.DEFAULT_DISPLAY): Boolean = runCatching {
        val wins = if (Build.VERSION.SDK_INT >= 30) windowsOnAllDisplays.get(displayId).orEmpty() else windows
        wins.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
    }.getOrDefault(false)

    suspend fun tap(x: Float, y: Float, durationMs: Long = 60, displayId: Int = Display.DEFAULT_DISPLAY) =
        gesture(Path().apply { moveTo(x, y) }, durationMs, displayId)

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long, displayId: Int = Display.DEFAULT_DISPLAY) =
        gesture(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, durationMs, displayId)

    /**
     * A slow vertical drag that rests [holdMs] at the end before lifting, so the view sees no
     * velocity and does not fling (wheels then move by exactly the dragged distance and snap).
     */
    suspend fun drag(x: Float, y1: Float, y2: Float, durationMs: Long, holdMs: Long, displayId: Int = Display.DEFAULT_DISPLAY): Boolean {
        val move = GestureDescription.StrokeDescription(Path().apply { moveTo(x, y1); lineTo(x, y2) }, 0, durationMs, true)
        if (!dispatch(GestureDescription.Builder().addStroke(move), displayId)) return false
        val rest = move.continueStroke(Path().apply { moveTo(x, y2); lineTo(x, y2) }, 0, holdMs, false)
        return dispatch(GestureDescription.Builder().addStroke(rest), displayId)
    }

    private suspend fun gesture(path: Path, durationMs: Long, displayId: Int): Boolean =
        dispatch(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)), displayId)

    private suspend fun dispatch(builder: GestureDescription.Builder, displayId: Int): Boolean = suspendCancellableCoroutine { cont ->
        if (Build.VERSION.SDK_INT >= 30) builder.setDisplayId(displayId)
        val ok = dispatchGesture(builder.build(), object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!ok && cont.isActive) cont.resume(false)
    }

    suspend fun screenshot(displayId: Int = Display.DEFAULT_DISPLAY): Bitmap? = capture(displayId).bitmap

    /** Screenshot plus the failure code (ERROR_TAKE_SCREENSHOT_SECURE_WINDOW = FLAG_SECURE on Android 14+). */
    class Capture(val bitmap: Bitmap?, val errorCode: Int?, val uptimeMillis: Long? = null)

    suspend fun capture(displayId: Int = Display.DEFAULT_DISPLAY): Capture {
        if (Build.VERSION.SDK_INT < 30) return Capture(null, null)
        // DSH's own overlays (ball, status capsule, control border) never end up in a picture of the user's screen.
        if (displayId == Display.DEFAULT_DISPLAY) return FloatingBallService.withoutOverlays { shot(displayId) }
        return shot(displayId)
    }

    @RequiresApi(34)
    internal suspend fun captureWindow(windowId: Int): Capture = shot(windowId, window = true)

    @RequiresApi(30)
    internal suspend fun captureDisplayWithOverlaysHidden(): Capture = shot(Display.DEFAULT_DISPLAY)

    @RequiresApi(30)
    private suspend fun shot(id: Int, window: Boolean = false): Capture =
        suspendCancellableCoroutine { cont ->
            val callback = object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val bmp = result.hardwareBuffer.use { buffer ->
                        if (!cont.isActive) return@use null
                        runCatching {
                            Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)?.let { hardware ->
                                try { hardware.copy(Bitmap.Config.ARGB_8888, false) }
                                finally { hardware.recycle() }
                            }
                        }.getOrNull()
                    }
                    if (cont.isActive) cont.resume(Capture(bmp, null, result.timestamp)) { _, value, _ -> value.bitmap?.recycle() }
                    else bmp?.recycle()
                }
                override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(Capture(null, errorCode)) }
            }
            if (window && Build.VERSION.SDK_INT >= 34) takeScreenshotOfWindow(id, shotExecutor, callback)
            else takeScreenshot(id, shotExecutor, callback)
        }

    /** The app in front of [displayId], from its window list only (no tree walk). */
    fun packageOn(displayId: Int): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val apps = runCatching { windowsOnAllDisplays.get(displayId).orEmpty() }.getOrDefault(emptyList()).filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        return (apps.firstOrNull { it.isActive || it.isFocused } ?: apps.firstOrNull())?.root?.packageName?.toString()
    }

    /**
     * Android 13+: commit text through the accessibility service's own input connection
     * (flagInputMethodEditor) — works in most editors without switching keyboards.
     */
    fun commitViaA11yInput(text: String, replace: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 33 || backgroundIme != null) return false
        val ic = inputMethod?.currentInputConnection ?: return false
        if (replace) { ic.performContextMenuAction(android.R.id.selectAll); ic.commitText("", 1, null) }
        ic.commitText(text, 1, null)
        return true
    }

    companion object {
        /**
         * Visible descendants of [root] (itself included) that show text, with their bounds, top to
         * bottom: the items of a wheel. Content descriptions count when there is no text.
         */
        fun textItems(root: AccessibilityNodeInfo, maxDepth: Int = 4, limit: Int = 40): List<Pair<WheelItem, AccessibilityNodeInfo>> {
            val out = ArrayList<Pair<WheelItem, AccessibilityNodeInfo>>()
            fun visit(n: AccessibilityNodeInfo, depth: Int) {
                if (out.size >= limit || !n.isVisibleToUser) return
                val label = n.text?.toString()?.takeIf { it.isNotBlank() } ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                if (label != null && (n !== root || n.childCount == 0)) {
                    val r = Rect().also(n::getBoundsInScreen)
                    if (!r.isEmpty) out += WheelItem(label.take(40), r.left, r.top, r.right, r.bottom) to n
                }
                if (depth < maxDepth) for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1) }
            }
            visit(root, 0)
            return out.sortedBy { it.first.cy }
        }

        private val bound = MutableStateFlow(false)
        internal val connected: StateFlow<Boolean> = bound
        @Volatile var instance: DshAccessibilityService? = null
            private set(value) {
                field = value
                bound.value = value != null
            }
        private const val SYSTEM_UI = "com.android.systemui"
        private val _foreground = MutableStateFlow<String?>(null)
        /** elapsedRealtime of the user's last click on the main screen (Android 11+). */
        @Volatile var lastMainClickAt = 0L
            private set
        val foregroundPackage: StateFlow<String?> = _foreground
    }
}

class ScreenSnapshot(val displayId: Int, val packageName: String?, val elements: List<UiElement>,
                     val nodes: List<AccessibilityNodeInfo>, val windowId: Int? = null) {
    /** Plain numbered listing (no stable ids), e.g. for the quick panel's "current page" context. */
    val text: String by lazy { Frame(0, packageName, elements, elements.indices.map { it.toString() }).render() }
}
