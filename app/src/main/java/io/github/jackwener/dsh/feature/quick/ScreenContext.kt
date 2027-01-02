package io.github.jackwener.dsh.feature.quick

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.WindowInsets
import android.view.WindowManager
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.feature.conversation.ComposerState
import io.github.jackwener.dsh.feature.conversation.ImageAttachment
import io.github.jackwener.dsh.feature.conversation.addBitmap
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

internal enum class SourceState {
    UNCONFIRMED, EMPTY, FOCUSED_WINDOW, KEYBOARD, SYSTEM, APPLICATION, ACCESSIBILITY, OTHER, READY
}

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
                val ready = withTimeoutOrNull(900L) {
                    var previous = SourceState.UNCONFIRMED
                    while (true) {
                        lastState = foregroundApp(a11y, source, systemBars)
                        if (lastState == SourceState.READY && previous == SourceState.READY) break
                        previous = lastState
                        delay(48L)
                    }
                    true
                } == true
                if (!ready) {
                    failure = lastState.toFailure("before")
                    return@withoutOverlays
                }
                for (attempt in 0..1) {
                    val requestedAt = SystemClock.uptimeMillis()
                    val result = if (Build.VERSION.SDK_INT >= 34) a11y.captureWindow(source.windowId)
                        else a11y.captureDisplayWithOverlaysHidden()
                    bitmap = result.bitmap // Keep ownership if confirmation or overlay restoration is cancelled.
                    if (Build.VERSION.SDK_INT >= 34 && result.errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) {
                        failure = QuickCapture.Failure.PROTECTED
                        break
                    }
                    val state = foregroundApp(a11y, source, systemBars)
                    if (state != SourceState.READY) {
                        failure = state.toFailure("after")
                        break
                    }
                    if (attempt == 0 && result.errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        delay(360L)
                        val retryState = foregroundApp(a11y, source, systemBars)
                        if (retryState == SourceState.READY) continue
                        failure = retryState.toFailure("retry")
                        break
                    }
                    failure = when {
                        result.errorCode != null || bitmap == null || (result.uptimeMillis ?: 0L) < requestedAt -> QuickCapture.Failure.NO_FRAME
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

private fun SourceState.toFailure(stage: String): QuickCapture.Failure {
    Log.w("QuickCapture", "stage=$stage state=$this")
    return when (this) {
        SourceState.UNCONFIRMED -> QuickCapture.Failure.NO_SOURCE
        SourceState.READY -> QuickCapture.Failure.NO_FRAME
        else -> QuickCapture.Failure.OBSCURED
    }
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
    if (visible.isEmpty) return@readQuickWindows SourceState.EMPTY
    val singleWindow = Build.VERSION.SDK_INT >= 34 && topApp.isFocused
    for (window in windows) {
        if (window.layer <= topApp.layer) continue
        val region = Region().also(window::getRegionInScreen)
        val state = quickWindowState(visible, region, window.type, window.isFocused, systemBars,
            gestureHandleMax = if (Build.VERSION.SDK_INT >= 34) (24 * a11y.resources.displayMetrics.density).toInt() else 0,
            isolatedLayer = singleWindow && !window.isActive)
        if (state != SourceState.READY) return@readQuickWindows state
    }
    SourceState.READY
} ?: SourceState.UNCONFIRMED

internal fun quickWindowState(
    visible: Region,
    region: Region,
    type: Int,
    focused: Boolean,
    systemBars: List<Rect>,
    gestureHandleMax: Int = 0,
    isolatedLayer: Boolean = false,
): SourceState {
    if (focused) return SourceState.FOCUSED_WINDOW
    if (!Region(region).op(visible, Region.Op.INTERSECT)) return SourceState.READY
    // takeScreenshotOfWindow excludes passive layers. Still reject a covered app or a second app window.
    if (isolatedLayer && (type == AccessibilityWindowInfo.TYPE_SYSTEM ||
            type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY || type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) &&
        Region(visible).op(region, Region.Op.DIFFERENCE)) return SourceState.READY
    return when (type) {
        AccessibilityWindowInfo.TYPE_SYSTEM -> {
            // HyperOS reports a full-width bottom gesture strip even with zero navigation insets.
            // Only exempt this exact geometry when capturing a single app window (API 34+).
            if (gestureHandleMax > 0 && region.isRect) {
                val bar = region.bounds
                val app = visible.bounds
                if (bar.left == app.left && bar.right == app.right && bar.bottom == app.bottom &&
                    bar.height() in 1..gestureHandleMax) return SourceState.READY
            }
            val outsideBars = Region(region)
            for (bar in systemBars) outsideBars.op(bar, Region.Op.DIFFERENCE)
            if (outsideBars.isEmpty) SourceState.READY else SourceState.SYSTEM
        }
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> SourceState.KEYBOARD
        AccessibilityWindowInfo.TYPE_APPLICATION -> SourceState.APPLICATION
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> SourceState.ACCESSIBILITY
        else -> SourceState.OTHER
    }
}

@RequiresApi(30)
internal fun WindowManager.captureSystemBars(): List<Rect> {
    val inset = currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
    val bounds = currentWindowMetrics.bounds
    return buildList {
        if (inset.top > 0) add(Rect(bounds.left, bounds.top, bounds.right, bounds.top + inset.top))
        if (inset.bottom > 0) add(Rect(bounds.left, bounds.bottom - inset.bottom, bounds.right, bounds.bottom))
        if (inset.left > 0) add(Rect(bounds.left, bounds.top, bounds.left + inset.left, bounds.bottom))
        if (inset.right > 0) add(Rect(bounds.right - inset.right, bounds.top, bounds.right, bounds.bottom))
    }
}

@RequiresApi(30)
internal suspend fun captureScreenAttachment(
    a11y: DshAccessibilityService,
    source: DshAccessibilityService.QuickSource,
    systemBars: List<Rect>,
    reportFailure: (Int) -> Unit,
): ImageAttachment? {
    val image = when (val capture = captureBehindPanel(a11y, source, systemBars)) {
        is QuickCapture.Image -> capture.bitmap
        is QuickCapture.Failure -> {
            reportFailure(when (capture) {
                QuickCapture.Failure.NO_SOURCE -> R.string.quick_capture_no_source
                QuickCapture.Failure.OBSCURED -> R.string.quick_capture_obscured
                QuickCapture.Failure.PROTECTED -> R.string.quick_capture_protected
                QuickCapture.Failure.NO_FRAME -> R.string.quick_capture_failed
            })
            return null
        }
    }
    val converted = ComposerState()
    try { addBitmap(a11y.applicationContext, converted, image) }
    finally { if (converted.images.none { it.thumb === image }) image.recycle() }
    return converted.images.firstOrNull() ?: run {
        reportFailure(R.string.quick_capture_failed)
        return null
    }
}
