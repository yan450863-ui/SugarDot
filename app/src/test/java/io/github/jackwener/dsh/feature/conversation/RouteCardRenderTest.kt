package io.github.jackwener.dsh.feature.conversation
import io.github.jackwener.dsh.R

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.node.RootForTest
import io.github.jackwener.dsh.core.designsystem.*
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
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN")
class RouteCardRenderTest {
    @Test fun requestCards() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            shadowOf(controller.get().getSystemService(android.view.accessibility.AccessibilityManager::class.java)).setTouchExplorationEnabled(true)
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            var narrow by mutableStateOf(false)
            view.setContent {
                DshTheme {
                    CompositionLocalProvider(LocalDensity provides Density(2f, if (narrow) 1.3f else 1f), LocalDshColors provides SugarDsh) {
                        Column(Modifier.fillMaxSize().background(Dsh.colors.bgModule).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            val now = 60000L
                            WorkCard { WorkRouteOverview("DeepSeek", R.string.work_active, RouteProgress(R.string.run_replying, 28000, 48000, receiving = true), false, 2240, 49000, now) }
                            WorkCard { WorkRouteOverview("DeepSeek", R.string.work_active, RouteProgress(R.string.work_wait_first, 37000), false, null, 28500, now) }
                            WorkCard { WorkRouteOverview("DeepSeek", R.string.work_active, RouteProgress(R.string.act_read_live, 55500), true, 2150, 99000, now) }
                        }
                    }
                }
            }
            view.createComposition()
            val root = view.getChildAt(0) as RootForTest
            val main = shadowOf(android.os.Looper.getMainLooper())
            for (w in listOf(780, 640)) {
                narrow = w == 640
                val h = if (narrow) 1900 else 1590
                repeat(2) {
                    main.idleFor(Duration.ofMillis(32))
                    view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, w, h)
                    root.measureAndLayoutForTest()
                }
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                File("build/route-$w.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        } finally { controller.pause().stop().destroy() }
    }
}