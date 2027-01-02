package io.github.jackwener.dsh.service

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnStatus
import io.github.jackwener.dsh.core.session.Usage
import io.github.jackwener.dsh.core.session.UserMsg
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
        assertTrue(voice.inProgress)
        clock.idleFor(Duration.ofSeconds(1))
        voice.partial("社")
        voice.partial("设置")
        assertEquals("帮我打开设置", voice.preview)
        assertTrue(sent.isEmpty())
        voice.finish("设置")
        clock.idleFor(Duration.ofMillis(500))
        assertEquals(listOf("帮我打开设置"), sent)
        assertFalse(voice.inProgress)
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

    @Test fun onlyStandaloneCommandsControlDiveAndPlaybackNeverBecomesAPrompt() {
        assertEquals(DiveAction.Stop, diveAction("急停！", true))
        assertEquals(DiveAction.Stop, diveAction("Stop.", false))
        assertEquals(DiveAction.Exit, diveAction("结束 Dive。", false))
        assertEquals(DiveAction.Exit, diveAction("退出dive", true))
        assertEquals(DiveAction.Interrupt, diveAction("等一下", true))
        assertEquals(DiveAction.Ignore, diveAction("请打开设置", true))
        assertEquals(DiveAction.Send, diveAction("把停止按钮圈出来", false))
        assertEquals(DiveAction.Send, diveAction("不用停，继续", false))
    }

    @Test fun speaksOnlyNewCompletedDiveReplies() {
        val user = UserMsg(12, 1000, "[SugarDive · 主屏] 帮我看一下", 0, 0)
        val answer = Turn("t11", 1, user, emptyList(), 1000, 1200, TurnStatus.Completed, null, Usage())
        assertEquals(12L, answer.diveAnswerSeq(11))
        assertNull(answer.diveAnswerSeq(12))
        assertNull(answer.copy(status = TurnStatus.Stopped).diveAnswerSeq(11))
        assertNull(answer.copy(user = user.copy(text = "普通消息")).diveAnswerSeq(11))
    }
}
