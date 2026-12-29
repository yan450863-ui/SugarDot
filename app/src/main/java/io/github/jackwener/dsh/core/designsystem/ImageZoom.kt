package io.github.jackwener.dsh.core.designsystem

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import kotlin.math.min

/** Keep the fitted image in view after pinching, panning, and changing the viewport size. */
internal data class ImageZoom(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    fun transform(pivot: Offset, pan: Offset, zoom: Float, viewport: IntSize, aspectRatio: Float): ImageZoom {
        val next = (scale * zoom).coerceIn(1f, 6f)
        val anchor = pivot - Offset(viewport.width / 2f, viewport.height / 2f)
        return ImageZoom(next, anchor + (offset - anchor) * (next / scale) + pan).clamp(viewport, aspectRatio)
    }

    // Fit is centered before graphicsLayer applies its scale and translation.
    fun inMargin(point: Offset, viewport: IntSize, aspectRatio: Float): Boolean {
        if (viewport.width <= 0 || viewport.height <= 0 || !aspectRatio.isFinite() || aspectRatio <= 0f) return false
        val dx = kotlin.math.abs(point.x - viewport.width / 2f - offset.x)
        val dy = kotlin.math.abs(point.y - viewport.height / 2f - offset.y)
        val width = min(viewport.width.toFloat(), viewport.height * aspectRatio) * scale
        // Allow for pixel rounding at the edge of ContentScale.Fit.
        return dx > width / 2f + 1f || dy > width / (2f * aspectRatio) + 1f
    }

    fun clamp(viewport: IntSize, aspectRatio: Float): ImageZoom {
        val ratio = aspectRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
        val width = min(viewport.width.toFloat(), viewport.height * ratio)
        val height = width / ratio
        val x = ((width * scale - viewport.width) / 2f).coerceAtLeast(0f)
        val y = ((height * scale - viewport.height) / 2f).coerceAtLeast(0f)
        return copy(offset = Offset(offset.x.coerceIn(-x, x), offset.y.coerceIn(-y, y)))
    }
}

@Composable
internal fun Modifier.imageZoom(identity: Any, aspectRatio: Float, onMarginTap: (() -> Unit)? = null): Modifier {
    val dismiss by rememberUpdatedState(onMarginTap)
    var zoom by remember(identity) { mutableStateOf(ImageZoom()) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    return this.clipToBounds().onSizeChanged {
        viewport = it
        zoom = zoom.clamp(it, aspectRatio)
    }.pointerInput(identity, aspectRatio) {
        detectTapGestures(onTap = { point ->
            if (zoom.inMargin(point, viewport, aspectRatio)) dismiss?.invoke()
        }, onDoubleTap = { pivot ->
            zoom = if (zoom.scale > 1.01f) ImageZoom()
                else zoom.transform(pivot, Offset.Zero, 2.5f, viewport, aspectRatio)
        })
    }.pointerInput(identity, aspectRatio) {
        detectTransformGestures { pivot, pan, factor, _ ->
            zoom = zoom.transform(pivot, pan, factor, viewport, aspectRatio)
        }
    }.graphicsLayer {
        scaleX = zoom.scale
        scaleY = zoom.scale
        translationX = zoom.offset.x
        translationY = zoom.offset.y
    }
}
