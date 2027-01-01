package io.github.jackwener.dsh.core.privacy

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import io.github.jackwener.dsh.core.capability.OcrLine
import io.github.jackwener.dsh.core.capability.OcrElement
import io.github.jackwener.dsh.core.capability.ScreenOcr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrivacyMaskRendererTest {
    @Test
    fun wrappedFieldsUseSeparateBoxesAndKeepLabels() {
        fun boxes(top: String, bottom: String, y: Int = 24): List<Rect> {
            val lines = listOf(top, bottom).mapIndexed { i, text ->
                OcrLine(text, 0, y * i, Rect(0, y * i, text.length * 10, y * i + 20))
            }
            return PrivacyMaskRenderer.areas(lines, listOf(emptyList(), emptyList()))
        }
        assertEquals(listOf(Rect(30, 0, 110, 20), Rect(0, 24, 40, 44)), boxes("电话：138 0013", "8000 备注"))
        assertEquals(listOf(Rect(0, 24, 60, 44)), boxes("验证码：", "481293，勿转发"))
        assertEquals(listOf(Rect(30, 0, 70, 20), Rect(0, 24, 110, 44)), boxes("邮箱：abc@", "example.org 备注"))
        assertTrue(boxes("订单号：1380013", "8000").isEmpty())
        assertTrue(boxes("1380013", "8000").isEmpty())
        assertTrue(boxes("电话：1380013", "8000", 100).isEmpty())
    }

    @Test
    fun keepsNamesAndOrdinaryNumbersVisible() {
        for (line in listOf(
            "收件人：赵明月，姓名：欧阳娜娜，我叫林小雨。周三下午三点见", "数量：482913，价格：12000元，版本 4.2.1",
            "订单号：4111111111111111", "编号：11010519491231002X", "6222021234567890123", "110105194912310021",
            "13800138000元", "数量：13800138000", "3.13800138000", "4111 1111 1111 1112",
            "￥13800138000", """{"count":13800138000}""", """{"订单号":"4111111111111111"}""",
        )) assertTrue(line, ScreenOcr.sensitiveSpans(line).isEmpty())
    }

    @Test
    fun fakePersonalDataMatchesOnDeviceRules() {
        val bounds = Rect(4, 4, 30, 12)
        val fakeLines = listOf(
            OcrLine("13800138000", 17, 8, bounds),
            OcrLine("test.user@example.test", 17, 20, bounds),
            OcrLine("11010519491231002X", 17, 32, bounds),
            OcrLine("4111111111111111", 17, 44, bounds),
            OcrLine("普通测试内容", 17, 56, bounds),
        )

        assertEquals(fakeLines.take(4), ScreenOcr.sensitive(fakeLines))
    }

    @Test
    fun verificationCodeRuleMasksDigitsAndPreservesTheLabel() {
        val line = "验证码：482913"
        val digits = line.indexOf("482913")
        assertEquals(listOf(digits until line.length), ScreenOcr.sensitiveSpans(line))
        assertTrue(ScreenOcr.sensitiveSpans("订单编号：482913").isEmpty())
        assertEquals(listOf(4..10), ScreenOcr.sensitiveSpans("校验码：482 913，五分钟内有效"))
    }

    @Test
    fun groupedOrderIdDoesNotHideTheFollowingPhone() {
        val text = "订单号是 138-0013-8000，电话：138 0013 8000"
        assertEquals(listOf("138 0013 8000"), ScreenOcr.sensitiveSpans(text).map { text.substring(it) })
        assertTrue(ScreenOcr.sensitiveSpans("order_id=13800138000").isEmpty())
        assertTrue(ScreenOcr.sensitiveSpans("userId: 138 0013 8000").isEmpty())
    }

    @Test
    fun multipleValuesKeepSurroundingTextAndTheGapBetweenFields() {
        val text = "电话：138 0000 1234  Email test@example.org  备注 OK"
        val line = OcrLine(text, 0, 0, Rect(0, 0, text.length * 10, 20))
        val spans = ScreenOcr.sensitiveSpans(text)
        assertEquals(listOf("138 0000 1234", "test@example.org"), spans.map { text.substring(it) })
        val boxes = spans.flatMap { line.redactionRects(it.first, it.last + 1) }
        assertEquals(2, boxes.size)
        assertEquals(30, boxes[0].left)
        assertTrue(boxes[0].right + 40 < boxes[1].left)
        assertEquals(text.indexOf("  备注") * 10, boxes[1].right)
    }

    @Test
    fun missingWordBoxStillCoversTheLastFourDigits() {
        val text = "电话：138 0000 1234 备注"
        val line = OcrLine(text, 0, 0, Rect(0, 0, 245, 20), listOf(
            OcrElement("电话：", Rect(0, 0, 45, 20)),
            OcrElement("138", Rect(50, 0, 80, 20)),
            OcrElement("0000", Rect(90, 0, 130, 20)),
            OcrElement("备注", Rect(190, 0, 245, 20)),
        ))
        val span = ScreenOcr.sensitiveSpans(text).single()
        assertEquals(listOf(Rect(50, 0, 180, 20)), line.redactionRects(span.first, span.last + 1))
    }

    @Test
    fun rendererCoversFakeIdentityTextWithFineBlackAndWhiteCells() {
        val source = Bitmap.createBitmap(240, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.GRAY)
            setPixel(30, 8, Color.BLACK)
            for (y in 12..24) {
                for (x in 8..208) {
                    if ((x + y) % 5 != 0) setPixel(x, y, Color.BLACK)
                }
            }
        }
        val masked = PrivacyMaskRenderer.render(source, listOf(Rect(0, 4, 240, 30)), cellSize = 4)

        assertEquals(Color.BLACK, source.getPixel(30, 8))
        assertEquals(Color.GRAY, source.getPixel(0, 0))
        // The 26px high line expands by 3px on each side and clips to the bitmap.
        for (y in 0 until masked.height) {
            for (x in 0 until masked.width) {
                val expected = when {
                    y !in 1..32 -> Color.GRAY
                    (x / 4 + (y - 1) / 4) % 2 == 0 -> Color.BLACK
                    else -> Color.WHITE
                }
                assertEquals("pixel ($x, $y)", expected, masked.getPixel(x, y))
            }
        }
    }

    @Test
    fun imageMaskKeepsPhoneLabelAndCoversOnlyNumberWithSmallMargin() {
        val source = Bitmap.createBitmap(300, 56, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val line = OcrLine(
            text = "电话：13800138000",
            x = 0,
            y = 24,
            bounds = Rect(10, 14, 265, 36),
            elements = listOf(
                OcrElement("电话：", Rect(10, 14, 86, 36)),
                OcrElement("13800138000", Rect(94, 14, 265, 36)),
            ),
        )
        val span = ScreenOcr.sensitiveSpans(line.text).single()
        val rects = line.redactionRects(span.first, span.last + 1)
        val masked = PrivacyMaskRenderer.render(source, rects, cellSize = 4)

        assertEquals(1, rects.size)
        assertEquals(Color.WHITE, masked.getPixel(30, 24)) // label survives
        assertEquals(Color.WHITE, masked.getPixel(90, 24)) // the gap survives
        assertTrue((106..252).any { masked.getPixel(it, 24) != Color.WHITE }) // phone is covered
        assertEquals(Color.WHITE, masked.getPixel(277, 24)) // trailing margin stays small
    }
}
