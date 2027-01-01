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
import io.github.jackwener.dsh.core.data.SessionEntity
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
    private val last = SessionEntity("read", "整理旅行照片", 1, 2)

    @Test fun preferViewedTaskOverBackgroundUpdates() {
        val newer = last.copy(id = "running", updatedAt = 10, running = true)
        val hidden = listOf(last.copy(archived = true), last.copy(id = "child", parentId = "p"),
            last.copy(id = "draft", title = ""), last.copy(id = "current"))
        assertEquals(last, recentHomeTask(listOf(newer, last), "current", last.id))
        assertEquals(newer, recentHomeTask(hidden + newer, "current", last.id))
        assertNull(recentHomeTask(hidden, "current", last.id))
    }

    @Test fun oneGreetingAndDirectResume() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            var recent by mutableStateOf<SessionEntity?>(null)
            var opened: String? = null
            view.setContent {
                DshTheme {
                    CompositionLocalProvider(LocalDensity provides Density(2f), LocalDshColors provides SugarDsh) {
                        Box {
                            HomeBackdrop(welcome = true)
                            HomeStarlight(recent, RowStatus.Idle, { opened = it }, {}, animateHome = false)
                        }
                    }
                }
            }
            view.createComposition()
            val root = view.getChildAt(0) as RootForTest
            fun render(name: String): Map<String, SemanticsNode> {
                repeat(2) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                    view.measure(MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(1024, MeasureSpec.EXACTLY))
                    view.layout(0, 0, 720, 1024)
                    root.measureAndLayoutForTest()
                }
                val bitmap = Bitmap.createBitmap(720, 1024, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                File("build/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).mapNotNull { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text?.let { it to node }
                }.toMap()
            }
            val empty = render("home-empty")
            assertEquals(2, empty.size)
            assertTrue("快速开始" in empty)
            recent = last
            val shown = render("home-recent")
            val title = "继续上次 · ${last.title}"
            assertEquals(empty.keys + title, shown.keys)
            assertTrue(shown.getValue(title).config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(last.id, opened)
        } finally { controller.pause().stop().destroy() }
    }
}
