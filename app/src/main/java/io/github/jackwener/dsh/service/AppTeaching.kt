package io.github.jackwener.dsh.service

import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import androidx.annotation.MainThread
import io.github.jackwener.dsh.core.capability.LockState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@MainThread
object AppTeaching {
    private val session = TeachingSession()
    private val current = MutableStateFlow(session.state)
    val state: StateFlow<TeachingState> = current.asStateFlow()
    private var active: Capture? = null

    fun start(packageName: String, consent: Boolean): String? {
        if (!consent) return "请先同意本次示范"
        val service = DshAccessibilityService.instance ?: return "请先开启糖点的无障碍服务"
        if (packageName.isBlank() || packageName == service.packageName || packageName == "com.android.systemui" ||
            runCatching { service.packageManager.getLaunchIntentForPackage(packageName)?.component?.packageName }.getOrNull() != packageName
        ) return "请选择一个可打开的其他应用"
        if (service.operatingScreen()) return "请等手机操作结束再开始示范"
        session.start(packageName, consent, SystemClock.uptimeMillis())?.let { return it }
        return try {
            val capture = Capture(service)
            active = capture
            capture.show()
            publish()
            null
        } catch (_: Exception) {
            discard("无法显示示范控制条，请稍后重试")
            session.state.message
        }
    }

    fun pause() {
        session.pause()
        publish()
    }

    fun resume() {
        val capture = active ?: return
        if (session.state.phase != TeachingPhase.Paused) return
        session.resume(session.inTarget(capture.focusedWindow()), SystemClock.uptimeMillis())
        publish()
    }

    fun stop() {
        session.checkTime(SystemClock.uptimeMillis())
        session.stop()
        publish()
    }

    fun cancel() = discard("")

    private fun discard(message: String) {
        session.cancel(message)
        publish()
    }

    private fun publish() {
        val next = session.state
        if (!next.active) {
            val capture = active
            active = null
            capture?.close()
        } else if (next != current.value) active?.overlay?.render(next)
        current.value = next
    }

    internal fun disconnect(service: DshAccessibilityService) {
        if (active?.service === service) discard("无障碍服务已中断，示范已取消")
    }

    internal fun onEvent(service: DshAccessibilityService, event: AccessibilityEvent) {
        val capture = active ?: return
        if (capture.service !== service || !capture.overlay.visible) return
        if (Build.VERSION.SDK_INT >= 33 && event.displayId != Display.DEFAULT_DISPLAY) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                val owner = event.packageName.takeIf { event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED }
                if (session.state.phase == TeachingPhase.Waiting && !session.state.packageName.contentEquals(owner)) return
                session.windowChanged(event.windowId, capture.focusedWindow(), owner, SystemClock.uptimeMillis())
                publish()
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                if (session.state.phase != TeachingPhase.Recording || !session.state.packageName.contentEquals(event.packageName)) return
                if (event.action != 0 || !event.isEnabled || !capture.readyFor(event.windowId)) return
                val hadMisses = session.state.missedAfter.isNotEmpty()
                session.click(event.packageName, event.eventTime, SystemClock.uptimeMillis()) {
                    runCatching { readEntry(event) }.getOrNull()
                }
                publish()
                if (!hadMisses && session.state.missedAfter.isNotEmpty()) {
                    Toast.makeText(service, "有点击未识别，结束示范后请核对步骤", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun readEntry(event: AccessibilityEvent): String? {
        if (event.isPassword || (Build.VERSION.SDK_INT >= 34 && event.isAccessibilityDataSensitive)) return null
        val node = (if (Build.VERSION.SDK_INT >= 33) event.getSource(0) else event.source) ?: return null
        try {
            if (node.windowId != event.windowId || !session.state.packageName.contentEquals(node.packageName) ||
                !node.isVisibleToUser || !node.isEnabled || !node.isClickable || node.isCheckable || node.isLongClickable ||
                node.isEditable || node.isPassword || node.isTextEntryKey || node.inputType != 0 ||
                node.className?.endsWith("EditText") != false ||
                (Build.VERSION.SDK_INT >= 33 && node.isTextSelectable) || (Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive)
            ) return null
            return TeachingSteps.click(node.text, node.contentDescription)
        } finally {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) node.recycle()
        }
    }

    private fun DshAccessibilityService.operatingScreen() = controlHub.liveCalls.value.values.any {
        it.acts && it.tool.startsWith("screen_")
    }

    private class Capture(val service: DshAccessibilityService) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val lock = LockState(service)
        val overlay = TeachingOverlay(service) {
            if (active === this) discard("控制条已关闭，示范已取消")
        }

        fun show() {
            overlay.show(session.state)
            scope.launch {
                service.controlHub.liveCalls.collect { calls ->
                    if (calls.values.any { it.acts && it.tool.startsWith("screen_") }) discard("手机操作已开始，示范已取消")
                }
            }
            scope.launch {
                while (isActive) {
                    delay(500)
                    if (!overlay.visible || lock.isLocked) {
                        discard("当前无法安全示范，已清空本次记录")
                        return@launch
                    }
                    val now = SystemClock.uptimeMillis()
                    session.checkTime(now)
                    if (session.state.active && session.state.phase != TeachingPhase.Waiting) session.checkFocus(focusedWindow(), now)
                    publish()
                }
            }
        }

        fun focusedWindow(): Int? = runCatching {
            service.windows.singleOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
                ?.id?.takeIf { it >= 0 }
        }.getOrNull()

        fun readyFor(windowId: Int) = session.inTarget(windowId) && focusedWindow() == windowId &&
            !lock.isLocked && !service.operatingScreen()

        fun close() {
            scope.cancel()
            overlay.close()
        }
    }
}
