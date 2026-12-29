package io.github.jackwener.dsh.feature.conversation

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.data.*
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import android.graphics.BitmapFactory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

class ThemeV3Test {
    private fun turn(n: Long, json: String, image: JsonObject? = null) = Turn("t$n", null,
        UserMsg(n, n, "theme", 0, 0, attachments = listOfNotNull(image)),
        listOf(Block.Text("b$n", THEME_TAG + json, false)), n, n, TurnStatus.Completed, null, Usage())
    private val one = turn(1, """{"name":"Sea","wall":"coast","size":20}""")
    private val two = turn(2, """{"bubble":"#001122"}""")
    private val book = ThemeLibrary()
    private fun offer(vararg turns: Turn, session: String = "chat", library: ThemeLibrary = book) =
        themeOffer(session, turns.toList(), turns.last(), library)

    @Test fun legacyAndIndependentModesSurviveReopen() {
        val old = ThemeLibrary.load(null, ThemeMode.Dark)
        val meadow = old.applied(old.get("meadow").copy(mode = ThemeMode.Light))
        val restored = ThemeLibrary.load(Json.encodeToString(ThemeLibrary.serializer(), meadow), ThemeMode.System)
        assertEquals(ThemeMode.Light, restored.current.mode)
        assertEquals(ThemeMode.Dark, restored.get("glow").mode)
        assertEquals(ThemeMode.Dark, restored.get("night").mode)
        assertTrue(restored.personal.isEmpty())
        assertTrue(restored.get("lake").mode.useDarkPalette(true))
        assertFalse(restored.get("lake").mode.useDarkPalette(false))
    }

    @Test fun corruptOrUnknownNeverWritesFallback() {
        for (raw in listOf("{", """{"active":"gone"}""", """{"active":"x","personal":{"x":{"id":"x","photo":"../../x"}}}""")) {
            val result = ThemeLibrary.load(raw, ThemeMode.Light)
            assertEquals("glow", result.current.id)
            assertTrue(result.recovered)
            assertTrue(runCatching { result.applied(result.current) }.isFailure)
        }
    }

    @Test fun scopeDraftUpdateAndStaleReplay() {
        val a = offer(one)!!.skin
        val b = offer(one, two)!!.skin
        assertEquals(a.id, b.id)
        assertEquals(20, b.size)
        assertNotEquals(a.id, offer(one, session = "other")!!.skin.id)
        assertNotEquals(a.id, offer(one, turn(3, """{"name":"Other","fresh":true}"""))!!.skin.id)
        val modified = book.applied(a.copy(mode = ThemeMode.Dark, leading = 170))
        val updated = offer(one, two, library = modified)!!.skin
        assertEquals(170, updated.leading)
        assertEquals(ThemeMode.Dark, updated.mode)
        assertTrue(runCatching { modified.applied(updated).applied(a) }.isFailure)
        assertEquals(1, modified.applied(updated).personal.size)
    }

    @Test fun untrustedPayloadAndInterruptedRepliesRejected() {
        for (field in listOf("\"id\":\"glow\"", "\"photo\":\"/secret\"", "\"size\":75", "\"wall\":\"https://x\"",
            "\"script\":true", "\"wall\":\"photo\"", "\"bubble\":\"#123\"", "\"radius\":-1")) {
            assertNull(offer(one, turn(2, "{$field}")))
        }
        assertNull(offer(one.copy(status = TurnStatus.Stopped)))
        assertNull(offer(one.copy(status = TurnStatus.Failed)))
        assertNull(offer(one.copy(status = TurnStatus.Running)))
    }

    @Test fun imageOriginFollowsOnlyThisDesign() {
        val image = buildJsonObject { put("type", "image"); put("data", "YWJj") }
        val first = turn(1, """{"name":"Photo","wall":"photo"}""", image)
        assertEquals(image, offer(first, two)!!.image)
        assertNull(offer(first, turn(3, """{"fresh":true,"name":"Next","wall":"photo"}""")))
        val own = offer(first)!!.skin.copy(photo = java.util.UUID.randomUUID().toString())
        val next = offer(first, two, library = book.applied(own))!!
        assertNull(next.image)
        assertEquals(own.photo, next.skin.photo)
        val replacement = buildJsonObject { put("type", "image"); put("data", "ZGVm") }
        val alternate = turn(2, """{"wall":"photo"}""", replacement)
        val followUp = offer(first, alternate, turn(3, """{"size":19}"""), library = book.applied(own))!!
        assertEquals(replacement, followUp.image)
        assertEquals("", followUp.skin.photo)
        assertEquals(own.id, followUp.skin.id)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN")
class ThemeV3RenderTest {
    @Test fun privatePhotoRoundTripAndConcurrentSave() = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val initial = app.skinBooks().first()!!
        val skin = Skin(id = "private-photo", wall = "photo", name = "Private", size = 19)
        val image = Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888)
        assertTrue(app.saveSkin(skin, initial.personal[skin.id], image))
        val restored = app.skinBooks().first()!!.current
        val file = File(app.filesDir, "theme-v3/" + restored.photo + ".jpg")
        val bytes = file.readBytes()
        assertEquals(32, BitmapFactory.decodeByteArray(bytes, 0, bytes.size).width)
        assertTrue(app.saveSkin(restored.copy(mode = ThemeMode.Dark), restored))
        val toggled = app.skinBooks().first()!!.current
        assertEquals(restored.copy(mode = ThemeMode.Dark), toggled)
        assertTrue(file.exists())
        assertTrue(runCatching { app.changeSkin { check(it.current == restored); restored } }.isFailure)
        assertEquals(toggled, app.skinBooks().first()!!.current)
        assertTrue(app.saveSkin(toggled.copy(wall = "plain"), toggled))
        assertFalse(file.exists())
        app.changeSkin { initial.current }
    }

    @Test fun realEditorAndReplyCard() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            for (tag in listOf("editor", "card")) {
                val view = ComposeView(activity)
                activity.setContentView(view)
                val book = ThemeLibrary(active = if (tag == "editor") "meadow" else "night")
                view.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(2f)) {
                        DshTheme(book.current.mode) {
                            CompositionLocalProvider(LocalThemeLibrary provides book, LocalSkin provides book.current) {
                                if (tag == "editor") ThemeEditorContent({})
                                else Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                    ThemeReplyCard(ThemeOffer(book.current.copy(id = "chat-1", name = "星海"), null), null)
                                }
                            }
                        }
                    }
                }
                view.createComposition()
                var captured: Bitmap? = null
                for (attempt in 1..50) {
                    view.measure(View.MeasureSpec.makeMeasureSpec(780, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(1680, View.MeasureSpec.AT_MOST))
                    view.layout(0, 0, 780, view.measuredHeight)
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                    view.measure(View.MeasureSpec.makeMeasureSpec(780, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(1680, View.MeasureSpec.AT_MOST))
                    view.layout(0, 0, 780, view.measuredHeight)
                    val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(shot))
                    // A placeholder has one flat color. Wait for the actual decoded landscape.
                    fun textured(y: Int, left: Int, right: Int) = (left..right).map { shot.getPixel(it, y) }.distinct().size > 15
                    val loaded = if (tag == "editor") textured(228, 90, 560) && listOf(183, 315, 447, 579).all { textured(670, it, it + 86) }
                        else textured(110, 90, 560)
                    if (loaded) { captured = shot; break }
                    shot.recycle()
                    Thread.sleep(30)
                }
                assertTrue(view.height in 360..1680)
                if (tag == "card") assertTrue(view.height < 850)
                val bitmap = requireNotNull(captured) { "Image not ready: $tag" }
                val folder = File("build/theme-v3").apply { mkdirs() }
                File(folder, "$tag.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                view.disposeComposition()
            }
        } finally { controller.pause().stop().destroy() }
    }
}
