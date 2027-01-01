package io.github.jackwener.dsh.feature.conversation

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View.MeasureSpec
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.TextLayoutResult
import io.github.jackwener.dsh.R
import org.robolectric.RuntimeEnvironment
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.data.Skin
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.RowStatus
import java.io.File
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN")
class HomeStarlightTest {
    private val last = SessionEntity("read", "后台发微信表情", 1, 2)

    @Test fun preferViewedTaskOverBackgroundUpdates() {
        val newer = last.copy(id = "running", updatedAt = 10, running = true)
        val hidden = listOf(last.copy(archived = true), last.copy(id = "child", parentId = "p"),
            last.copy(id = "draft", title = ""), last.copy(id = "current"))
        assertEquals(last, recentHomeTask(listOf(newer, last), "current", last.id))
        assertEquals(newer, recentHomeTask(hidden + newer, "current", last.id))
        assertNull(recentHomeTask(hidden, "current", last.id))
    }

    @Test fun greetingsMatchTimeAndTaskState() {
        val period = HomePeriod.Afternoon
        assertEquals(HomePeriod.entries, listOf(5, 11, 14, 18, 22).map(::homePeriod))
        assertEquals(HomePeriod.Night, homePeriod(0))
        assertEquals(HomePeriod.Night, homePeriod(4))
        assertEquals(HomePeriod.Evening, homePeriod(21))
        assertFalse(Skin(wall = "lake").defaultHomeBackground)
        assertFalse(Skin(base = "#ffffff").defaultHomeBackground)
        assertEquals(period.fresh, period.greetings(false, false, RowStatus.Idle))
        assertEquals(period.resume, period.greetings(true, false, RowStatus.Idle))
        assertEquals(period.back, period.greetings(true, true, RowStatus.Idle))
        assertEquals(R.array.starlight_running, period.greetings(true, true, RowStatus.Running))
        assertEquals(R.array.starlight_approval, period.greetings(true, false, RowStatus.Approval))
        assertEquals(R.array.starlight_question, period.greetings(true, false, RowStatus.Question))
        val groups = HomePeriod.entries.flatMap { listOf(it.fresh, it.resume, it.back) } +
            listOf(R.array.starlight_running, R.array.starlight_approval, R.array.starlight_question)
        val resources = RuntimeEnvironment.getApplication().resources
        for (id in groups) {
            val lines = resources.getStringArray(id)
            assertTrue(lines.size >= 2)
            for (line in lines) assertTrue(line, line.count(Char::isLetter) in 7..10)
        }
    }

    @Test fun oneGreetingAndDirectResume() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            var recent by mutableStateOf<SessionEntity?>(null)
            var fontScale by mutableFloatStateOf(1f)
            var status by mutableStateOf(RowStatus.Idle)
            var period by mutableStateOf(HomePeriod.Afternoon)
            var colors by mutableStateOf(SugarDsh)
            var opened: String? = null
            view.setContent {
                DshTheme {
                    CompositionLocalProvider(LocalDensity provides Density(2f, fontScale), LocalDshColors provides colors) {
                        assertEquals(colors.isDark, homeColors(period).isDark)
                        Box {
                            HomeBackdrop(welcome = true, period = period)
                            HomeStarlight(recent, status, { opened = it }, animateHome = false, period = period)
                        }
                    }
                }
            }
            view.createComposition()
            val root = view.getChildAt(0) as RootForTest
            fun render(name: String, width: Int = 720): Map<String, SemanticsNode> {
                repeat(2) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                    view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(1024, MeasureSpec.EXACTLY))
                    view.layout(0, 0, width, 1024)
                    root.measureAndLayoutForTest()
                }
                val bitmap = Bitmap.createBitmap(width, 1024, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                if (period == HomePeriod.Night) {
                    val sky = bitmap.getPixel(10, 10)
                    if (colors.isDark) assertTrue(android.graphics.Color.red(sky) < 40 && android.graphics.Color.blue(sky) > 45)
                    else assertTrue(android.graphics.Color.red(sky) > 180)
                }
                File("build/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).mapNotNull { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text?.let { it to node }
                }.toMap()
            }
            val empty = render("home-empty")
            assertEquals(1, empty.size)
            assertFalse("快速开始" in empty)
            recent = last
            val shown = render("home-recent")
            val title = "继续上次 · ${last.title}"
            val greeting = (shown.keys - title).single()
            assertTrue(greeting in view.resources.getStringArray(period.resume))
            fontScale = 1.6f
            val narrow = render("home-narrow", 640)
            val wrapped = (narrow.keys - title).single()
            assertEquals(greeting, wrapped.replace("，\n", "，"))
            val layouts = mutableListOf<TextLayoutResult>()
            narrow.getValue(wrapped).config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            assertFalse(layouts.single().hasVisualOverflow)
            assertTrue(layouts.single().lineCount <= 2)
            assertTrue(shown.getValue(title).config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(last.id, opened)
            val longTitle = last.title.repeat(8)
            recent = last.copy(title = longTitle)
            val row = render("home-long", 640).getValue("继续上次 · $longTitle")
            layouts.clear()
            row.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            assertTrue(layouts.single().isLineEllipsized(0))
            recent = last
            status = RowStatus.Question
            val question = render("home-question", 640)
            assertTrue(question.keys.any { it.replace("\n", "") in view.resources.getStringArray(R.array.starlight_question) })
            period = HomePeriod.Night
            fontScale = 1f
            status = RowStatus.Idle
            val night = render("home-night")
            assertTrue((night.keys - title).single() in view.resources.getStringArray(period.resume))
            colors = NightSugar
            assertEquals(night.keys, render("home-night-dark").keys)
        } finally { controller.pause().stop().destroy() }
    }
}
