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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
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
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.session.CanvasElement
import io.github.jackwener.dsh.core.session.CanvasRegion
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
            lateinit var commands: List<ComposerCommand>
            var boards by mutableStateOf(false)
            var editing by mutableStateOf(false)
            var opened: String? = null
            val left = CanvasElement("a", "shape", width = 136f, height = 64f, text = "草图", color = "accent")
            val flow = CanvasRegion(2, "把草图整理成流程图", listOf(left,
                left.copy(id = "b", x = 218f, text = "流程图", color = "success"),
                CanvasElement("ab", "arrow", from = "a", to = "b")), 0)
            var board by mutableStateOf(flow)
            var boardRunning by mutableStateOf(false)
            val host = ComposeView(activity)
            activity.setContentView(host)
            host.setContent {
                DshTheme {
                    CompositionLocalProvider(LocalImageDraft provides draft, LocalBoard provides { opened = it }) {
                        commands = drawingCommands(draft) {}
                        if (editing) BoardEditor(draft, "flow", board, { true }, boardRunning) { editing = false }
                        else if (boards) {
                            Column(Modifier.fillMaxSize().background(Dsh.colors.bgBase).padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                UserBubble(boardMessage(boardPatch("flow", board, listOf(left)), "把两个步骤连起来"),
                                    Modifier.fillMaxWidth(.82f).align(androidx.compose.ui.Alignment.End)) {}
                                BoardMessageCard("flow", board.fallback, board)
                                BoardSection(mapOf("flow" to board)) { opened = it }
                            }
                        }
                        else if (external) PreviewBitmapLightbox(source.asImageBitmap()) { external = false }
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
            click("形状")
            capture("shapes")
            click("圈选")
            repeat(3) { frame() }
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
            assertEquals(listOf("绘画", "协作画布"), commands.map { it.label })
            commands.last().run()
            assertEquals("", opened)
            opened = null
            commands.first().run()
            val paper = find(preview).boundsInRoot.center
            gesture(paper - Offset(130f, 0f), paper + Offset(130f, 0f))
            find("撤销")
            click("橡皮擦")
            assertTrue(find("橡皮擦").config[SemanticsProperties.Selected])
            gesture(paper - Offset(0f, 60f), paper + Offset(0f, 60f))
            click("画笔")
            frame()
            // Draw a roof over the erased span, keeping the centre white in the exported image.
            gesture(paper - Offset(130f, 0f), paper - Offset(0f, 120f))
            gesture(paper - Offset(0f, 120f), paper + Offset(130f, 0f))
            gesture(paper - Offset(106f, 0f), paper + Offset(-106f, 156f))
            gesture(paper + Offset(106f, 0f), paper + Offset(106f, 156f))
            gesture(paper + Offset(-106f, 156f), paper + Offset(106f, 156f))
            click("橙色")
            click("形状")
            click("圈选")
            repeat(4) { frame() }
            gesture(paper + Offset(88f, -240f), paper + Offset(192f, -136f))
            click("画笔")
            repeat(2) { frame() }
            capture("drawing")
            click("加入输入栏")
            find("图片 2")
            assertEquals(3, draft.images.size)
            assertTrue(draft.components.isEmpty())
            val result = draft.images.last().decodeBitmap()
            assertTrue(Color.red(result.getPixel(result.width / 2, result.height / 2)) > 200)
            assertTrue(Color.red(result.getPixel(result.width * 4 / 10, result.height / 2)) < 80)
            boards = true
            click("把两个步骤连起来")
            assertEquals("flow", opened)
            opened = null
            capture("board")
            click("收起协作画布")
            repeat(4) { frame() }
            click("收起协作画布")
            repeat(4) { frame() }
            assertNull(opened)
            click(flow.fallback)
            assertEquals("flow", opened)
            click("我的草稿")
            assertEquals("", opened)
            click("展开协作画布")
            repeat(4) { frame() }
            click("展开协作画布")
            repeat(4) { frame() }
            click(flow.fallback)
            assertEquals("flow", opened)
            editing = true
            find("交给 AI")
            capture("editor")
            click("加入输入栏")
            find("把两个步骤连起来")
            assertEquals(4, draft.images.size)
            assertNull(draft.images.last().boardId)
            assertTrue(draft.components.isEmpty())
            repeat(10) { frame() }
            editing = true
            repeat(4) { frame() }
            boardRunning = true
            val aiFirst = flow.elements.map { if (it.id == "a") it.copy(text = "AI 第一步") else it }
            board = flow.copy(revision = 3, elements = aiFirst)
            repeat(4) { frame() }
            board = flow.copy(revision = 4, elements = aiFirst.map { if (it.id == "a") it.copy(text = "AI 第二步") else it })
            repeat(4) { frame() }
            boardRunning = false
            repeat(4) { frame() }
            click("撤销")
            repeat(2) { frame() }
            val boardPrefs = activity.getSharedPreferences("board-drafts", 0)
            assertTrue(boardPrefs.getString("chat/flow", "<empty>"), boardPrefs.getString("chat/flow", "").orEmpty().contains("草图"))
            assertFalse(boardPrefs.getString("chat/flow", "").orEmpty().contains("AI 第二步"))
            click("重做")
            repeat(2) { frame() }
            assertTrue(boardPrefs.getString("chat/flow", "").orEmpty().contains("AI 第二步"))
            click("交给 AI")
            find("希望 AI 怎么修改？")
            click("加入输入栏")
            find("把两个步骤连起来")
            assertEquals("flow", draft.components.single().boardId)
            assertEquals(4, draft.images.size)
            assertEquals("看这里", draft.text)
        } finally { controller.pause().stop().destroy() }
    }
}
