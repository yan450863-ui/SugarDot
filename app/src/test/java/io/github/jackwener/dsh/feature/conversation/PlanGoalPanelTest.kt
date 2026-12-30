package io.github.jackwener.dsh.feature.conversation

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.data.ThemeMode
import io.github.jackwener.dsh.core.designsystem.DshTheme
import io.github.jackwener.dsh.core.session.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN")
class PlanGoalPanelTest {
    private val choice = Mission("test", "生成 Debug APK 并核对签名", false, "workspace", phase = MissionPhase.Choice,
        plan = Proposal(listOf(Milestone("检查 Android SDK 与依赖"), Milestone("构建 Debug 包"), Milestone("核对签名和版本")),
            listOf(Milestone("生成 APK 文件"), Milestone("校验 APK 签名")), listOf("不安装，不发布")))

    @Test fun journalReopenAndRepeatedTap() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val book = MissionJournal(dir)
        val snapshot = book.change("test") { choice }!!
        val start = book.change("test") { it?.takeIf { current -> current == snapshot }?.transition(MissionAction.Goal) }!!
        assertNull(book.change("test") { it?.takeIf { current -> current == snapshot }?.transition(MissionAction.Execute) })
        val reopened = MissionJournal(dir)
        assertEquals(MissionPhase.Paused, reopened.state("test").value!!.phase)
        assertEquals(start.id, reopened.state("test").value!!.id)
        assertEquals(1, reopened.state("test").value!!.used)
        assertNull(reopened.state("fork").value)
        reopened.forget("test")
        assertNull(MissionJournal(dir).state("test").value)
    }

    @Test fun cancellationIsDurableAndDoesNotReviveAnOldProposal() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val legacy = choice.copy(phase = MissionPhase.Blocked, issue = "proposal")
        val book = MissionJournal(dir)
        book.change("test") { legacy }
        val ended = book.change("test") { it?.transition(MissionAction.Cancel) }!!
        assertTrue(ended.terminal)
        assertTrue(!ended.showControls)
        val saved = MissionJournal(dir).state("test").value!!
        assertEquals(MissionPhase.Cancelled, saved.phase)
        assertTrue(!saved.awaitingPlan)
        assertNull(saved.transition(MissionAction.Goal))
    }

    @Test fun goalMenuGrowsAboveItsAnchor() {
        val bounds = androidx.compose.ui.unit.IntRect(282, 492, 326, 536)
        val size = androidx.compose.ui.unit.IntSize(332, 610)
        val menu = androidx.compose.ui.unit.IntSize(166, 102)
        val position = aboveGoalBar(5).calculatePosition(bounds, size, androidx.compose.ui.unit.LayoutDirection.Ltr, menu)
        assertTrue(position.y + menu.height < bounds.top)
        assertEquals(bounds.right, position.x + menu.width)
    }

    @Test fun receiptProgressDoesNotTreatAFailedStepAsDone() {
        val task = choice.transition(MissionAction.Goal)!!.copy(plan = choice.plan.copy(steps = listOf(
            Milestone("a", proof = "read · 1#1"), Milestone("b", failed = true), Milestone("c"))))
        assertEquals("1/3", task.progressText)
        assertEquals("b", task.nextItem?.text)
        assertTrue(!task.awaitingPlan)
        assertTrue(task.showControls)
    }

    @Test fun renderAndMeasureBothPaths() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        try {
            val goal = choice.transition(MissionAction.Goal)!!.copy(phase = MissionPhase.Blocked, issue = "dependency")
            val inProgress = goal.copy(phase = MissionPhase.Running, issue = "", current = "linux_output",
                plan = goal.plan.copy(steps = goal.plan.steps.mapIndexed { i, step ->
                    if (i == 0) step.copy(proof = "read · 1#1") else step
                }))
            val failed = goal.copy(issue = "failed", plan = goal.plan.copy(checks = listOf(
                Milestone("生成 APK 文件", "linux_exec · 2#1"),
                Milestone("校验 APK 签名", failed = true, failureRef = "linux_exec · 2#2"))))
            for ((tag, task, theme) in listOf(Triple("choice", choice, ThemeMode.Light),Triple("goal",goal,ThemeMode.Dark),
                Triple("progress", inProgress, ThemeMode.Light), Triple("failed",failed,ThemeMode.Light),
                Triple("execute", choice.transition(MissionAction.Execute)!!,ThemeMode.Light),
                Triple("narrow", choice,ThemeMode.Dark),
                Triple("english",choice,ThemeMode.Light), Triple("russian",goal,ThemeMode.Dark),
                Triple("long",choice.copy(objective = "检查多个项目并验收。".repeat(25),
                    plan = choice.plan.copy(steps = List(60) { Milestone("第 ${it + 1} 步") })),ThemeMode.Light))) {
                RuntimeEnvironment.setQualifiers(when (tag) {
                    "english" -> "en-rUS"
                    "russian" -> "ru-rRU"
                    else -> "zh-rCN"
                })
                val view = ComposeView(activity)
                activity.setContentView(view)
                val width = if (tag == "narrow") 640 else 780
                view.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(2f, if (tag == "narrow") 1.4f else 1f)) {
                        DshTheme(theme) {
                            Column(Modifier.fillMaxWidth().padding(8.dp)) {
                                if (task.awaitingPlan) PlanReplyCard(task, false, false, {}) {}
                                else PlanGoalPanel(task, tag !in setOf("execute", "progress"), {}, {}, { _,_ -> })
                            }
                        }
                    }
                }
                view.createComposition()
                view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1700, View.MeasureSpec.AT_MOST))
                view.layout(0,0,width,view.measuredHeight)
                if (tag in setOf("progress", "execute")) assertTrue(view.height in 100..165)
                else if (task.awaitingPlan) assertTrue("$tag: ${view.height}", view.height in 240..990)
                else assertTrue(view.height in 100..720)
                val image = Bitmap.createBitmap(width,view.height,Bitmap.Config.ARGB_8888)
                view.draw(Canvas(image))
                val folder = File("build/plan-goal").apply { mkdirs() }
                File(folder, "$tag.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
                view.disposeComposition()
            }
        } finally { controller.pause().stop().destroy() }
    }
}
