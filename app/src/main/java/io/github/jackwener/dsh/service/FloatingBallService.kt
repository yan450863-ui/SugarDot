package io.github.jackwener.dsh.service

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.RoundedCorner
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.MainActivity
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.AgentScreen
import io.github.jackwener.dsh.core.capability.LiveCall
import io.github.jackwener.dsh.core.capability.ScreenRoute
import io.github.jackwener.dsh.core.capability.routeFor
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.platform.ActivityStarts
import io.github.jackwener.dsh.core.platform.Notifications
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.feature.conversation.ToolPresentation
import io.github.jackwener.dsh.feature.quick.QuickActivity
import io.github.jackwener.dsh.feature.quick.nextScreenFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.math.abs

/**
 * Edge-docked floating button that opens the quick panel from any app. Hidden while our own UI is in front.
 * Pulses while a turn runs and turns orange when a conversation waits for the user; a tap then opens that
 * conversation (TapTargets), otherwise the quick panel;
 * a double tap opens the quick panel, where the user may explicitly request a screenshot.
 *
 * With 操作时显示状态 on, a one-line capsule beside it says what the running turn does (or that it
 * needs the user, or how it ended), and a glowing border frames the screen while the agent
 * operates the user's own screen. None of them shows in DSH's own screenshots ([withoutOverlays]).
 */
@AndroidEntryPoint
class FloatingBallService : Service() {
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
    private var panelLaunch: Job? = null
    private var pulse: ObjectAnimator? = null
    private var capsule: TextView? = null
    /** The conversation the capsule speaks for (tap opens it). */
    private var capsuleSession: String? = null
    private var border: ControlBorder? = null
    private var borderPulse: ObjectAnimator? = null
    private var inFront = false
    private var dragging = false
    private var statusOn = false
    private var island = false
    private var displayedStatus: CapsuleStatus? = null
    private var displayedApp: String? = null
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
            visibility = if (inFront) View.GONE else View.VISIBLE
            contentDescription = getString(R.string.app_name)
        }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var lastTap = 0L
        val singleTap = Runnable { open() }
        val doubleTapMs = ViewConfiguration.getDoubleTapTimeout().toLong()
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
                    if (!wasDragging) {
                        // A single tap waits out the double-tap window; a double tap opens the panel directly.
                        if (e.eventTime - lastTap < doubleTapMs) { v.removeCallbacks(singleTap); lastTap = 0; go(TapTarget.Panel()) }
                        else { lastTap = e.eventTime; v.postDelayed(singleTap, doubleTapMs) }
                    }
                    else {
                        // Re-read the size on every drop: rotation and fold changes move the far edge.
                        dockBall(v, lp)
                    }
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
                statusOn = enabled
                island = top
                showCapsule(capsuleSession, displayedStatus, displayedApp)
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
        view?.visibility = when { inFront -> View.GONE; shooting -> View.INVISIBLE; else -> View.VISIBLE }
        if (inFront || shooting || dragging || touching) {
            tuckJob?.cancel(); tuckJob = null
            setTucked(false, animate = touching && !dragging && !shooting && !inFront)
        } else if (!tucked && tuckJob?.isActive != true && view != null) {
            tuckJob = scope.launch { delay(3000); setTucked(true) }
        }
        val visible = statusOn && !screenHidden && !inFront && !shooting && !dragging && capsuleSession != null &&
            (!island || (DshAccessibilityService.instance?.controlOccupiesTop != true && !AppTeaching.state.value.active))
        capsule?.let { c ->
            if (!visible) {
                c.animate().cancel()
                c.visibility = View.GONE
            } else if (c.visibility != View.VISIBLE) {
                c.visibility = View.VISIBLE
                c.translationY = 0f
                if (island && ValueAnimator.areAnimatorsEnabled()) {
                    c.translationY = -dp(8).toFloat()
                    c.animate().translationY(0f).setDuration(180).setInterpolator(DecelerateInterpolator()).start()
                }
            }
        }
        val showBorder = statusOn && controlling && !shooting && DshAccessibilityService.instance?.showsControlOverlay != true &&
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

    private fun addCapsule() {
        val c = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setSingleLine(); ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(CAPSULE_FILL) }
            visibility = View.GONE
            setOnClickListener { capsuleSession?.let { id -> go(TapTargets.capsule(id, QuickActivity.panelSession(this@FloatingBallService))) } }
        }
        val lp = overlayLayout(WindowManager.LayoutParams.WRAP_CONTENT, dp(32), dockRight)
        if (!attachOverlay(c, lp)) return
        capsule = c
        placeCapsule()
    }

    /** The top layout uses the same system bar and display cutout insets as the ball. */
    private fun placeCapsule() {
        val c = capsule ?: return
        val ball = view?.layoutParams as? WindowManager.LayoutParams ?: return
        val lp = c.layoutParams as? WindowManager.LayoutParams ?: return
        val w = overlaySize().first
        val gap = dp(6)
        lp.height = dp(if (island) 40 else 32)
        lp.gravity = if (island) Gravity.TOP or Gravity.CENTER_HORIZONTAL else edgeGravity(dockRight)
        lp.x = if (island) 0 else ball.x + ball.width + gap
        lp.y = if (island) gap else ball.y + (ball.height - lp.height) / 2
        c.maxWidth = (w - lp.x - dp(if (island) 104 else 26)).coerceIn(0, dp(240))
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

    /** The capsule follows one conversation ([AgentStatus.focus]); when it ends, its outcome shows for a moment. */
    private suspend fun followStatus() {
        var focused: String? = null
        store.status.map { AgentStatus.focus(it, focused) }.distinctUntilChanged().collectLatest { id ->
            val prev = focused
            focused = id
            if (id == null) {
                val end = prev?.let { AgentStatus.of(store.state(it).value) as? CapsuleStatus.Ended }
                if (prev != null && end != null) { showCapsule(prev, end, null); delay(AgentStatus.ENDED_MS) }
                showCapsule(null, null, null)
                return@collectLatest
            }
            combine(store.state(id), agentScreen.operations) { live, calls -> AgentStatus.of(live, calls.values.routeFor(id)) }
                .distinctUntilChanged()
                .map { st -> st to (st as? CapsuleStatus.Working)?.takeIf { it.background }?.let { backgroundApp(id) } }
                .flowOn(Dispatchers.Default)
                .collect { (st, app) -> showCapsule(id, st, app) }
        }
    }

    private fun backgroundApp(sessionId: String): String? =
        agentScreen.current(sessionId)?.let { d -> runCatching { DshAccessibilityService.instance?.packageOn(d) }.getOrNull() }?.let(agentScreen::label)

    private fun showCapsule(sessionId: String?, status: CapsuleStatus?, app: String?) {
        val c = capsule ?: return
        displayedStatus = status
        displayedApp = app
        capsuleSession = sessionId.takeIf { status != null }
        Notifications.updateDynamicStatus(
            this,
            status?.takeIf { it is CapsuleStatus.Working || it is CapsuleStatus.NeedsYou }
                ?.islandLabel { getString(it) },
            active = island,
        )
        if (status != null) {
            c.text = if (island) status.islandLabel { getString(it) } else capsuleText(status, app)
            c.contentDescription = c.text
            val color = when (status) {
                is CapsuleStatus.NeedsYou -> COLOR_NEEDS_YOU
                is CapsuleStatus.Working -> COLOR_WORKING
                is CapsuleStatus.Ended -> when (status.end) {
                    CapsuleStatus.End.Done -> COLOR_DONE; CapsuleStatus.End.Stopped -> COLOR_STOPPED; CapsuleStatus.End.Failed -> COLOR_FAILED
                }
            }
            (c.background as? GradientDrawable)?.apply {
                cornerRadius = dp(22).toFloat()
                setColor(if (island) 0xFF101218.toInt() else CAPSULE_FILL)
                setStroke(if (island) 0 else dp(1), color)
            }
            val dot = if (island) GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setSize(dp(9), dp(9))
                setColor(color)
            } else null
            c.compoundDrawablePadding = if (island) dp(9) else 0
            c.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
            placeCapsule()
        }
        render()
    }

    private fun capsuleText(s: CapsuleStatus, app: String?): String = when (s) {
        is CapsuleStatus.NeedsYou -> when (s.need) {
            CapsuleStatus.Need.Permission -> getString(R.string.status_needs_you, getString(R.string.status_permission))
            CapsuleStatus.Need.Approval -> s.detail?.let { getString(R.string.status_needs_you, getString(R.string.status_approve, getString(ToolPresentation.info(it).title))) }
            else -> s.detail?.takeIf { it.isNotBlank() }?.let { getString(R.string.status_needs_you, it.lineSequence().first()) }
        } ?: getString(R.string.ball_needs_you)
        is CapsuleStatus.Working -> {
            val step = s.step?.let(::stepText)
            when {
                s.background && app != null -> if (step != null) getString(R.string.status_background_step, app, step) else getString(R.string.status_background, app)
                s.route == ScreenRoute.Agent -> getString(R.string.run_agent_screen, step ?: getString(R.string.status_thinking))
                s.route == ScreenRoute.Main -> getString(R.string.run_main_screen, step ?: getString(R.string.status_thinking))
                else -> step ?: getString(R.string.status_thinking)
            }
        }
        is CapsuleStatus.Ended -> getString(when (s.end) {
            CapsuleStatus.End.Done -> R.string.turn_done; CapsuleStatus.End.Stopped -> R.string.turn_stopped; CapsuleStatus.End.Failed -> R.string.status_failed
        })
    }

    /** The conversation row's wording: tool title plus its one-line summary (点击 “提交订单”). */
    private fun stepText(t: Block.Tool): String {
        val title = getString(ToolPresentation.info(t.name).title)
        return ToolPresentation.summary(this, t)?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { "$title $it" } ?: title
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

    /** A tap: the conversation waiting for the user or running (never a new one while a task runs, #39), else the quick panel. */
    private fun open() = go(TapTargets.ball(store.status.value, capsuleSession, QuickActivity.panelSession(this)))

    private fun go(target: TapTarget) {
        panelLaunch?.cancel()
        when (target) {
            is TapTarget.Conversation -> ActivityStarts.start(this,
                Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SESSION, target.sessionId))
            is TapTarget.Panel -> panelLaunch = scope.launch {
                val token = DshAccessibilityService.instance?.markQuickPanelLaunch()
                ActivityStarts.start(this@FloatingBallService, Intent(this@FloatingBallService, QuickActivity::class.java).apply {
                    action = QuickActivity.ACTION_FLOATING_PANEL
                    token?.let { putExtra(QuickActivity.EXTRA_CAPTURE_SOURCE_TOKEN, it) }
                    target.sessionId?.let { putExtra(QuickActivity.EXTRA_SESSION, it) }
                })
            }
        }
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
        listOfNotNull(view, capsule, border).forEach { runCatching { wm.removeView(it) } }
        view = null; capsule = null; border = null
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
        private const val CAPSULE_FILL = 0xE60F1115.toInt()
        private const val COLOR_WORKING = 0xFF4176E6.toInt()
        private const val COLOR_NEEDS_YOU = 0xFFF59E0B.toInt()
        private const val COLOR_DONE = 0xFF22C55E.toInt()
        private const val COLOR_STOPPED = 0xFF9CA3AF.toInt()
        private const val COLOR_FAILED = 0xFFEF4444.toInt()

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
