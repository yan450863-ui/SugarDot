package io.github.jackwener.dsh.core.privacy

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import io.github.jackwener.dsh.core.capability.OcrLine
import io.github.jackwener.dsh.core.capability.ScreenOcr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PrivacyMaskRendererTest {
    @Test
    fun fakePersonalDataMatchesOnDeviceRules() {
        val bounds = Rect(4, 4, 30, 12)
        val fakeLines = listOf(
            OcrLine("13800138000", 17, 8, bounds),
            OcrLine("test.user@example.test", 17, 20, bounds),
            OcrLine("11010519491231002X", 17, 32, bounds),
            OcrLine("6222021234567890123", 17, 44, bounds),
            OcrLine("普通测试内容", 17, 56, bounds),
        )

        assertEquals(fakeLines.take(4), ScreenOcr.sensitive(fakeLines))
    }

    @Test
    fun rendererCoversFakeIdentityTextWithFineBlackAndWhiteCells() {
        val source = Bitmap.createBitmap(240, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            setPixel(30, 8, Color.BLACK)
            for (y in 12..24) {
                for (x in 8..208) {
                    if ((x + y) % 5 != 0) setPixel(x, y, Color.BLACK)
                }
            }
        }
        val masked = PrivacyMaskRenderer.render(source, listOf(Rect(0, 4, 240, 30)), cellSize = 4)

        assertEquals(Color.BLACK, source.getPixel(30, 18))
        assertEquals(Color.WHITE, source.getPixel(0, 0))
        assertEquals(Color.BLACK, masked.getPixel(2, 8))
        assertEquals(Color.WHITE, masked.getPixel(6, 8))
        assertEquals(Color.WHITE, masked.getPixel(0, 47))
        assertEquals(Color.BLACK, source.getPixel(30, 8))
        assertEquals(Color.WHITE, masked.getPixel(30, 8))
        assertTrue((0 until masked.height).all { y ->
            (0 until masked.width).all { x ->
                if (y in 0..35) masked.getPixel(x, y) == Color.BLACK || masked.getPixel(x, y) == Color.WHITE
                else masked.getPixel(x, y) == Color.WHITE
            }
        })
    }
}
