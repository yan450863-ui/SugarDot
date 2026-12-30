package io.github.jackwener.dsh.feature.conversation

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
import androidx.compose.ui.semantics.*
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*
import io.github.jackwener.dsh.core.model.*
import java.io.File
import java.time.Duration
import kotlinx.serialization.json.*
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
class CardRenderTest {
    @Test fun narrowAndRegularCardsSkipOneQuestionAndNeverApproveAComment() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val accessibility = shadowOf(controller.get().getSystemService(android.view.accessibility.AccessibilityManager::class.java))
        // Test the static reduced-motion layout without continuously advancing the animation clock.
        accessibility.setTouchExplorationEnabled(true)
        try {
            for (width in listOf(780, 640)) {
                val height = 1580
                val view = ComposeView(controller.get())
                controller.get().setContentView(view)
                val qs = PendingQuestion("request", "session", listOf("先排查哪一处？","需要什么结果？","是否需要总结？").mapIndexed { i, title ->
                    PendingQuestion.Question("q$i", null, title, null, listOf("通知进度刷新", "后台下载服务").map { PendingQuestion.Option(it,null) }, false)
                })
                val args = buildJsonObject { put("command", "tail -n 100 logs/service.log") }
                val call = Block.Tool("c", "call", "bash", args.toString(), args, ToolState.Running,null,null,null,0,null)
                val blocks = listOf(Block.Reasoning("r", "对照下载进度与通知栏", 1200), call.copy(key="c0",name="read",state=ToolState.Done,endTime=700), call)
                val turn = Turn("turn", 1, null, blocks, 0, null, TurnStatus.Running, null, Usage())
                var approval by mutableStateOf(false)
                var showShell by mutableStateOf(false)
                var sent = 0
                var answer: Map<String,Pair<List<String>,String?>>? = null
                var result: ApprovalOutcome? = null
                var comment = ""
                view.setContent {
                    DshTheme {
                        CompositionLocalProvider(LocalDensity provides Density(2f, if(width == 640) 1.3f else 1f),
                            LocalDshColors provides if (width == 640) NightSugar else SugarDsh) {
                            Column(Modifier.fillMaxSize().background(Dsh.colors.bgModule).padding(12.dp)) {
                                if (showShell) {
                                    CodeCard("echo " + "long-output ".repeat(15) + "\nline".repeat(20),
                                        label = "Shell", scrollHorizontally = true, maxHeight = 100.dp,
                                        copyValue = "echo test")
                                    return@Column
                                }
                                TurnProcessRow(ConversationRow.Header(turn, false, blocks),
                                    SessionLive("s", running = true, question = qs), true, null, false, {}, {})
                                Spacer(Modifier.height(24.dp))
                                if (!approval) QuestionCard(qs, { sent++; answer=it }, { error("whole form skipped") })
                                else ApprovalCard(PendingApproval("a", "s", "bash", null, null, args.toString(), Risk.sensitive, false),
                                    PermissionPreset.Ask, { comment=it;true }) { result=it }
                            }
                        }
                    }
                }
                view.createComposition()
                val main=shadowOf(android.os.Looper.getMainLooper())
                fun layout(ms:Long=50) {
                    main.idleFor(Duration.ofMillis(ms))
                    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, width, height)
                }
                fun picture(name:String) {
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(bitmap))
                    val folder = File("build/card-render").apply { mkdirs() }
                    File(folder, "$name-$width.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
                layout(510)
                val owner = (view.getChildAt(0) as RootForTest).semanticsOwner
                fun all() = owner.getAllSemanticsNodes(mergingEnabled = true)
                fun node(label:String) = all().single { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == label } == true }
                fun click(label:String) {
                    check(node(label).config[SemanticsActions.OnClick].action!!.invoke())
                    layout()
                }
                fun verify(label:String) {
                    val l = node("跳过").boundsInRoot
                    val r = node(label).boundsInRoot
                    println("$width $label $l $r")
                    check(l.right<=r.left && l.left>=0 && r.right<=width && l.center.y==r.center.y)
                }
                picture("first")
                verify("下一题")
                click("跳过")
                check(sent==0)
                picture("second")
                verify("下一题")
                click("通知进度刷新")
                click("上题")
                click("后台下载服务")
                click("下一题")
                click("下一题")
                verify("提交")
                click("跳过")
                check(sent == 1)
                val submitted = checkNotNull(answer)
                check(submitted.getValue("q0").first == listOf("后台下载服务"))
                check(submitted.getValue("q1").first == listOf("通知进度刷新"))
                check(submitted.getValue("q2").first.isEmpty())
                approval=true
                layout(510)
                picture("approval")
                val input=all().single { it.config.contains(SemanticsActions.SetText) }
                check(input.config[SemanticsActions.SetText].action!!.invoke(androidx.compose.ui.text.AnnotatedString("先跳过这一步")))
                layout()
                picture("comment")
                check(all().none { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text=="允许一次" }==true })
                click("发送并跳过")
                check(comment=="先跳过这一步" && result==null)
                showShell = true
                layout()
                picture("shell")
                val copy = all().single { it.config.contains(SemanticsActions.OnClick) &&
                    it.config.contains(SemanticsProperties.ContentDescription) }
                check(copy.config[SemanticsActions.OnClick].action!!.invoke())
                val clipboard = controller.get().getSystemService(android.content.ClipboardManager::class.java)
                check(clipboard.primaryClip?.getItemAt(0)?.text.toString() == "echo test")
                view.disposeComposition()
            }
        } finally {
            accessibility.setTouchExplorationEnabled(false)
            controller.pause().stop().destroy()
        }
    }
}
