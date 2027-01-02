package io.github.jackwener.dsh.service

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "mdpi")
class DiveLiveTest {
    @Test fun drawsAroundTheControlWithoutFillingOrCapturingIt() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val guide = DiveMark(context, "s", 42, "circle", Rect(30, 140, 130, 180))
        assertFalse(guide.nearTop)
        assertTrue(DiveMark(context, "s", 42, "arrow", Rect(10, 30, 40, 56)).nearTop)
        val bitmap = Bitmap.createBitmap(320, 640, Bitmap.Config.ARGB_8888)
        guide.layout(0, 0, 320, 640)
        guide.draw(Canvas(bitmap))
        assertFalse(guide.isClickable)
        assertEquals(Color.TRANSPARENT, bitmap.getPixel(80, 160))
        assertTrue((131..150).any { Color.alpha(bitmap.getPixel(it, 160)) > 0 })
        assertTrue((110..139).any { Color.alpha(bitmap.getPixel(80, it)) > 0 })
        assertEquals(Color.TRANSPARENT, bitmap.getPixel(240, 320))
    }

    @Test fun onlyStandaloneStopCommandsAreHandledLocally() {
        assertTrue(diveStopCommand("急停！"))
        assertTrue(diveStopCommand("Stop."))
        assertFalse(diveStopCommand("把停止按钮圈出来"))
        assertFalse(diveStopCommand("不用停，继续"))
    }
}
