package io.github.jackwener.dsh.feature.quick

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.os.SystemClock
import android.view.Choreographer
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import io.github.jackwener.dsh.service.DshAccessibilityService
import io.github.jackwener.dsh.service.FloatingBallService
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal suspend fun nextScreenFrame(): Unit = suspendCancellableCoroutine { continuation ->
    val choreographer = Choreographer.getInstance()
    val callback = Choreographer.FrameCallback { if (continuation.isActive) continuation.resume(Unit) }
    choreographer.postFrameCallback(callback)
    continuation.invokeOnCancellation { choreographer.removeFrameCallback(callback) }
}

internal sealed interface QuickCapture {
    data class Image(val bitmap: Bitmap) : QuickCapture
    enum class Failure : QuickCapture { NO_SOURCE, OBSCURED, PROTECTED, NO_FRAME }
}

private enum class SourceState { UNCONFIRMED, OBSCURED, READY }

/** Give foreground recovery a shorter deadline within the overall capture budget. */
@RequiresApi(Build.VERSION_CODES.R)
internal suspend fun captureBehindPanel(
    a11y: DshAccessibilityService,
    source: DshAccessibilityService.QuickSource,
    systemBars: List<Rect>,
): QuickCapture {
    var lastState = SourceState.UNCONFIRMED
    var failure: QuickCapture.Failure? = null
    var bitmap: Bitmap? = null
    var completed = false
    try {
        completed = withTimeoutOrNull(1_600L) {
            FloatingBallService.withoutOverlays {
                val ready = withTimeoutOrNull(700L) {
                    var previous = SourceState.UNCONFIRMED
                    while (true) {
                        lastState = foregroundApp(a11y, source, systemBars)
                        // Android 14+ captures the window itself. Older versions capture the display
                        // and still wait for two observations so the task transition can settle.
                        if (lastState == SourceState.READY && (Build.VERSION.SDK_INT >= 34 || previous == SourceState.READY)) break
                        previous = lastState
                        delay(48L)
                    }
                    true
                } == true
                if (!ready) {
                    failure = lastState.toFailure()
                    return@withoutOverlays
                }
                for (attempt in 0..1) {
                    val requestedAt = SystemClock.uptimeMillis()
                    val result = if (Build.VERSION.SDK_INT >= 34) a11y.captureWindow(source.windowId)
                        else a11y.captureDisplayWithOverlaysHidden()
                    bitmap = result.bitmap // Keep ownership if confirmation or overlay restoration is cancelled.
                    val state = foregroundApp(a11y, source, systemBars)
                    if (state != SourceState.READY) {
                        failure = state.toFailure()
                        break
                    }
                    if (attempt == 0 && result.errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        delay(360L)
                        val retryState = foregroundApp(a11y, source, systemBars)
                        if (retryState == SourceState.READY) continue
                        failure = retryState.toFailure()
                        break
                    }
                    failure = when {
                        Build.VERSION.SDK_INT >= 34 && result.errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                            QuickCapture.Failure.PROTECTED
                        bitmap == null || (result.uptimeMillis ?: 0L) < requestedAt -> QuickCapture.Failure.NO_FRAME
                        else -> null
                    }
                    break
                }
            }
            true
        } == true
        if (!completed) return QuickCapture.Failure.NO_FRAME
        return failure ?: bitmap?.let { QuickCapture.Image(it) } ?: QuickCapture.Failure.NO_FRAME
    } finally {
        if (!completed || failure != null) bitmap?.recycle()
    }
}

private fun SourceState.toFailure() = when (this) {
    SourceState.UNCONFIRMED -> QuickCapture.Failure.NO_SOURCE
    SourceState.OBSCURED -> QuickCapture.Failure.OBSCURED
    SourceState.READY -> QuickCapture.Failure.NO_FRAME
}

@RequiresApi(Build.VERSION_CODES.R)
private suspend fun foregroundApp(
    a11y: DshAccessibilityService,
    source: DshAccessibilityService.QuickSource,
    systemBars: List<Rect>,
): SourceState = a11y.readQuickWindows { windows ->
    val topApp = a11y.quickForegroundWindow(windows)
        ?.takeIf { it.id == source.windowId }
        ?: return@readQuickWindows SourceState.UNCONFIRMED
    if (a11y.quickSourceOf(topApp) != source) return@readQuickWindows SourceState.UNCONFIRMED
    val visible = Region().also(topApp::getRegionInScreen)
    if (visible.isEmpty) return@readQuickWindows SourceState.OBSCURED
    val covered = windows.any { window ->
        if (window.layer <= topApp.layer) return@any false
        val region = Region().also(window::getRegionInScreen)
        if (window.type == AccessibilityWindowInfo.TYPE_SYSTEM && !window.isFocused &&
            !region.isEmpty && systemBars.any { it.contains(region.bounds) }) return@any false
        window.isFocused || region.op(visible, Region.Op.INTERSECT)
    }
    if (covered) SourceState.OBSCURED else SourceState.READY
} ?: SourceState.UNCONFIRMED
