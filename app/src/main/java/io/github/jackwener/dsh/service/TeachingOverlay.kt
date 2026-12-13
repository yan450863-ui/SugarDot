package io.github.jackwener.dsh.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

internal class TeachingOverlay(private val service: DshAccessibilityService, private val onLost: () -> Unit) {
    private val windows = service.getSystemService(WindowManager::class.java)
    private val row = LinearLayout(service).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(3), dp(4), dp(3))
        background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(0xFF20232A.toInt())
        }
    }
    private val status = TextView(service).apply {
        setTextColor(Color.WHITE)
        textSize = 14f
        gravity = Gravity.CENTER
    }
    private val pause = button("暂停") {
        if (AppTeaching.state.value.phase == TeachingPhase.Paused) AppTeaching.resume() else AppTeaching.pause()
    }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onLost()
    }
    private var closed = false
    val visible: Boolean get() = row.isShown && row.windowVisibility == View.VISIBLE && row.width > 0 && row.height > 0

    private fun dp(value: Int) = (value * service.resources.displayMetrics.density + 0.5f).toInt()

    private fun button(label: String, action: () -> Unit) = Button(service, null, android.R.attr.borderlessButtonStyle).apply {
        text = label
        textSize = 14f
        minWidth = dp(52)
        minHeight = dp(48)
        setPadding(dp(6), 0, dp(6), 0)
        setTextColor(Color.WHITE)
        setOnClickListener { if (!closed) action() }
    }

    fun show(state: TeachingState) {
        row.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(pause)
        row.addView(button("停止", AppTeaching::stop).apply {
            setTextColor(0xFF20232A.toInt())
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.WHITE)
            }
        })
        row.addView(button("取消", AppTeaching::cancel))
        render(state)
        row.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) { if (!closed) onLost() }
        })
        ContextCompat.registerReceiver(service, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        val params = WindowManager.LayoutParams(
            minOf(dp(334), service.resources.displayMetrics.widthPixels - dp(12)), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(8)
        }
        status.minHeight = dp(48)
        status.setOnClickListener {
            if (!closed) {
                val edge = if (params.gravity and Gravity.TOP == Gravity.TOP) Gravity.BOTTOM else Gravity.TOP
                params.gravity = edge or Gravity.CENTER_HORIZONTAL
                runCatching { windows.updateViewLayout(row, params) }.onFailure { onLost() }
            }
        }
        windows.addView(row, params)
    }

    fun render(state: TeachingState) {
        status.text = when (state.phase) {
            TeachingPhase.Waiting -> "示范 · 等待切换"
            TeachingPhase.Paused -> "已暂停 · ${state.stepCount} 步"
            else -> "示范中 · ${state.stepCount} 步"
        }
        status.contentDescription = "${status.text}，点击切换控制条位置"
        pause.visibility = if (state.phase == TeachingPhase.Waiting) View.GONE else View.VISIBLE
        pause.text = if (state.phase == TeachingPhase.Paused) "继续" else "暂停"
    }

    fun close() {
        closed = true
        runCatching { service.unregisterReceiver(screenOff) }
        runCatching { windows.removeViewImmediate(row) }
    }
}
