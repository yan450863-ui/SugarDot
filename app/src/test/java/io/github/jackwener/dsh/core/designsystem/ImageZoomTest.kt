package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class ImageZoomTest {
    private val viewport = IntSize(360, 600)

    @Test fun onlyMarginsCloseTheViewer() {
        val fit = ImageZoom()
        assertEquals(true, fit.inMargin(Offset(180f, 50f), viewport, 2f))
        assertEquals(true, fit.inMargin(Offset(180f, 590f), viewport, 2f))
        assertEquals(false, fit.inMargin(Offset(100f, 210f), viewport, 2f))
        assertEquals(true, fit.inMargin(Offset(12f, 300f), viewport, .4f))
        assertEquals(false, fit.inMargin(Offset(180f, 300f), viewport, .4f))
        assertEquals(false, fit.inMargin(Offset.Zero, viewport, 0f))
        assertEquals(false, fit.inMargin(Offset.Zero, IntSize.Zero, 1f))
        val zoom = fit.transform(Offset(40f, 50f), Offset.Zero, 2f, viewport, 2f)
        assertEquals(false, zoom.inMargin(Offset(180f, 160f), viewport, 2f))
        assertEquals(true, zoom.inMargin(Offset(180f, 60f), viewport, 2f))
        assertEquals(false, ImageZoom(4f).inMargin(Offset.Zero, viewport, 2f))
    }

    @Test fun pinchPreservesThePointUnderTheFingers() {
        val result = ImageZoom().transform(Offset(210f, 340f), Offset.Zero, 2f, viewport, .6f)
        assertEquals(2f, result.scale, .0001f)
        assertEquals(Offset(-30f, -40f), result.offset)
    }

    @Test fun panningCannotLoseTheImageInTheBlankMargins() {
        val result = ImageZoom(2f, Offset(10_000f, -10_000f)).clamp(viewport, 2f)
        assertEquals(180f, result.offset.x, .0001f)
        assertEquals(0f, result.offset.y, .0001f)
    }

    @Test fun pinchingBackToFitResetsThePan() {
        val result = ImageZoom(3f, Offset(100f, 200f))
            .transform(Offset.Zero, Offset(10f, 10f), .1f, viewport, .6f)
        assertEquals(1f, result.scale, .0001f)
        assertEquals(0f, result.offset.x, .0001f)
        assertEquals(0f, result.offset.y, .0001f)
    }

    @Test fun resizingAndExtremeZoomStayWithinBounds() {
        val result = ImageZoom().transform(Offset.Zero, Offset.Zero, 100f, viewport, .6f)
        assertEquals(6f, result.scale, .0001f)
        val reset = result.clamp(IntSize.Zero, .6f)
        assertEquals(Offset.Zero, reset.offset)
    }
}
