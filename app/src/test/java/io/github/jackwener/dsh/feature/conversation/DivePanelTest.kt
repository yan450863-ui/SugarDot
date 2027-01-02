package io.github.jackwener.dsh.feature.conversation

import android.app.Application
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.*
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DshTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN-mdpi")
class DivePanelTest {
    @Test fun notesAndPlansAreAboveFilesMemoryAndDive() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val view = ComposeView(activity.get())
            val taps = mutableListOf<String>()
            activity.get().setContentView(view)
            view.setContent {
                DshTheme {
                    Column {
                        WorkHeading("当前对话", "本机") { PanelRecords { taps += it.name } }
                        PanelShortcuts(R.string.dive_mode, { taps += "Files" }, { taps += "Memory" }) { taps += "Dive" }
                    }
                }
            }
            view.createComposition()
            val root = view.getChildAt(0) as RootForTest
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
            view.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 300, 240)
            root.measureAndLayoutForTest()
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            fun item(label: String) = nodes.single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
            }
            check(item("日程").boundsInRoot.bottom <= item("Dive").boundsInRoot.top)
            check(item("记忆").boundsInRoot.right <= item("Dive").boundsInRoot.left)
            for (label in listOf("笔记", "日程", "文件", "记忆", "Dive")) {
                check(item(label).config[SemanticsActions.OnClick].action!!.invoke())
            }
            assertEquals(listOf("Notes", "Plans", "Files", "Memory", "Dive"), taps)
        } finally { activity.pause().stop().destroy() }
    }
}
