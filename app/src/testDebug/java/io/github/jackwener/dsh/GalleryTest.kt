package io.github.jackwener.dsh

import io.github.jackwener.dsh.feature.conversation.WorkTabs
import androidx.compose.material3.Text
import io.github.jackwener.dsh.feature.extensions.ExtensionTabs
import androidx.compose.foundation.background
import io.github.jackwener.dsh.feature.conversation.WorkHeading
import io.github.jackwener.dsh.feature.settings.*
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import io.github.jackwener.dsh.feature.settings.HeaderSearch
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.MotionEvent
import android.os.Looper
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.*
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.io.File
import ui.feice.mochi.anim.LocalMochiReduceMotion
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN-w390dp-h844dp")
class GalleryTest {
    @Test fun weightedSelectionMirrors() {
        assertEquals(.2f, choiceLeft(.2f, .3f, LayoutDirection.Ltr), .001f)
        assertEquals(.5f, choiceLeft(.2f, .3f, LayoutDirection.Rtl), .001f)
        assertEquals(0f, choiceLeft(.7f, .3f, LayoutDirection.Rtl), .001f)
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(650))

    private fun tap(view: View, x: Float, y: Float) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, time + action * 16, action, x, y, 0)
            view.rootView.dispatchTouchEvent(event)
            event.recycle()
        }
        settle()
    }

    @Test fun coreTilesDispatchOnceOnReleaseAndCancelOutside() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val opened = mutableListOf<SettingsSection>()
            var grid = androidx.compose.ui.geometry.Rect.Zero
            activity.setContent {
                CompositionLocalProvider(LocalMotion provides true, LocalDshColors provides SettingsDsh) {
                    Column(Modifier.width(360.dp).onGloballyPositioned { grid = it.boundsInWindow() }) {
                        CoreTiles { opened.add(it) }
                    }
                }
            }
            settle()
            val view = activity.window.decorView
            val x = grid.left + grid.width * .125f
            val y = grid.top + grid.height * .35f
            val start = SystemClock.uptimeMillis()
            fun dispatch(action: Int, target: Float) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, target, y, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
                settle()
            }
            dispatch(MotionEvent.ACTION_DOWN, x)
            assertTrue(opened.isEmpty())
            dispatch(MotionEvent.ACTION_MOVE, grid.right)
            dispatch(MotionEvent.ACTION_UP, grid.right)
            assertTrue(opened.isEmpty())
            for (row in listOf(.25f, .75f)) for (col in listOf(.25f, .75f)) {
                tap(view, grid.left + grid.width * col, grid.top + grid.height * row)
            }
            assertEquals(listOf(SettingsSection.Model, SettingsSection.Usage, SettingsSection.Extensions,
                SettingsSection.Phone), opened)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun gallerySwitchesBothWaysWithoutResettingSamples() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            var count = 0
            var dark = false
            view.setContent {
                ComponentGallery {
                    androidx.compose.runtime.remember { ++count }
                    dark = Dsh.colors.isDark
                    assertEquals(dark, LocalSkin.current.mode == io.github.jackwener.dsh.core.data.ThemeMode.Dark)
                    assertEquals(Dsh.colors.bgBase, androidx.compose.material3.MaterialTheme.colorScheme.background)
                }
            }
            settle()
            val root = view.getChildAt(0) as RootForTest
            fun choose(label: Int) {
                val item = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).single {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(activity.getString(label)) == true
                }
                val center = item.boundsInWindow.center
                tap(view, center.x, center.y)
            }
            assertFalse(dark)
            choose(R.string.theme_dark_mode)
            assertTrue(dark)
            choose(R.string.theme_light_mode)
            assertFalse(dark)
            assertEquals(1, count)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun tapSwitchAndDisabledChoice() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            var calls = 0
            var selection = -1
            var button = androidx.compose.ui.geometry.Offset.Zero
            var strip = androidx.compose.ui.geometry.Rect.Zero
            activity.setContent {
                Column {
                    Box(Modifier.onGloballyPositioned { button = it.boundsInWindow().center }) {
                        NamedSwitch("switch", false) { if (it) calls++ }
                    }
                    ChoiceStrip(listOf("first", "second"), 0,
                        Modifier.fillMaxWidth().onGloballyPositioned { strip = it.boundsInWindow() },
                        enabled = { it == 1 }) { selection = it }
                }
            }
            settle()
            val view = activity.window.decorView
            assertTrue(strip.width > 0)
            tap(view, button.x, button.y)
            assertEquals(1, calls)
            tap(view, strip.left + strip.width * .25f, strip.center.y)
            assertEquals(-1, selection)
            tap(view, strip.left + strip.width * .75f, strip.center.y)
            assertEquals(1, selection)
            assertEquals(1, calls)
        } finally { controller.pause().stop().destroy() }
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test fun sheetOnlyHandleDismissesInside() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var count = 0
            lateinit var window: View
            lateinit var handleCoords: androidx.compose.ui.layout.LayoutCoordinates
            lateinit var bodyCoords: androidx.compose.ui.layout.LayoutCoordinates
            controller.get().setContent {
                val parent = androidx.compose.runtime.remember { FeedbackState() }
                CompositionLocalProvider(LocalFeedback provides parent) {
                    BoundedBottomSheet({ count++ }, Dsh.colors.bgLayer2, dragHandle = {
                        Box(Modifier.size(44.dp, 24.dp).onGloballyPositioned { handleCoords = it })
                    }) {
                        assertNotSame(parent, requireNotNull(LocalFeedback.current))
                        window = LocalView.current
                        Box(Modifier.fillMaxWidth().height(180.dp).onGloballyPositioned { bodyCoords = it })
                    }
                }
            }
            settle()
            val root = window.rootView
            root.dispatchWindowFocusChanged(true)
            repeat(3) {
                root.draw(Canvas(Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)))
                settle()
            }
            val handle = handleCoords.boundsInWindow().center
            val body = bodyCoords.boundsInWindow().center
            assertTrue("body=$body handle=$handle root=" + root.height + " size=" + bodyCoords.size + " origin=" + bodyCoords.localToWindow(androidx.compose.ui.geometry.Offset.Zero), body.y > handle.y && handle.y > 0)
            tap(window, body.x, body.y)
            assertEquals(0, count)
            tap(window, handle.x, handle.y)
            assertEquals(1, count)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun clearSearchBeforeClosingAndReuseWindowHost() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        // Drive Compose frames explicitly. The paused Robolectric looper alone does not deliver a new frame.
        val clock = androidx.compose.runtime.BroadcastFrameClock()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined + clock)
        val recomposer = androidx.compose.runtime.Recomposer(scope.coroutineContext)
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        try {
            var query by androidx.compose.runtime.mutableStateOf("DeepSeek")
            var closed = false
            var rendered: String? = null
            var field = androidx.compose.ui.geometry.Rect.Zero
            val content = ComposeView(controller.get())
            content.setParentCompositionContext(recomposer)
            controller.get().setContentView(content, android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
            content.setContent {
                FeedbackHost {
                    val outer = LocalFeedback.current
                    FeedbackHost {
                        assertSame(outer, rememberFeedback())
                        Box(Modifier.fillMaxWidth().onGloballyPositioned { field = it.boundsInWindow() }) {
                            val displayed = query
                            androidx.compose.runtime.SideEffect { rendered = displayed }
                            HeaderSearch(true, displayed, R.string.search_models, false, { closed = true }) { query = it }
                        }
                    }
                }
            }
            settle()
            val view = controller.get().window.decorView
            view.dispatchWindowFocusChanged(true)
            fun drawFrame() {
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                clock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
                view.draw(Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)))
                settle()
            }
            drawFrame()
            assertTrue("input bounds=$field", field.height > 0 && field.height < field.width)
            tap(view, field.right - field.height / 2, field.center.y)
            assertEquals("tap clear at $field", "", query)
            assertFalse(closed)
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            settle()
            drawFrame()
            assertEquals("search should recompose after clear", "", rendered)
            tap(view, field.right - field.height / 2, field.center.y)
            assertTrue("tap close at $field, query=$query", closed)
        } finally {
            recomposer.cancel()
            scope.cancel()
            controller.pause().stop().destroy()
        }
    }

    @androidx.compose.runtime.Composable
    private fun contrastSamples(dark: Boolean) {
        val colors = LocalSkin.current.palette(if (dark) NightSugar else SettingsDsh)
        CompositionLocalProvider(LocalDshColors provides colors, LocalSugarSettings provides true) {
            Column(Modifier.fillMaxWidth().background(colors.bgBase).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RuntimePanel("本机", R.string.engine_ready, "GPT-5.4", "Linux v2", false) {}
                CoreTiles("OpenAI", "今日 12.5K Token", "已启用 6 / 8", "已授权 9 / 12") {}
                OverviewGroup {
                    OverviewRow(androidx.compose.ui.res.stringResource(SettingsSection.FunctionModels.label), SettingsSection.FunctionModels.icon, {})
                    HDivider(Modifier.padding(start = 50.dp))
                    InstallationRow(Installation(linux = true, kit = true))
                    HDivider(Modifier.padding(start = 50.dp))
                    OverviewRow("多应用联通", R.drawable.dsw_share_outline, {})
                }
                ServiceCard(tinted = true) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("模型服务", color = serviceInk, style = DshType.s14m)
                            Text("供应商与模型", color = serviceMuted, style = DshType.xxs12)
                        }
                        ServiceChip("管理模型") {}
                        ServiceTool(R.drawable.dsw_plus_outline, "添加", primary = true) {}
                    }
                }
                ExtensionTabs(1, 3) {}
                WorkHeading("工作环境", "本机 · Linux v2")
                WorkTabs(listOf("对话", "子代理", "任务"), 0, Modifier.fillMaxWidth(),
                    badge = { if (it == 2) "3" else null }) {}
            }
        }
    }

    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-xhdpi")
    @Test fun renderGallery() {
        for (name in listOf("light", "dark", "narrow", "notice", "warning", "contrast", "contrast-dark", "contrast-narrow")) {
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                val narrow = name.endsWith("narrow")
                val overlay = name == "notice" || name == "warning"
                val host = FeedbackState()
                val width = if (narrow) 640 else 780
                val view = ComposeView(controller.get())
                controller.get().setContentView(view)
                view.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(2f, if (narrow) 1.4f else 1f)) {
                        if (name.startsWith("contrast")) contrastSamples(name.endsWith("dark"))
                        else if (!overlay) ComponentGallery(startDark = name == "dark", scroll = false)
                        else {
                            val dark = name == "warning"
                            Box(Modifier.fillMaxSize()) {
                                ComponentGallery(startDark = dark)
                                CompositionLocalProvider(LocalDshColors provides if (dark) NightSugar else SettingsDsh,
                                    LocalMochiReduceMotion provides true) {
                                    FeedbackPopup(host)
                                }
                            }
                        }
                    }
                }
                view.createComposition()
                view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    if (overlay) View.MeasureSpec.makeMeasureSpec(1540, View.MeasureSpec.EXACTLY)
                    else View.MeasureSpec.makeMeasureSpec(3400, View.MeasureSpec.UNSPECIFIED))
                view.layout(0, 0, width, view.measuredHeight)
                if (overlay) settle()
                val target = if (overlay) view.rootView else view
                if (overlay) assertEquals(controller.get().resources.displayMetrics.widthPixels, target.width)
                else assertTrue("$name height = ${view.height}", view.height in 1000..3400)
                val bitmap = Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
                if (overlay) {
                    target.dispatchWindowFocusChanged(true)
                    val error = name == "warning"
                    host.show(if (error) "保存失败" else "已更新", error = error)
                    // The toast attaches its own ComposeView to the window after composition.
                    repeat(6) {
                        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                        target.measure(View.MeasureSpec.makeMeasureSpec(bitmap.width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(bitmap.height, View.MeasureSpec.EXACTLY))
                        target.layout(0, 0, bitmap.width, bitmap.height)
                        target.draw(Canvas(bitmap))
                    }
                }
                target.draw(Canvas(bitmap))
                val folder = File("build/gallery").apply { mkdirs() }
                File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                if (overlay) {
                    val colors = if (name == "warning") NightSugar else SettingsDsh
                    assertEquals("$name top banner", colors.toastBg.toArgb(), bitmap.getPixel(bitmap.width / 2, 34))
                }
                view.disposeComposition()
            } finally { controller.pause().stop().destroy() }
        }
    }
}
