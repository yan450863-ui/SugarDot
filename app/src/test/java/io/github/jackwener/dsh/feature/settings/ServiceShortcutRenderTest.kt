package io.github.jackwener.dsh.feature.settings

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View.MeasureSpec
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.feature.conversation.DrawerHeader
import java.io.File
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN-xhdpi")
class ServiceShortcutRenderTest {
    @Test fun render() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            for (show in listOf(false, true)) {
                val host = ComposeView(controller.get())
                controller.get().setContentView(host)
                var clicked = false
                host.setContent {
                    DshTheme {
                        Column(Modifier.background(Dsh.colors.sidebar).padding(horizontal = 16.dp)) {
                            DrawerHeader(if (show) ({ clicked = true }) else null) {}
                            ServiceCard {
                                ServiceEntry("Capsule", "", "1 个模型，1 个启用", false, {}, enabled = true, rateLabel = serviceRateLabel(0.2))
                                ServiceEntry("Magpie-LAN", "", "32 个模型，1 个启用", true, {}, enabled = true, rateLabel = "")
                            }
                        }
                    }
                }
                host.createComposition()
                val root = host.getChildAt(0) as RootForTest
                repeat(2) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
                    host.measure(MeasureSpec.makeMeasureSpec(640, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(420, MeasureSpec.EXACTLY))
                    host.layout(0,0,640,420)
                    root.measureAndLayoutForTest()
                }
                val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                val update = nodes.singleOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "更新" } == true }
                check((update != null) == show) { "Expected update visibility: $show" }
                update?.config?.get(SemanticsActions.OnClick)?.action?.invoke()
                check(clicked == show)
                val bitmap = Bitmap.createBitmap(640,420,Bitmap.Config.ARGB_8888)
                host.draw(Canvas(bitmap))
                File("build/shortcut-$show.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
                host.disposeComposition()
            }
        } finally { controller.pause().stop().destroy() }
    }
}