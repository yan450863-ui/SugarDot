package io.github.jackwener.dsh.feature.conversation

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.core.view.descendants
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DshTheme
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.feature.sessiondetails.PreviewBitmapLightbox
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN-w360dp-h780dp-xhdpi")
class ImageGalleryTest {
    @Test fun addCircledCopyThenDrawOnZoomedAttachment() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val source = Bitmap.createScaledBitmap(BitmapFactory.decodeResource(activity.resources,
                R.drawable.theme_v3_lake), 600, 900, true)
            val first = encodeImage(source)
            val draft = ComposerState("chat").apply { images.add(first); text = "看这里" }
            var external by mutableStateOf(true)
            val host = ComposeView(activity)
            activity.setContentView(host)
            host.setContent {
                DshTheme {
                    CompositionLocalProvider(LocalImageDraft provides draft) {
                        if (external) PreviewBitmapLightbox(source.asImageBitmap()) { external = false }
                        else draft.images.getOrNull(1)?.let {
                            DraftImageThumbnail(draft, it, 1, Modifier.size(98.dp), Radius.md)
                        }
                    }
                }
            }
            host.createComposition()
            val main = shadowOf(Looper.getMainLooper())
            fun frame() = main.idleFor(Duration.ofMillis(100))
            fun root(): RootForTest {
                val dialog = ShadowDialog.getLatestDialog()
                val parent = if (dialog?.isShowing == true) dialog.window!!.decorView as ViewGroup else host
                return parent.descendants.filterIsInstance<RootForTest>().first()
            }
            fun find(label: String): SemanticsNode {
                repeat(30) {
                    frame()
                    root().semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).firstOrNull {
                        it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == label } == true ||
                            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
                    }?.let { return it }
                }
                error("Missing $label")
            }
            fun click(label: String) = check(find(label).config[SemanticsActions.OnClick].action!!.invoke())
            fun gesture(start: Offset, end: Offset = start) {
                val view = root() as View
                val time = SystemClock.uptimeMillis()
                fun send(action: Int, p: Offset, delay: Long) {
                    val event = MotionEvent.obtain(time, time + delay, action, p.x, p.y, 0)
                    view.dispatchTouchEvent(event)
                    event.recycle()
                }
                send(MotionEvent.ACTION_DOWN, start, 0)
                if (start != end) send(MotionEvent.ACTION_MOVE, end, 10)
                send(MotionEvent.ACTION_UP, end, 20)
            }
            fun capture(tag: String) {
                repeat(3) { frame() }
                val view = root() as View
                val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(shot))
                val dir = File("build/image-mark").apply { mkdirs() }
                File(dir, "$tag.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            val preview = activity.getString(R.string.file_preview_zoom)
            find(preview)
            click("圈选")
            val center = find(preview).boundsInRoot.center
            gesture(center - Offset(115f, 68f), center + Offset(115f, 68f))
            find("撤销")
            capture("add")
            click("加入输入栏")
            find("图片 2")
            val circled = draft.images[1]
            assertNotEquals(first.base64, circled.base64)
            click("图片 2")
            val pivot = find(preview).boundsInRoot.center
            gesture(pivot)
            frame()
            gesture(pivot)
            click("画笔")
            val bounds = find(preview).boundsInRoot
            val mid = bounds.center
            val dx = bounds.width * .24f
            gesture(mid + Offset(dx, -70f), mid + Offset(dx, 70f))
            find("撤销")
            capture("edit")
            click("完成")
            find("图片 2")
            assertEquals(2, draft.images.size)
            assertSame(first, draft.images.first())
            assertEquals("看这里", draft.outgoingText(activity))
            val edited = draft.images[1]
            assertNotEquals(circled.base64, edited.base64)
            val bitmap = edited.decodeBitmap()
            assertEquals(600, bitmap.width)
            val x = 300 + (dx * 600 / minOf(bounds.width, bounds.height / 1.5f) / 2.5f).toInt()
            val pixel = bitmap.getPixel(x, 450)
            assertTrue("Zoomed stroke at $x: ${pixel.toUInt().toString(16)}", Color.red(pixel) > Color.green(pixel) + 70)
            assertFalse(edited.thumb.sameAs(circled.thumb))
            click("图片 2")
            find(preview)
            click("完成")
            find("图片 2")
            assertSame(edited, draft.images[1])
        } finally { controller.pause().stop().destroy() }
    }
}
