package io.github.jackwener.dsh.service

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.RoundedCorner
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.MainActivity
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.AgentScreen
import io.github.jackwener.dsh.core.capability.LiveCall
import io.github.jackwener.dsh.core.capability.ScreenRoute
import io.github.jackwener.dsh.core.capability.routeFor
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.platform.ActivityStarts
import io.github.jackwener.dsh.core.platform.AppLanguage
import io.github.jackwener.dsh.core.platform.Notifications
import io.github.jackwener.dsh.core.session.MissionAction
import io.github.jackwener.dsh.core.session.PanelSession
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.core.session.SessionModels
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.feature.quick.QuickDraft
import io.github.jackwener.dsh.feature.quick.captureScreenAttachment
import io.github.jackwener.dsh.feature.quick.captureSystemBars
import io.github.jackwener.dsh.feature.quick.nextScreenFrame
import java.util.Locale
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One entry point and a shared editor, hidden during screen capture. */
@AndroidEntryPoint
class FloatingBallService : Service(), SavedStateRegistryOwner {
    override val lifecycle = LifecycleRegistry(this)
    private val registry = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = registry.savedStateRegistry

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        io.github.jackwener.dsh.core.platform.AutoStart.taskRemoved(this, rootIntent)
        super.onTaskRemoved(rootIntent)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY
    @Inject lateinit var store: SessionStore
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var agentScreen: AgentScreen
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var wm: WindowManager
    private var view: ImageView? = null
    private var pulse: ObjectAnimator? = null
    private var capsule: ComposeView? = null
    private var bar: ComposeView? = null
    private var draft: QuickDraft? = null
    private val editing = MutableStateFlow<String?>(null)
    private var focused: String? = null
    private var label by mutableStateOf(R.string.float_idle)
    private var pillLabel by mutableStateOf(R.string.float_idle)
    private var cameraHeight by mutableStateOf<Dp?>(null)
    private var action by mutableStateOf<FloatAction?>(null)
    private var canSend by mutableStateOf(false)
    private var topOffset by mutableStateOf(0)
    private var bubble: Job? = null
    private var bubbleVisible = false
    private var border: ControlBorder? = null
    private var borderPulse: ObjectAnimator? = null
    private var inFront = false
    private var dragging = false
    private var statusOn = false
    private var island by mutableStateOf(false)
    private var configured = false
    private var screenHidden = true
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenHidden = intent.action == Intent.ACTION_SCREEN_OFF || screenLocked()
            render()
        }
    }

    private fun screenLocked() = !getSystemService(PowerManager::class.java).isInteractive ||
        getSystemService(KeyguardManager::class.java).isKeyguardLocked
    private var controlling = false
    /** Captures in progress that asked for the overlays to be hidden, and when the first hid them (0: nothing was shown). */
    private var shotHides = 0
    private var destroyed = false
    private var dockRight = true
    private var touching = false
    private var tuckJob: Job? = null
    private var tucked = false
    private var tuckMotion: ValueAnimator? = null
    private var tuckFraction = 0f
    private val appInFront = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) { inFront = true; render() }
        override fun onStop(owner: LifecycleOwner) { inFront = false; render() }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate() {
        super.onCreate()
        registry.performRestore(null)
        lifecycle.currentState = Lifecycle.State.RESUMED
        startForeground(Notifications.ID_BALL, NotificationCompat.Builder(this, Notifications.CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_stat_dsh).setContentTitle(getString(R.string.ball_running)).setOngoing(true).setSilent(true)
            .setContentIntent(Notifications.openRunning(this)).build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (io.github.jackwener.dsh.core.platform.AutoStart.stopped(this) || !Settings.canDrawOverlays(this)) { stopSelf(); return }
        wm = getSystemService(WindowManager::class.java)
        val size = dp(BALL_TOUCH_SIZE_DP)
        val usableHeight = overlaySize().second
        val lp = overlayLayout(size, size, onRight = true).apply {
            y = (usableHeight / 3).coerceAtMost((usableHeight - size).coerceAtLeast(0))
        }
        val lifecycle = ProcessLifecycleOwner.get().lifecycle
        inFront = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val v = ImageView(this).apply {
            setImageResource(R.drawable.ic_ball)
            scaleType = ImageView.ScaleType.FIT_CENTER
            alpha = 0.85f
            visibility = View.GONE
            setOnClickListener { open() }
            contentDescription = getString(R.string.app_name)
        }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    touching = true
                    tuckJob?.cancel(); tuckJob = null
                    setTucked(false)
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && (abs(e.rawX - downX) >= slop || abs(e.rawY - downY) >= slop)) { dragging = true; render() }
                    if (dragging) {
                        val (w, h) = overlaySize()
                        val dx = (e.rawX - downX).toInt()
                        val x = if (dockRight) startX - dx else startX + dx
                        lp.x = x.coerceIn(0, (w - lp.width).coerceAtLeast(0))
                        lp.y = (startY + (e.rawY - downY).toInt()).coerceIn(0, (h - lp.height).coerceAtLeast(0))
                        wm.updateViewLayout(v, lp)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    touching = false; dragging = false; dockBall(v, lp); placeCapsule(); render(); true
                }
                MotionEvent.ACTION_UP -> {
                    val wasDragging = dragging
                    touching = false
                    dragging = false
                    if (wasDragging) dockBall(v, lp) else v.performClick()
                    placeCapsule(); render()
                    true
                }
                else -> false
            }
        }
        if (!attachOverlay(v, lp)) { stopSelf(); return }
        view = v
        drawTuck()
        addCapsule()
        ContextCompat.registerReceiver(this, screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        screenHidden = screenLocked()
        active = this
        lifecycle.addObserver(appInFront)
        scope.launch {
            store.status.map { st -> st.entries.firstOrNull { it.value == RowStatus.Approval || it.value == RowStatus.Question }?.key to st.values.any { it == RowStatus.Running } }
                .distinctUntilChanged().collect { (waiting, running) -> show(waiting, running) }
        }
        scope.launch {
            settings.settings.map { it.ballStatus to it.taskIsland }.distinctUntilChanged().collect { (enabled, top) ->
                if (island != top) {
                    closeBar()
                    bubble?.cancel()
                    capsule?.animate()?.cancel()
                    capsule?.alpha = 1f
                    capsule?.scaleX = 1f
                    capsule?.scaleY = 1f
                    bubbleVisible = false
                }
                configured = true
                statusOn = enabled
                island = top
                placeCapsule()
                render()
            }
        }
        scope.launch { followStatus() }
        scope.launch { AppTeaching.state.map { it.active }.distinctUntilChanged().collect { render() } }
        scope.launch { followControl() }
    }

    /** Ball, capsule and border visibility from the current state; the only place that changes it. */
    private fun render() {
        if (destroyed) return
        val shooting = shotHides > 0
        if ((screenHidden || inFront) && bar != null) closeBar()
        val offset = if (DshAccessibilityService.instance?.controlOccupiesTop == true || AppTeaching.state.value.active) 72 else 0
        if (topOffset != offset) { topOffset = offset; placeCapsule() }
        val visible = configured && !screenHidden && !inFront && !shooting
        val entry = floatingEntry(visible, bar != null, island, label)
        bar?.visibility = if (visible) View.VISIBLE else View.GONE
        view?.visibility = if (entry == FloatingEntry.Ball) View.VISIBLE else View.GONE
        if (entry != FloatingEntry.Ball || dragging || touching) {
            tuckJob?.cancel(); tuckJob = null
            setTucked(false, animate = touching && !dragging && !shooting && !inFront)
        } else if (!tucked && tuckJob?.isActive != true && view != null) {
            tuckJob = scope.launch { delay(3000); setTucked(true) }
        }
        val hint = entry == FloatingEntry.Ball && statusOn && !dragging && bubbleVisible
        capsule?.visibility = if (entry == FloatingEntry.Island || hint) View.VISIBLE else View.GONE
        val showBorder = statusOn && controlling && !screenHidden && !shooting && DshAccessibilityService.instance?.showsControlOverlay != true &&
            (border != null || addBorder())
        border?.visibility = if (showBorder) View.VISIBLE else View.GONE
        if (showBorder && borderPulse == null && ValueAnimator.areAnimatorsEnabled()) borderPulse = ObjectAnimator.ofFloat(border, View.ALPHA, 1f, 0.45f).apply {
            duration = 1200; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; start()
        } else if (!showBorder) { borderPulse?.cancel(); borderPulse = null }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun edgeGravity(onRight: Boolean) = Gravity.TOP or (if (onRight) Gravity.RIGHT else Gravity.LEFT)

    private fun overlayLayout(width: Int, height: Int, onRight: Boolean) =
        WindowManager.LayoutParams(width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply {
            gravity = edgeGravity(onRight)
            if (Build.VERSION.SDK_INT >= 30) {
                fitInsetsTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                setFitInsetsIgnoringVisibility(true)
            }
        }

    private fun overlaySize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = wm.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return (metrics.bounds.width() - insets.left - insets.right) to
                (metrics.bounds.height() - insets.top - insets.bottom)
        }
        @Suppress("DEPRECATION")
        val metrics = android.util.DisplayMetrics().also { wm.defaultDisplay.getMetrics(it) }
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun attachOverlay(target: View, params: WindowManager.LayoutParams): Boolean = try {
        wm.addView(target, params)
        true
    } catch (e: WindowManager.BadTokenException) {
        Log.w(TAG, "Could not attach floating window", e)
        false
    } catch (e: WindowManager.InvalidDisplayException) {
        Log.w(TAG, "Floating window display is unavailable", e)
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "Floating window permission is unavailable", e)
        false
    }

    private fun dockBall(v: ImageView, lp: WindowManager.LayoutParams) {
        val (width, height) = overlaySize()
        val centerOffset = lp.x + lp.width / 2
        dockRight = (if (dockRight) width - centerOffset else centerOffset) >= width / 2
        lp.gravity = edgeGravity(dockRight)
        lp.x = 0
        lp.y = lp.y.coerceIn(0, (height - lp.height).coerceAtLeast(0))
        wm.updateViewLayout(v, lp)
        setTucked(false, animate = false)
    }

    private fun setTucked(value: Boolean, animate: Boolean = true) {
        if (tucked == value && animate) return
        tucked = value
        tuckMotion?.cancel()
        tuckMotion = null
        val target = if (value) 1f else 0f
        if (animate && ValueAnimator.areAnimatorsEnabled() && tuckFraction != target) {
            tuckMotion = ValueAnimator.ofFloat(tuckFraction, target).apply {
                duration = 220L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    tuckFraction = it.animatedValue as Float
                    drawTuck()
                }
                start()
            }
        } else {
            tuckFraction = target
            drawTuck()
        }
    }

    private fun drawTuck() {
        val v = view ?: return
        val touchSizePx = dp(BALL_TOUCH_SIZE_DP)
        val iconSizePx = BALL_ICON_SIZE_DP * resources.displayMetrics.density
        val tuckDirection = if (dockRight) 1f else -1f
        val pointDirection = -tuckDirection
        val tuckPx = iconSizePx * 0.55f * tuckFraction
        val left = if (dockRight) touchSizePx - iconSizePx else 0f
        val top = (touchSizePx - iconSizePx) / 2f
        v.scaleType = ImageView.ScaleType.MATRIX
        v.imageMatrix = Matrix().apply {
            val art = v.drawable
            if (art != null && art.intrinsicWidth > 0 && art.intrinsicHeight > 0) {
                setScale(iconSizePx / art.intrinsicWidth, iconSizePx / art.intrinsicHeight)
                postRotate(pointDirection * 90f * tuckFraction, iconSizePx / 2f, iconSizePx / 2f)
                postTranslate(left + tuckDirection * tuckPx, top)
            }
        }
    }

    private fun overlayContext(): Context {
        val language = AppLanguage.current(this) ?: return this
        return createConfigurationContext(Configuration().apply { setLocale(Locale.forLanguageTag(language)) })
    }

    private fun overlayView() = ComposeView(overlayContext()).apply {
        setViewTreeLifecycleOwner(this@FloatingBallService)
        setViewTreeSavedStateRegistryOwner(this@FloatingBallService)
        visibility = View.GONE
    }

    private fun addCapsule() {
        val c = overlayView().apply {
            setContent { FloatingPill(island, pillLabel, cameraHeight, ::open) }
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> v.pivotX = v.width / 2f }
        }
        val lp = overlayLayout(WindowManager.LayoutParams.WRAP_CONTENT, dp(44), dockRight)
        if (!attachOverlay(c, lp)) { stopSelf(); return }
        capsule = c
        placeCapsule()
    }

    private fun placeCapsule() {
        val c = capsule ?: return
        val ball = view?.layoutParams as? WindowManager.LayoutParams ?: return
        val lp = c.layoutParams as? WindowManager.LayoutParams ?: return
        lp.height = dp(if (island) 44 else 32)
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            (if (island) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        lp.gravity = if (island) Gravity.TOP or Gravity.CENTER_HORIZONTAL else edgeGravity(dockRight)
        lp.x = if (island) 0 else ball.x + ball.width + dp(5)
        lp.y = if (island) dp(topOffset) else ball.y + (ball.height - lp.height) / 2
        if (Build.VERSION.SDK_INT >= 30) {
            val camera = if (island && topOffset == 0) {
                val metrics = wm.currentWindowMetrics
                metrics.windowInsets.displayCutout?.boundingRectTop?.takeIf {
                    !it.isEmpty && it.centerY() >= dp(14) && it.width() <= dp(36) && it.height() <= dp(36) &&
                        abs(it.centerX() - metrics.bounds.centerX()) <= dp(4)
                }
            } else null
            if (camera != null) {
                lp.fitInsetsTypes = 0
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                lp.x = camera.centerX() - wm.currentWindowMetrics.bounds.centerX()
                val radius = minOf(camera.centerY(), maxOf(dp(17), camera.height() / 2 + dp(2)))
                cameraHeight = (2 * radius / resources.displayMetrics.density).dp
                lp.y = camera.centerY() - radius
                c.pivotY = radius.toFloat()
            } else {
                cameraHeight = null
                lp.fitInsetsTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
        }
        if (cameraHeight == null) c.pivotY = lp.height / 2f
        runCatching { wm.updateViewLayout(c, lp) }
    }

    /** False when the overlay permission is gone: the service stops (the ball cannot be shown either). */
    private fun addBorder(): Boolean {
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return false }
        val (w, h) = screenSize(wm)
        val lp = WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
            // Android 12+ passes touches through another app's overlay only when it is at most this opaque.
            if (Build.VERSION.SDK_INT >= 31) alpha = getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
        }
        val b = ControlBorder(this).apply { visibility = View.GONE }
        if (!attachOverlay(b, lp)) return false
        border = b
        return true
    }

    /** Keep a draft and its controls on the same conversation even if another task starts. */
    private suspend fun followStatus() {
        var last: String? = null
        combine(store.status, editing) { status, pinned ->
            val active = AgentStatus.focus(status, last)
            if (active != null) last = active
            pinned ?: active ?: last?.takeIf { it in status }
        }.distinctUntilChanged().collectLatest { id ->
            focused = id
            if (id == null) { showStatus(R.string.float_idle, null, false); return@collectLatest }
            combine(store.state(id), store.missionState(id), agentScreen.operations) { live, mission, calls ->
                val control = live.floatAction(mission)
                val text = if (control == FloatAction.Resume) R.string.sidebar_paused else live.floatLabel(calls.values.routeFor(id))
                Triple(text, control, live.hostId == null)
            }.distinctUntilChanged().flowOn(Dispatchers.Default).collectLatest { (text, control, local) ->
                showStatus(text, control, local)
                if (text == R.string.float_done || text == R.string.float_stop || text == R.string.float_fail) {
                    delay(AgentStatus.ENDED_MS)
                    showStatus(R.string.float_idle, null, local)
                }
            }
        }
    }

    private fun showStatus(text: Int, control: FloatAction?, local: Boolean) {
        action = control
        canSend = local
        if (label == text) return
        val wasIdle = label == R.string.float_idle
        label = text
        if (text != R.string.float_idle) pillLabel = text
        bubble?.cancel()
        capsule?.animate()?.cancel()
        capsule?.alpha = 1f
        capsule?.scaleX = 1f
        capsule?.scaleY = 1f
        if (island && text == R.string.float_idle && capsule?.visibility == View.VISIBLE) {
            capsule?.animate()?.scaleX(.55f)?.scaleY(.55f)?.alpha(0f)?.setDuration(180)?.withEndAction {
                render()
                capsule?.scaleX = 1f
                capsule?.scaleY = 1f
                capsule?.alpha = 1f
            }?.start()
            return
        }
        if (island && wasIdle) capsule?.apply {
            alpha = 0f
            scaleX = .55f
            scaleY = .55f
            animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(200).start()
        }
        bubbleVisible = !island && statusOn && text != R.string.float_idle
        if (bubbleVisible) bubble = scope.launch {
            delay(2400)
            capsule?.animate()?.alpha(0f)?.setDuration(240)?.withEndAction {
                bubbleVisible = false
                capsule?.alpha = 1f
                render()
            }?.start()
        }
        render()
    }

    /** The border shows while a turn operates the user's own screen ([AgentStatus.borderUntil]). */
    private suspend fun followControl() {
        var onMain = emptyMap<Long, LiveCall>()
        val lastActed = HashMap<String, Long>()
        combine(agentScreen.operations, store.status, ::Pair).collectLatest { (operations, status) ->
            val calls = operations.mapValues { (_, op) ->
                LiveCall(op.sessionId, "screen", op.route == ScreenRoute.Main, op.mutates)
            }
            val now = SystemClock.elapsedRealtime()
            onMain.filterKeys { it !in calls }.values.filter { it.acts && it.sessionId.isNotEmpty() }
                .forEach { lastActed[it.sessionId.substringBefore('/')] = now }
            onMain = calls.filterValues { it.mainScreen }
            val roots = AgentStatus.roots(status)
            lastActed.keys.retainAll { roots[it] == RowStatus.Running }
            while (true) {
                val until = AgentStatus.borderUntil(calls.values, lastActed, status, SystemClock.elapsedRealtime())
                if (controlling != (until != null)) { controlling = until != null; render() }
                if (until == null || until == Long.MAX_VALUE) break
                delay(until - SystemClock.elapsedRealtime())
            }
        }
    }

    /** Run capture after hidden overlays have passed through the frame scheduler. */
    private suspend fun <T> hidingOverlays(capture: suspend () -> T): T {
        // withContext can be cancelled on its way back after the block ran: the count is undone whenever it was taken.
        var counted = false
        try {
            withContext(Dispatchers.Main.immediate) {
                shotHides++
                counted = true
                render()
                nextScreenFrame()
                nextScreenFrame()
            }
            return capture()
        } finally {
            if (counted) withContext(NonCancellable + Dispatchers.Main.immediate) { shotHides--; render() }
        }
    }

    private fun show(waiting: String?, running: Boolean) {
        val v = view ?: return
        v.setImageResource(when { waiting != null -> R.drawable.ic_ball_attention; running -> R.drawable.ic_ball_working; else -> R.drawable.ic_ball })
        drawTuck()
        v.contentDescription = getString(when { waiting != null -> R.string.ball_needs_you; running -> R.string.ball_working; else -> R.string.app_name })
        if (running && waiting == null) {
            if (pulse == null) pulse = ObjectAnimator.ofFloat(v, View.ALPHA, 0.85f, 0.45f).apply {
                duration = 900; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; start()
            }
        } else {
            pulse?.cancel(); pulse = null
            v.alpha = 0.85f
        }
    }

    /** Full window size (displayMetrics excludes insets on some devices, which pushed the ball half off-screen). */
    private fun screenSize(wm: WindowManager): Pair<Int, Int> =
        if (android.os.Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.let { it.width() to it.height() }
        else android.util.DisplayMetrics().also { @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(it) }.let { it.widthPixels to it.heightPixels }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val v = view ?: return
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        val touchSize = dp(BALL_TOUCH_SIZE_DP)
        lp.width = touchSize
        lp.height = touchSize
        lp.x = 0
        lp.y = lp.y.coerceIn(0, (overlaySize().second - lp.height).coerceAtLeast(0))
        runCatching { wm.updateViewLayout(v, lp) }
        drawTuck()
        placeCapsule()
        border?.let { b ->
            val params = b.layoutParams as? WindowManager.LayoutParams ?: return@let
            val (w, h) = screenSize(wm)
            params.width = w
            params.height = h
            runCatching { wm.updateViewLayout(b, params) }
        }
    }

    private fun open() {
        if (bar != null) return
        scope.launch {
            // Identify the app before the editor takes focus. No pixels are read until a screenshot action is chosen.
            val source = DshAccessibilityService.instance?.let { it.consumeQuickPanelSource(it.markQuickPanelLaunch()) }
            if (bar == null && !inFront && !screenHidden) openBar(source)
        }
    }

    private fun openBar(source: DshAccessibilityService.QuickSource?) {
        val current = draft ?: run {
            val target = focused?.takeIf { label != R.string.float_idle }
                ?: PanelSession.reopen(this, System.currentTimeMillis()) { store.status.value[it]?.let { s -> s != RowStatus.Idle } == true }
                ?: store.newSessionId()
            QuickDraft(isScreen = true, originalTarget = target).also { draft = it }
        }
        val editor = overlayView()
        editor.setContent {
            val rows by store.conversations.collectAsState(initial = emptyList())
            val ballY = (view?.layoutParams as? WindowManager.LayoutParams)?.y ?: 0
            val y = if (island) topOffset + 4 else maxOf(topOffset, (ballY / resources.displayMetrics.density).toInt())
            FloatingBar(current, rows, label, action, canSend, island, dockRight, y.dp, ::closeBar, { selected ->
                val target = selected ?: store.newSessionId()
                PanelSession.remember(this, target)
                current.target = target
                pinConversation(target)
            }, {
                ActivityStarts.start(this, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SESSION, current.target))
                closeBar()
            }, { control -> changeTask(current, control) }, { prompt -> capture(current, source, prompt) }, { send(current) }) {
                ActivityStarts.start(this, Intent(this, DiveVoiceActivity::class.java)
                    .putExtra(io.github.jackwener.dsh.feature.quick.QuickActivity.EXTRA_SESSION, current.target))
                closeBar()
            }
        }
        editor.isFocusableInTouchMode = true
        editor.setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_BACK) false else {
                if (event.action == KeyEvent.ACTION_UP) closeBar()
                true
            }
        }
        val lp = overlayLayout(-1, -1, false).apply {
            flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        if (!attachOverlay(editor, lp)) return
        bar = editor
        bubbleVisible = false
        pinConversation(current.target)
        render()
    }

    private fun pinConversation(id: String) {
        if (focused != id) showStatus(R.string.float_idle, null, false)
        editing.value = id
    }

    private fun closeBar() {
        val editor = bar ?: return
        bar = null
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(editor.windowToken, 0)
        wm.removeView(editor)
        if (draft?.let { !it.busy && !it.hasContent } == true) draft = null
        editing.value = null
        render()
    }

    private fun notice(message: Int) = Toast.makeText(overlayContext(), message, Toast.LENGTH_SHORT).show()

    private fun runAction(current: QuickDraft, block: suspend (String) -> Unit) {
        if (current.busy || draft !== current) return
        val target = current.target
        current.busy = true
        scope.launch {
            try { block(target) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { notice(R.string.float_error) }
            finally { current.busy = false }
        }
    }

    private fun changeTask(current: QuickDraft, control: FloatAction) = runAction(current) { id ->
        val state = store.state(id)
        val task = store.missionState(id).value
        if (state.value.floatAction(task) != control) return@runAction
        when {
            control == FloatAction.Pause -> {
                store.pauseTask(id)
                if (state.value.running) notice(R.string.engine_stop_unconfirmed)
            }
            task != null && !task.terminal -> if (!store.taskAction(id, task, MissionAction.Resume)) notice(R.string.float_error)
            else -> store.continueTask(id)
        }
    }

    private fun capture(current: QuickDraft, source: DshAccessibilityService.QuickSource?, prompt: String?) = runAction(current) {
        val service = DshAccessibilityService.instance
        if (Build.VERSION.SDK_INT < 30) return@runAction notice(R.string.quick_capture_unsupported)
        if (service == null) return@runAction notice(R.string.ball_screen_needs_a11y)
        if (source == null) return@runAction notice(R.string.quick_capture_no_source)
        bar?.let { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0) }
        captureScreenAttachment(service, source, wm.captureSystemBars(), ::notice)?.let { image ->
            current.replaceScreen(image)
            if (prompt == null) current.clearPreset() else current.applyPreset(prompt)
        }
    }

    private fun send(current: QuickDraft) = runAction(current) { id ->
        val live = store.state(id).value
        val text = current.composer.text.trim()
        if (live.hostId != null || text.isEmpty()) return@runAction
        val images = current.outgoingImages()
        if (images.isNotEmpty() && !SessionModels.resolveConversation(live, settings.current()).choice.acceptsImages) {
            return@runAction notice(R.string.quick_draft_vision_required)
        }
        if (store.send(id, text, images, now = true)) {
            PanelSession.remember(this, id)
            draft = null
            closeBar()
        } else notice(R.string.float_error)
    }

    override fun onDestroy() {
        destroyed = true
        runCatching { unregisterReceiver(screenReceiver) }
        if (active === this) active = null
        scope.cancel()
        tuckMotion?.cancel(); tuckMotion = null
        pulse?.cancel(); pulse = null
        borderPulse?.cancel(); borderPulse = null
        ProcessLifecycleOwner.get().lifecycle.removeObserver(appInFront)
        val wm = getSystemService(WindowManager::class.java)
        listOfNotNull(view, capsule, bar, border).forEach { runCatching { wm.removeView(it) } }
        view = null; capsule = null; border = null
        lifecycle.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Thin glowing frame along the screen edges; draws only, never takes input or accessibility focus. */
    private class ControlBorder(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 10 * density; color = COLOR_WORKING; alpha = 120
            maskFilter = BlurMaskFilter(6 * density, BlurMaskFilter.Blur.NORMAL)
        }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * density; color = COLOR_WORKING }

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }

        override fun onDraw(canvas: Canvas) {
            // Follow the display's rounded corners where the system reports them (Android 12+).
            val r = (if (Build.VERSION.SDK_INT >= 31) rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat() else null)
                ?: (16 * density)
            val i = line.strokeWidth / 2
            canvas.drawRoundRect(i, i, width - i, height - i, r, r, glow)
            canvas.drawRoundRect(i, i, width - i, height - i, r, r, line)
        }
    }

    companion object {
        private const val TAG = "FloatingBallService"
        private const val BALL_TOUCH_SIZE_DP = 48
        private const val BALL_ICON_SIZE_DP = 40.56f
        private const val COLOR_WORKING = 0xFF4176E6.toInt()

        /** The running service (cleared in onDestroy). */
        @SuppressLint("StaticFieldLeak")
        @Volatile private var active: FloatingBallService? = null

        internal fun isRunning() = active != null

        internal fun onControlOverlayChanged() { active?.render() }

        /** Runs [capture] (a picture of the user's screen) with the ball, capsule and border hidden. */
        suspend fun <T> withoutOverlays(capture: suspend () -> T): T {
            val ball = active
            val service = DshAccessibilityService.instance
            suspend fun withoutBall(): T = if (ball == null) capture() else ball.hidingOverlays(capture)
            return if (service == null) withoutBall() else service.withoutControlOverlay { withoutBall() }
        }

        fun setEnabled(context: Context, on: Boolean) {
            val i = Intent(context, FloatingBallService::class.java)
            if (!on || io.github.jackwener.dsh.core.platform.AutoStart.stopped(context) || !Settings.canDrawOverlays(context)) {
                context.stopService(i)
                return
            }
            try {
                context.startForegroundService(i)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Android did not allow the floating ball service to start", e)
            } catch (e: SecurityException) {
                Log.w(TAG, "Cannot start floating ball service", e)
            }
        }
    }
}
