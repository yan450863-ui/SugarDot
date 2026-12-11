package io.github.jackwener.dsh.feature.sessiondetails

import android.app.Application
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SvgPreviewRendererTest {
    @Test fun workspaceFixtureRendersTheRightAspectRatioAndGreenPixels() {
        val image = renderSvgPreview("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 120"><rect width="200" height="120" fill="#1c7b43"/><text x="28" y="64" fill="white" font-size="24">Workspace</text></svg>""")
        try {
            assertEquals(200f / 120f, image.width.toFloat() / image.height, 0.01f)
            assertEquals(Color.rgb(28, 123, 67), image.getPixel(image.width / 4, image.height / 4))
            assertTrue((image.height / 3..image.height * 2 / 3).any { y ->
                (image.width / 10..image.width * 8 / 10).any { x -> image.getPixel(x, y) == Color.WHITE }
            })
        } finally {
            image.recycle()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun hiddenElementsReportNoVisibleContent() {
        renderSvgPreview("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 40 40"><rect width="40" height="40" display="none"/></svg>""")
    }
}
