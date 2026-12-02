package io.github.jackwener.dsh.service

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.TextView
import androidx.core.content.ContextCompat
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class ScreenControlTarget(val session: String, val background: Boolean, val dangerous: Boolean)

private const val STATIC_BORDER = -1f

internal fun screenControlTarget(calls: Collection<LiveCall>, roots: Map<String, RowStatus>, preferred: String?): ScreenControlTarget? {
    val actions = calls.filter {
        it.engineManaged && it.acts && it.tool.startsWith("screen_") && roots[it.sessionId.substringBefore('/')] == RowStatus.Running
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
) {
    private enum class Phase { Active, Waiting, Stopping, Ended, StopUnconfirmed }

    private val wm = service.getSystemService(WindowManager::class.java)
    private val power = service.getSystemService(PowerManager::class.java)
    private var screenOn = power.isInteractive
    private var motionAllowed = systemAllowsMotion()
    private var enabled = false
    private var target: ScreenControlTarget? = null
    private var phase: Phase? = null
    private var hadAction = false
    private var lingerUntil = 0L
    private var endedUntil = 0L
    private var stopJob: Job? = null
    private var hidden = 0
    private var border: Ring? = null
    private var capsule: TextView? = null
    private var motion: ValueAnimator? = null
    private val motionSetting = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            refreshVisibleRingMotion()
        }
    }
    private val screenEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) {
                refreshVisibleRingMotion()
                return
            }
            screenOn = intent.action == Intent.ACTION_SCREEN_ON
            render()
        }
    }
    private val monitor = scope.launch {
        combine(hub.liveCalls, store.status, settings.settings.map { it.ballStatus }.distinctUntilChanged(), ::Triple)
            .collectLatest { (calls, statuses, show) ->
                enabled = show
                val roots = AgentStatus.roots(statuses)
                val now = SystemClock.elapsedRealtime()
                if (phase == Phase.Stopping && stopJob?.isActive == true) { render(); return@collectLatest }
                val present = screenControlTarget(calls.values, roots, target?.session)
                if (present != null) {
                    target = present
                    if (phase != Phase.StopUnconfirmed) phase = Phase.Active
                }
                if (hadAction && present == null) lingerUntil = now + AgentStatus.BORDER_LINGER_MS
                hadAction = present != null
                when (roots[target?.session]) {
                    RowStatus.Question, RowStatus.Approval -> { phase = Phase.Waiting; render(); return@collectLatest }
                    RowStatus.Running -> if (target != null) {
                        if (phase != Phase.StopUnconfirmed) phase = Phase.Active
                        render()
                        if (present != null) return@collectLatest
                        delay((lingerUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0))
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
        service.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, motionSetting,
        )
    }

    private fun dp(n: Int) = (n * service.resources.displayMetrics.density + 0.5f).toInt()

    private fun finish() {
        target = null
        hadAction = false
        phase = Phase.Ended
        endedUntil = SystemClock.elapsedRealtime() + 1_000L
        if (screenOn && enabled && hidden == 0) capsule?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        render()
    }

    private fun stop() {
        val id = target?.session ?: return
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

    private fun render() {
        val state = phase
        if (closed || !enabled || !screenOn || state == null) { detach(); return }
        if (hidden > 0) {
            border?.visibility = View.GONE
            capsule?.visibility = View.GONE
            cancelMotion()
            return
        }
        val pane = capsule ?: attachCapsule() ?: return
        val ring = border ?: attachRing()
        val tint = when {
            state == Phase.Waiting -> 0xFFFFB020.toInt()
            state == Phase.StopUnconfirmed || target?.dangerous == true -> 0xFFFF4D4F.toInt()
            else -> 0xFF4A9EFF.toInt()
        }
        pane.text = service.getString(when (state) {
            Phase.Waiting -> R.string.screen_control_waiting
            Phase.Stopping -> R.string.screen_control_stopping
            Phase.StopUnconfirmed -> R.string.screen_control_stop_unconfirmed
            Phase.Ended -> R.string.screen_control_ended
            Phase.Active -> when {
                target?.dangerous == true -> R.string.screen_control_danger
                target?.background == true -> R.string.screen_control_background
                else -> R.string.screen_control_active
            }
        })
        val touchable = state == Phase.Active || state == Phase.Waiting || state == Phase.StopUnconfirmed
        pane.isClickable = touchable
        val params = pane.layoutParams as WindowManager.LayoutParams
        val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val nextFlags = if (touchable) params.flags and flag.inv() else params.flags or flag
        if (params.flags != nextFlags) { params.flags = nextFlags; runCatching { wm.updateViewLayout(pane, params) } }
        pane.visibility = View.VISIBLE
        (pane.background as GradientDrawable).setStroke(dp(1), tint)
        ring?.let {
            it.color = tint
            it.alpha = if (state == Phase.Ended) 0f else 1f
            it.visibility = View.VISIBLE
            updateRingMotion(it)
            it.invalidate()
        }
    }

    private fun refreshVisibleRingMotion() {
        motionAllowed = systemAllowsMotion()
        border?.takeIf { it.visibility == View.VISIBLE }?.let(::updateRingMotion)
    }

    private fun systemAllowsMotion(): Boolean =
        !power.isPowerSaveMode &&
            Settings.Global.getFloat(service.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

    private fun updateRingMotion(ring: Ring) {
        if (phase != Phase.Active || !hadAction || !motionAllowed) {
            cancelMotion()
            return
        }
        if (motion != null) return
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 3_200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { ring.waveProgress = it.animatedFraction }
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

    private fun attachRing(): Ring? {
        val view = Ring(service, dp(3).toFloat(), dp(16).toFloat())
        val lp = window(-1, -1, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        view.setOnApplyWindowInsetsListener { _, insets ->
            if (Build.VERSION.SDK_INT >= 31) {
                view.cornerRadius = insets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat()
            }
            val safe = insets.displayCutout?.safeInsetTop ?: 0
            @Suppress("DEPRECATION")
            val bars = if (Build.VERSION.SDK_INT >= 30) insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top else insets.stableInsetTop
            capsule?.let { pane ->
                val params = pane.layoutParams as WindowManager.LayoutParams
                val y = maxOf(safe, bars) + dp(8)
                if (params.y != y) { params.y = y; runCatching { wm.updateViewLayout(pane, params) } }
            }
            insets
        }
        return if (runCatching { wm.addView(view, lp) }.isSuccess) view.also { border = it } else null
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
            setOnClickListener { stop() }
            var downY = 0f
            setOnTouchListener { view, event ->
                if (!view.isClickable) return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> downY = event.rawY
                    MotionEvent.ACTION_UP -> if (downY - event.rawY >= dp(24)) view.performClick()
                    MotionEvent.ACTION_CANCEL -> downY = 0f
                }
                true
            }
        }
        val lp = window(-2, -2, WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL).apply { y = dp(36) }
        return if (runCatching { wm.addView(pane, lp) }.isSuccess) pane.also { capsule = it } else null
    }

    private fun cancelMotion() {
        motion?.cancel()
        motion = null
        border?.waveProgress = STATIC_BORDER
    }

    private fun detach() {
        cancelMotion()
        listOfNotNull(border, capsule).forEach { runCatching { wm.removeViewImmediate(it) } }
        border = null; capsule = null
    }

    suspend fun <T> withoutOverlay(block: suspend () -> T): T {
        var counted = false
        try {
            withContext(Dispatchers.Main.immediate) {
                val visible = capsule?.visibility == View.VISIBLE
                hidden++
                counted = true
                render()
                if (visible) { nextScreenFrame(); nextScreenFrame() }
            }
            return block()
        } finally {
            if (counted) withContext(NonCancellable + Dispatchers.Main.immediate) { hidden--; render() }
        }
    }

    fun close() {
        closed = true
        monitor.cancel()
        // A stop already requested by the user is allowed to finish on unbind.
        service.unregisterReceiver(screenEvents)
        service.contentResolver.unregisterContentObserver(motionSetting)
        detach()
    }

    private class Ring(context: Context, thickness: Float, private val fallbackRadius: Float) : View(context) {
        var color = 0
        var cornerRadius: Float? = null
            set(value) {
                if (field == value) return
                field = value
                geometryDirty = true
                invalidate()
            }
        var waveProgress = STATIC_BORDER
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        private val density = resources.displayMetrics.density
        private val inset = thickness / 2
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val outline = Path()
        private val outlineMeasure = PathMeasure()
        private val nearWave = Path()
        private val farWave = Path()
        private val x = FloatArray(MAX_SAMPLES)
        private val y = FloatArray(MAX_SAMPLES)
        private val normalX = FloatArray(MAX_SAMPLES)
        private val normalY = FloatArray(MAX_SAMPLES)
        private val phaseSin = FloatArray(MAX_SAMPLES)
        private val phaseCos = FloatArray(MAX_SAMPLES)
        private var sampleCount = 0
        private var geometryDirty = true

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            geometryDirty = true
        }

        private fun sampleOutline(radius: Float) {
            geometryDirty = false
            outline.rewind()
            outline.addRoundRect(inset, inset, width - inset, height - inset, radius, radius, Path.Direction.CW)
            outlineMeasure.setPath(outline, true)
            val perimeter = outlineMeasure.length
            sampleCount = (perimeter / (6f * density)).roundToInt().coerceIn(32, MAX_SAMPLES)
            val waveCount = (perimeter / (160f * density)).roundToInt().coerceIn(2, sampleCount / 8)
            val position = FloatArray(2)
            val tangent = FloatArray(2)
            for (i in 0 until sampleCount) {
                outlineMeasure.getPosTan(perimeter * i / sampleCount, position, tangent)
                x[i] = position[0]
                y[i] = position[1]
                // Rotate the clockwise tangent toward the inside of the outline.
                normalX[i] = -tangent[1]
                normalY[i] = tangent[0]
                val angle = FULL_TURN * waveCount * i / sampleCount
                phaseSin[i] = sin(angle)
                phaseCos[i] = cos(angle)
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (width <= 2 * inset || height <= 2 * inset) return
            val radius = cornerRadius ?: fallbackRadius
            val moving = waveProgress != STATIC_BORDER
            val angle = FULL_TURN * waveProgress
            val travelCos = if (moving) cos(angle) else 1f
            val breath = (1f - travelCos) / 2f
            line.color = color
            line.alpha = if (moving) (104f + 76f * breath).roundToInt() else 255
            line.strokeWidth = inset * 2
            canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, line)
            if (!moving) return

            if (geometryDirty) sampleOutline(radius)
            val travelSin = sin(angle)
            nearWave.rewind()
            farWave.rewind()
            for (i in 0 until sampleCount) {
                val crest = phaseSin[i] * travelCos - phaseCos[i] * travelSin
                val near = (3f + 1.3f * crest) * density
                val far = (7.5f - 1.7f * crest) * density
                val nearX = x[i] + normalX[i] * near
                val nearY = y[i] + normalY[i] * near
                val farX = x[i] + normalX[i] * far
                val farY = y[i] + normalY[i] * far
                if (i == 0) {
                    nearWave.moveTo(nearX, nearY)
                    farWave.moveTo(farX, farY)
                } else {
                    nearWave.lineTo(nearX, nearY)
                    farWave.lineTo(farX, farY)
                }
            }
            nearWave.close()
            farWave.close()
            line.strokeWidth = 1.4f * density
            line.alpha = (90f + 90f * breath).roundToInt()
            canvas.drawPath(nearWave, line)
            line.strokeWidth = density
            line.alpha = (24f + 52f * breath).roundToInt()
            canvas.drawPath(farWave, line)
        }

        companion object {
            private const val MAX_SAMPLES = 512
            private val FULL_TURN = (2 * PI).toFloat()
        }
    }
}
