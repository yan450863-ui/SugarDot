package io.github.jackwener.dsh.service

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.CapabilityHub
import io.github.jackwener.dsh.core.capability.LiveCall
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.feature.quick.nextScreenFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal data class ScreenControlTarget(val session: String, val background: Boolean, val dangerous: Boolean)

internal fun screenControlTarget(calls: Collection<LiveCall>, roots: Map<String, RowStatus>, preferred: String?,
                                 userTakeovers: Set<String> = emptySet()): ScreenControlTarget? {
    val actions = calls.filter {
        val session = it.sessionId.substringBefore('/')
        it.engineManaged && it.acts && it.tool.startsWith("screen_") && roots[session] == RowStatus.Running &&
            (it.mainScreen || session !in userTakeovers)
    }
    val chosen = actions.lastOrNull { it.dangerous } ?: actions.lastOrNull { it.sessionId.substringBefore('/') == preferred }
        ?: actions.lastOrNull() ?: return null
    return ScreenControlTarget(chosen.sessionId.substringBefore('/'), !chosen.mainScreen, chosen.dangerous)
}

internal class ScreenControlOverlay(
    private val service: AccessibilityService,
    private val scope: CoroutineScope,
    private val store: SessionStore,
    private val hub: CapabilityHub,
    settings: SettingsRepository,
    userTakeovers: StateFlow<Set<String>>,
) {
    private enum class Phase { Active, Waiting, Stopping, Ended, StopUnconfirmed }

    private val wm = service.getSystemService(WindowManager::class.java)
    private val power = service.getSystemService(PowerManager::class.java)
    private var screenOn = power.isInteractive
    private var motionAllowed = systemAllowsMotion()
    private var enabled = false
    private var target: ScreenControlTarget? = null
    private var phase: Phase? = null
    private var endedUntil = 0L
    private var stopJob: Job? = null
    private var hidden = 0
    private var mark: DiveMark? = null
    private var expiry: Job? = null
    private var voice: DiveVoiceService? = null
    private var edgeMist: EdgeMist? = null
    private var capsule: TextView? = null
    private var capsuleTop = dp(36)
    internal val occupiesTop get() = capsule != null
    private var motion: ValueAnimator? = null
    private val screenEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) {
                refreshVisibleMistMotion()
                return
            }
            screenOn = intent.action == Intent.ACTION_SCREEN_ON
            if (!screenOn) {
                clearMark()
                voice?.end()
            }
            render()
        }
    }
    private val monitor = scope.launch {
        val ownership = combine(store.status, userTakeovers, ::Pair)
        combine(hub.liveCalls, ownership, settings.settings.map { it.ballStatus }.distinctUntilChanged(), ::Triple)
            .collectLatest { (calls, ownershipState, show) ->
                enabled = show
                val (statuses, takenOver) = ownershipState
                val roots = AgentStatus.roots(statuses)
                if (phase == Phase.Stopping && stopJob?.isActive == true) { render(); return@collectLatest }
                val present = screenControlTarget(calls.values, roots, target?.session, takenOver)
                if (present != null) {
                    target = present
                    if (phase != Phase.StopUnconfirmed) phase = Phase.Active
                }
                if (target?.let { it.background && it.session in takenOver } == true) finish()
                when (roots[target?.session]) {
                    RowStatus.Question, RowStatus.Approval -> { phase = Phase.Waiting; render(); return@collectLatest }
                    RowStatus.Running -> if (target != null) {
                        if (phase != Phase.StopUnconfirmed) phase = Phase.Active
                        render()
                        return@collectLatest
                    }
                    else -> Unit
                }
                if (target != null) finish()
                if (phase == Phase.Ended) {
                    delay((endedUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    phase = null
                }
                render()
            }
    }
    private var closed = false

    init {
        ContextCompat.registerReceiver(service, screenEvents, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun dp(n: Int) = (n * service.resources.displayMetrics.density + 0.5f).toInt()

    private fun finish() {
        target = null
        phase = Phase.Ended
        endedUntil = SystemClock.elapsedRealtime() + 1_000L
        if (screenOn && enabled && hidden == 0) capsule?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        render()
    }

    private fun stop() {
        voice?.let {
            val sameSession = target?.session == it.session
            it.end(stopCurrent = sameSession)
            if (sameSession) return
        }
        val id = target?.session ?: return
        clearMark(id)
        if (stopJob?.isActive == true || phase == Phase.Ended) return
        if (AgentStatus.roots(store.status.value)[id].let { it == null || it == RowStatus.Idle }) return
        phase = Phase.Stopping
        render()
        stopJob = scope.launch {
            try {
                hub.cancelSession(id, "user stopped screen control")
                withContext(NonCancellable) { store.stop(id) }
                if (closed) return@launch
                finish()
                delay(1_000L)
                if (phase == Phase.Ended) { phase = null; render() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (!closed) { phase = Phase.StopUnconfirmed; render() }
            }
        }
    }

    fun updateVoice(live: DiveVoiceService?): Boolean {
        voice = live
        render()
        return capsule != null
    }

    private fun render() {
        val live = voice
        val state = phase.takeIf { enabled && !(live != null && it == Phase.Ended) }
        if (closed || !screenOn || (state == null && live == null)) { detach(); return }
        if (hidden > 0) {
            edgeMist?.visibility = View.GONE
            capsule?.visibility = View.GONE
            cancelMotion()
            return
        }
        val pane = capsule ?: attachCapsule() ?: return
        val mist = if (state != null) edgeMist ?: attachMist() else null
        if (state == null) { edgeMist?.visibility = View.INVISIBLE; cancelMotion() }
        val tint = when {
            state == Phase.Waiting -> 0xFFFFB020.toInt()
            state == Phase.StopUnconfirmed || target?.dangerous == true -> 0xFFFF4D4F.toInt()
            else -> 0xFF1679F0.toInt()
        }
        val control = when (state) {
            null -> null
            Phase.Waiting -> R.string.screen_control_waiting
            Phase.Stopping -> R.string.screen_control_stopping
            Phase.StopUnconfirmed -> R.string.screen_control_stop_unconfirmed
            Phase.Ended -> R.string.screen_control_ended
            Phase.Active -> when {
                target?.dangerous == true -> R.string.screen_control_danger
                target?.background == true -> R.string.screen_control_background
                else -> R.string.screen_control_active
            }
        }?.let { service.getString(it) }
        val label = when {
            live == null -> control
            control == null -> live.caption
            else -> "$control\n${live.caption}"
        }
        if (pane.text != label) {
            pane.text = label
            if (motionAllowed && pane.isAttachedToWindow && live == null) {
                pane.alpha = .78f
                pane.animate().alpha(1f).setDuration(130).start()
            }
        }
        val touchable = live != null || state == Phase.Active || state == Phase.Waiting || state == Phase.StopUnconfirmed
        pane.isClickable = touchable
        val params = pane.layoutParams as WindowManager.LayoutParams
        val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val nextFlags = if (touchable) params.flags and flag.inv() else params.flags or flag
        if (params.flags != nextFlags) { params.flags = nextFlags; runCatching { wm.updateViewLayout(pane, params) } }
        pane.visibility = View.VISIBLE
        mist?.let {
            it.tint = tint
            it.visibility = if (state == Phase.Ended) View.INVISIBLE else View.VISIBLE
            updateMistMotion(it)
        }
    }

    private fun refreshVisibleMistMotion() {
        motionAllowed = systemAllowsMotion()
        edgeMist?.takeIf { it.visibility == View.VISIBLE }?.let(::updateMistMotion)
    }

    private fun systemAllowsMotion(): Boolean = !power.isPowerSaveMode

    private fun updateMistMotion(mist: EdgeMist) {
        if (phase != Phase.Active || !motionAllowed) {
            cancelMotion()
            mist.alpha = 0.91f
            return
        }
        if (motion != null) return
        val animator = ValueAnimator.ofFloat(0.72f, 1f).apply {
            duration = 3_600L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { mist.alpha = it.animatedValue as Float }
        }
        motion = animator
        animator.start()
    }

    private fun window(width: Int, height: Int, flags: Int) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
    }

    private fun fullScreen() = window(-1, -1, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE).apply {
        if (Build.VERSION.SDK_INT >= 30) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }

    fun showMark(view: DiveMark): Boolean {
        if (closed || !screenOn) return false
        clearMark()
        if (hidden > 0) view.visibility = View.GONE
        if (runCatching { wm.addView(view, fullScreen()) }.isFailure) return false
        mark = view
        placeCapsule()
        expiry = scope.launch { delay(15_000); clearMark() }
        return true
    }

    fun clearMark(session: String? = null, clicked: Boolean = false) {
        val view = mark ?: return
        if (session != null && view.session != session) return
        mark = null
        placeCapsule()
        expiry?.cancel()
        runCatching { wm.removeViewImmediate(view) }
        view.dismissed.complete(clicked)
    }

    fun onScreenEvent(event: AccessibilityEvent) {
        val current = mark ?: return
        if (io.github.jackwener.dsh.feature.settings.KeychainWindow.active) return clearMark()
        if (event.windowId == current.window) {
            when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_CLICKED -> clearMark(clicked = true)
                AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> clearMark()
                AccessibilityEvent.TYPE_WINDOWS_CHANGED ->
                    if (event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0) clearMark()
            }
        } else if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.className?.toString() != DiveMark::class.java.name) clearMark()
    }

    private fun placeCapsule() {
        val pane = capsule ?: return
        val params = pane.layoutParams as WindowManager.LayoutParams
        val bottom = mark?.nearTop == true
        val gravity = Gravity.CENTER_HORIZONTAL or (if (bottom) Gravity.BOTTOM else Gravity.TOP)
        val offset = if (bottom) dp(80) else capsuleTop
        if (params.gravity == gravity && params.y == offset) return
        params.gravity = gravity
        params.y = offset
        runCatching { wm.updateViewLayout(pane, params) }
    }

    private fun attachMist(): EdgeMist? {
        val view = EdgeMist(service)
        val lp = fullScreen()
        view.setOnApplyWindowInsetsListener { _, insets ->
            view.updateRoundedCorners(insets)
            val safe = insets.displayCutout?.safeInsetTop ?: 0
            @Suppress("DEPRECATION")
            val bars = if (Build.VERSION.SDK_INT >= 30) insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top else insets.stableInsetTop
            capsuleTop = maxOf(maxOf(safe, bars) + dp(8), dp(28))
            placeCapsule()
            insets
        }
        return if (runCatching { wm.addView(view, lp) }.isSuccess) view.also { edgeMist = it } else null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachCapsule(): TextView? {
        val pane = TextView(service).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(6), dp(14), dp(6))
            minHeight = dp(42)
            maxWidth = (resources.displayMetrics.widthPixels - dp(32)).coerceAtLeast(dp(120))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(0xF0141822.toInt()) }
            setOnClickListener { voice?.openChat() ?: stop() }
            var downY = 0f
            setOnTouchListener { view, event ->
                if (!view.isClickable) return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> downY = event.rawY
                    MotionEvent.ACTION_UP -> if (downY - event.rawY >= dp(24)) stop()
                        else if (voice != null && kotlin.math.abs(downY - event.rawY) < dp(10)) view.performClick()
                    MotionEvent.ACTION_CANCEL -> downY = 0f
                }
                true
            }
        }
        val lp = window(-2, -2, WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL).apply { y = dp(36) }
        if (runCatching { wm.addView(pane, lp) }.isFailure) return null
        capsule = pane
        placeCapsule()
        FloatingBallService.onControlOverlayChanged()
        return pane
    }

    private fun cancelMotion() {
        motion?.cancel()
        motion = null
    }

    private fun detach() {
        cancelMotion()
        val hadCapsule = occupiesTop
        listOfNotNull(edgeMist, capsule).forEach { runCatching { wm.removeViewImmediate(it) } }
        edgeMist = null; capsule = null
        if (hadCapsule) FloatingBallService.onControlOverlayChanged()
    }

    suspend fun <T> withoutOverlay(block: suspend () -> T): T {
        var counted = false
        try {
            withContext(Dispatchers.Main.immediate) {
                val visible = capsule?.visibility == View.VISIBLE || mark?.visibility == View.VISIBLE
                hidden++
                counted = true
                mark?.visibility = View.GONE
                render()
                if (visible) { nextScreenFrame(); nextScreenFrame() }
            }
            return block()
        } finally {
            if (counted) withContext(NonCancellable + Dispatchers.Main.immediate) {
                hidden--
                if (hidden == 0) mark?.visibility = View.VISIBLE
                render()
            }
        }
    }

    fun close() {
        closed = true
        voice?.end()
        clearMark()
        monitor.cancel()
        // A stop already requested by the user is allowed to finish on unbind.
        service.unregisterReceiver(screenEvents)
        detach()
    }

    private class EdgeMist(context: Context) : View(context) {
        var tint = Color.WHITE
            set(value) {
                if (field == value) return
                field = value
                invalidateEdges()
            }

        private data class Edge(val strip: Path, val radius: Float, val cornerPaint: Paint?)

        private val feather = 9f * resources.displayMetrics.density
        private val stripPaint = Paint()
        private var cornerRadii = List(4) { 0f }
        private var edges = emptyList<Edge>()

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }

        override fun hasOverlappingRendering() = false

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            invalidateEdges()
        }

        fun updateRoundedCorners(insets: WindowInsets) {
            if (Build.VERSION.SDK_INT < 31) return
            val radii = listOf(
                RoundedCorner.POSITION_TOP_LEFT, RoundedCorner.POSITION_TOP_RIGHT,
                RoundedCorner.POSITION_BOTTOM_RIGHT, RoundedCorner.POSITION_BOTTOM_LEFT,
            ).map { insets.getRoundedCorner(it)?.radius?.toFloat() ?: 0f }
            if (radii == cornerRadii) return
            cornerRadii = radii
            invalidateEdges()
        }

        private fun invalidateEdges() {
            edges = emptyList()
            invalidate()
        }

        private fun buildEdges() {
            val halfShortSide = minOf(width, height) / 2f
            val depth = minOf(feather, halfShortSide)
            val radii = cornerRadii.map { minOf(it, halfShortSide) }
            val color = ColorUtils.blendARGB(tint, Color.WHITE, 0.36f)
            fun mistColor(distance: Float): Int {
                val falloff = (1f - distance / depth).coerceIn(0f, 1f)
                return ColorUtils.setAlphaComponent(color, (56f * falloff * falloff).roundToInt())
            }
            stripPaint.shader = LinearGradient(
                0f, 0f, 0f, depth,
                IntArray(GRADIENT_STEPS) { mistColor(depth * it / (GRADIENT_STEPS - 1)) },
                null, Shader.TileMode.CLAMP,
            )
            edges = radii.mapIndexed { index, start ->
                val end = radii[(index + 1) % radii.size]
                val length = (if (index % 2 == 0) width else height).toFloat()
                // Share the diagonal between strips wherever the corner radius ends inside the mist.
                val strip = Path().apply {
                    moveTo(start, 0f)
                    lineTo(length - end, 0f)
                    lineTo(length - end, minOf(end, depth))
                    lineTo(length - maxOf(end, depth), depth)
                    lineTo(maxOf(start, depth), depth)
                    lineTo(start, minOf(start, depth))
                    close()
                }
                val cornerPaint = start.takeIf { it > 0f }?.let { radius ->
                    val span = minOf(depth / radius, 1f)
                    val stops = FloatArray(GRADIENT_STEPS) { 1f - span + span * it / (GRADIENT_STEPS - 1) }
                    val colors = IntArray(GRADIENT_STEPS) { mistColor((1f - stops[it]) * radius) }
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(radius, radius, radius, colors, stops, Shader.TileMode.CLAMP)
                    }
                }
                Edge(strip, start, cornerPaint)
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (width == 0 || height == 0) return
            if (edges.isEmpty()) buildEdges()
            edges.forEachIndexed { index, edge ->
                val saved = canvas.save()
                val x = if (index == 1 || index == 2) width.toFloat() else 0f
                val y = if (index >= 2) height.toFloat() else 0f
                canvas.translate(x, y)
                canvas.rotate(index * 90f)
                canvas.drawPath(edge.strip, stripPaint)
                edge.cornerPaint?.let {
                    val diameter = 2f * edge.radius
                    canvas.drawArc(0f, 0f, diameter, diameter, 180f, 90f, true, it)
                }
                canvas.restoreToCount(saved)
            }
        }

        companion object {
            private const val GRADIENT_STEPS = 9
        }
    }
}
