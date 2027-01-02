package io.github.jackwener.dsh.feature.quick

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.search.SearchRepository
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*
import io.github.jackwener.dsh.feature.conversation.ChatPalette
import io.github.jackwener.dsh.feature.conversation.ChatStream
import io.github.jackwener.dsh.feature.conversation.VisualReplyViewModel
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN-w320dp-h740dp-xhdpi")
class QuickPanelRenderTest {
    // The test activity owns the real reply model but has no generated Hilt component.
    @Implements(className = "androidx.hilt.lifecycle.viewmodel.HiltViewModelFactory", isInAndroidSdk = false)
    class PanelFactory {
        companion object {
            @JvmStatic @Implementation
            fun create(context: Context, factory: ViewModelProvider.Factory) = factory
        }
    }

    @Config(shadows = [PanelFactory::class])
    @Test fun replyStaysVisibleWithHeaderAndCaptureOnNarrowScreen() {
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val view = ComposeView(host.get())
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Dispatchers.Main.immediate + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        val worker = scope.launch { recomposer.runRecomposeAndApplyChanges() }
        view.setParentCompositionContext(recomposer)
        val context = view.context.applicationContext
        ViewModelProvider.create(host.get(), viewModelFactory {
            initializer { VisualReplyViewModel(SettingsRepository(context), SearchRepository(context)) }
        })[VisualReplyViewModel::class]
        host.get().setContentView(view)
        var chooseTarget = false
        var captured = false
        var voice = false
        val targetLabel = "青岛有哪些适合散步的海边路线？"
        val first = "从栈桥沿海边向东走。"
        val answer = first + "走到小青岛公园就可以折返。"
        val running = mutableStateOf(true)
        view.setContent {
            DshTheme {
                val live = SessionLive("one", running = running.value)
                val turn = Turn("turn", 1, UserMsg(1, 1, targetLabel, 0, 0),
                    listOf(Block.Text("reply", if (live.running) first else answer, false, streaming = live.running)),
                    1, if (live.running) null else 2, if (live.running) TurnStatus.Running else TurnStatus.Completed, null, Usage())
                Column(Modifier.fillMaxWidth().padding(8.dp).clip(Radius.panel).background(ChatPalette.background).padding(bottom = 8.dp)) {
                    QuickPanelHeader(targetLabel, onTitle = { chooseTarget = true }, onOpen = {}, onClose = {}) {}
                    if (!live.running) ScreenDraftActions(onLive = { voice = true }) { captured = it == null }
                    ChatStream(Conversation(listOf(turn)), live, rememberLazyListState(), onRetry = {}, onOpenSettings = {},
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 380.dp), compact = true)
                }
            }
        }
        view.createComposition()
        val root = view.getChildAt(0) as RootForTest
        fun visible(label: String) = root.semanticsOwner.getAllSemanticsNodes(true).filter { node ->
            node.boundsInRoot.width > 0 && node.boundsInRoot.height > 0 &&
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(label) } == true
        }
        val main = shadowOf(android.os.Looper.getMainLooper())
        fun renderUntilVisible(reply: String) {
            repeat(60) { frame ->
                main.idleFor(Duration.ofMillis(50))
                clock.sendFrame(android.os.SystemClock.uptimeMillis() * 1_000_000L)
                main.idle()
                view.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(940, View.MeasureSpec.AT_MOST))
                view.layout(0, 0, 640, view.measuredHeight)
                root.measureAndLayoutForTest()
                val text = visible(reply).firstOrNull()
                if (frame >= 8 && text != null && text.boundsInRoot.height >= text.size.height - 1) return
                if (text == null) Thread.sleep(10) // Markdown is parsed off the main looper.
            }
            error("Reply missing from panel: $reply")
        }
        renderUntilVisible(first)
        running.value = false
        renderUntilVisible(answer)
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        File("build/quick-panel.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        fun click(label: String) {
            val node = visible(label).first { SemanticsActions.OnClick in it.config }
            check(node.config[SemanticsActions.OnClick].action!!.invoke())
        }
        click(targetLabel)
        click(view.context.getString(R.string.quick_draft_ask_screen))
        val mic = root.semanticsOwner.getAllSemanticsNodes(true).single {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(view.context.getString(R.string.dive_start)) == true
        }
        check(mic.boundsInRoot.width >= mic.size.width - 1)
        check(mic.config[SemanticsActions.OnClick].action!!.invoke())
        check(chooseTarget && captured && voice)
        view.disposeComposition()
        recomposer.cancel()
        worker.cancel()
        host.pause().stop().destroy()
    }
}
