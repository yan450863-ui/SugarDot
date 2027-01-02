package io.github.jackwener.dsh.service

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "mdpi")
class DiveLiveTest {
    @Test fun shortPauseCombinesFinalResultsAndKeepsListening() {
        val clock = shadowOf(Looper.getMainLooper())
        val sent = mutableListOf<String>()
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        val voice = DiveUtterance(scope) { sent += it }
        voice.finish("帮我打开")
        clock.idleFor(Duration.ofMillis(350))
        voice.begin()
        clock.idleFor(Duration.ofSeconds(1))
        voice.partial("社")
        voice.partial("设置")
        assertEquals("帮我打开设置", voice.preview)
        assertTrue(sent.isEmpty())
        voice.finish("设置")
        clock.idleFor(Duration.ofMillis(500))
        assertEquals(listOf("帮我打开设置"), sent)
        assertEquals("", voice.preview)
        voice.finish("然后呢")
        clock.idleFor(Duration.ofSeconds(1))
        assertEquals(listOf("帮我打开设置", "然后呢"), sent)
        scope.cancel()
    }

    @Test fun noSendForInterimSpeechFailedContinuationOrExit() {
        val clock = shadowOf(Looper.getMainLooper())
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        val voice = DiveUtterance(scope) { fail("Unexpected send: $it") }
        voice.finish("帮我删除")
        voice.partial("不")
        clock.idleFor(Duration.ofSeconds(2))
        voice.finish("")
        assertEquals("", voice.preview)
        voice.finish("打开设置")
        scope.cancel()
        clock.idleFor(Duration.ofSeconds(1))
    }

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

    @Test fun aPauseOrCorrectionIsPartOfTheConversation() {
        val clock = shadowOf(Looper.getMainLooper())
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        val sent = mutableListOf<String>()
        val voice = DiveUtterance(scope) { sent += it }
        voice.finish("等一下")
        clock.idleFor(Duration.ofMillis(300))
        voice.finish("我是说上一张图")
        clock.idleFor(Duration.ofSeconds(1))
        voice.finish("停止")
        clock.idleFor(Duration.ofSeconds(1))
        assertEquals(listOf("等一下我是说上一张图", "停止"), sent)
        scope.cancel()
    }
}
