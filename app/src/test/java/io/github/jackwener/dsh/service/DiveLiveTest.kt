package io.github.jackwener.dsh.service

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.capability.DiveMode
import io.github.jackwener.dsh.core.capability.Frame
import io.github.jackwener.dsh.core.capability.LockState
import io.github.jackwener.dsh.core.capability.UiElement
import io.github.jackwener.dsh.core.capability.tools.changedSince
import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.session.AssistantReplyPreview
import io.github.jackwener.dsh.core.session.LoggedEvent
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.SteerMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "mdpi")
class DiveLiveTest {
    @Test fun followUsesPageContentAndIgnoresStatusBarUpdates() {
        val control = UiElement("Button", "设置", null, null, 64, 120)
        val before = Frame(1, "app", listOf(control), listOf("e1"), 42)
        fun page(vararg elements: UiElement) = ScreenSnapshot(0, "app", elements.toList(), emptyList(), 42)
        assertFalse(page(control, control.copy(text = "12:01", system = true)).changedSince(before))
        assertTrue(page(control.copy(text = "隐私")).changedSince(before))
        assertTrue(page(control.copy(y = 400)).changedSince(before))
    }

    @Test fun speakingInterruptsOnlyPhoneWorkAndDoesNotReplayIt() {
        val mode = DiveMode("here")
        DiveMode.active.value = mode
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        val sent = mutableListOf<String>()
        val voice = DiveUtterance(scope, mode::pause) { sent += it }
        fun action(name: String) = Job().also { mode.track(name, it) }
        try {
            assertNull(DiveMode.current("elsewhere"))
            val oldTap = action("screen_tap")
            val reading = action("screen_read")
            val file = action("file_write")
            voice.begin()
            assertTrue(oldTap.isCancelled)
            assertTrue(reading.isActive && file.isActive)
            voice.finish("等一下，")
            val clock = shadowOf(Looper.getMainLooper())
            clock.idleFor(Duration.ofMillis(750))
            assertTrue(sent.isEmpty())
            voice.finish("我说的是上一张")
            clock.idleFor(Duration.ofMillis(500))
            assertEquals(listOf("等一下，我说的是上一张"), sent)
            assertTrue(action("app_launch").isCancelled)
            mode.resume()
            val newTap = action("screen_tap")
            val wait = action("screen_wait")
            mode.leave()
            assertNull(DiveMode.current("here"))
            assertTrue(wait.isCancelled && oldTap.isCancelled && newTap.isActive)
            newTap.complete()
        } finally {
            mode.leave()
            scope.cancel()
        }
    }

    @Test fun aNewQuestionWaitsForItsOwnReplyEvenWhenRepeated() {
        fun event(seq: Long, type: String, data: String) =
            LoggedEvent(seq, type, seq, RpcJson.parseToJsonElement(data).jsonObject)
        fun question(seq: Long) = event(seq, "user/message",
            """{"source":{"kind":"user"},"content":[{"type":"text","text":"然后呢"}]}""")
        val old = AssistantReplyPreview("old", 1, 1, "先点我")
        val before = SessionLive("s", events = listOf(event(0, "turn/start", """{"turn":1}"""), question(1)),
            running = true, assistantPreview = old)
        val reply = DiveReply(before, "然后呢")
        val state = MutableStateFlow(before.withSteer(SteerMessage("pending", reply.input)))
        assertNull(DiveReply.resume(state))
        reply.remember(state)
        assertSame(reply, DiveReply.resume(state))
        state.value = before
        assertSame(reply, DiveReply.resume(state))
        assertNull(DiveReply.resume(MutableStateFlow(before.copy(sessionId = "elsewhere"))))
        assertNull(reply.answer(before))
        assertTrue(reply.pending)
        val logged = before.copy(events = before.events + question(2))
        assertNull(reply.answer(logged))
        val fresh = logged.copy(assistantPreview = AssistantReplyPreview("new", 1, 2, "再点"))
        assertNull(reply.answer(fresh.withSteer(SteerMessage("pending", reply.input))))
        assertEquals("再点", reply.answer(fresh))
        assertFalse(reply.pending)
        val final = fresh.copy(running = false, assistantPreview = null, events = fresh.events + listOf(
            event(3, "assistant/message", """{"message":{"content":[{"type":"text","text":"再点设置"}]}}"""),
            event(4, "turn/end", """{"turn":1,"reason":{"kind":"completed"}}""")))
        assertEquals("再点设置", reply.answer(final))
        state.value = final
        assertEquals("再点设置", DiveReply.resume(state)?.answer(final))
        state.value = final.copy(events = final.events + question(5))
        assertNull(DiveReply.resume(state))
    }

    @Test fun aBusyRecognizerCanRecoverButDoesNotRetryForever() {
        val service = Robolectric.buildService(DiveVoiceService::class.java).get()
        service.lock = LockState(ApplicationProvider.getApplicationContext())
        fun busy() {
            service.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        }
        busy()
        assertFalse(shadowOf(service).isStoppedBySelf)
        service.onReadyForSpeech(null)
        busy()
        assertFalse(shadowOf(service).isStoppedBySelf)
        busy()
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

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
