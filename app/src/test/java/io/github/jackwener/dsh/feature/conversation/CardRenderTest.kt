package io.github.jackwener.dsh.feature.conversation

import android.app.Application
import android.view.MotionEvent
import kotlinx.coroutines.launch
import androidx.compose.foundation.text.contextmenu.data.*
import androidx.compose.foundation.text.contextmenu.provider.*
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.core.view.descendants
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
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN-w390dp-h780dp-xhdpi")
class CommandCopyTest {
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    @Test fun fencedCommandsCopyTheBlockAndTheLongPressedWord() {
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val view = ComposeView(controller.get())
        val clipboard = controller.get().getSystemService(android.content.ClipboardManager::class.java)
        val clock = BroadcastFrameClock()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        val worker = scope.launch { recomposer.runRecomposeAndApplyChanges() }
        view.setParentCompositionContext(recomposer)
        val command = "pkg install -y git unzip"
        val checkVersion = "git --version"
        val reply = "## 安装 Git\n\n在 Termux 执行下面这条。\n\n```bash\n$command\n```\n\n完成后执行。\n\n```bash\n$checkVersion\n```"
        var menu: TextContextMenuData? = null
        val toolbar = object : TextContextMenuProvider {
            override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
                menu = dataProvider.data()
                kotlinx.coroutines.awaitCancellation()
            }
        }
        try {
            controller.get().setContentView(view)
            var permission by mutableStateOf(false)
            var granted: Boolean? = null
            view.setContent {
                DshTheme {
                    CompositionLocalProvider(LocalDensity provides Density(2f), LocalImageDraft provides remember { ComposerState() },
                        LocalTextContextMenuToolbarProvider provides toolbar) {
                        Column(Modifier.fillMaxSize().background(Dsh.colors.bgModule).padding(12.dp)) {
                            if (permission) PermissionCard(PendingPermission("p", "s", "contacts_read", "contacts_read", "读取联系人"),
                                { true }) { granted = it }
                            else ChatSelection { DshMarkdown(reply, chat = true) }
                        }
                    }
                }
            }
            view.createComposition()
            val root = view.getChildAt(0) as RootForTest
            val main = shadowOf(android.os.Looper.getMainLooper())
            fun frame(ms: Long = 80) {
                main.idleFor(Duration.ofMillis(ms))
                clock.sendFrame(android.os.SystemClock.uptimeMillis() * 1_000_000L)
                main.idle()
                view.measure(View.MeasureSpec.makeMeasureSpec(780, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1320, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, 780, 1320)
                root.measureAndLayoutForTest()
            }
            fun nodes(label: String) = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).filter {
                it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == label } == true
            }.sortedBy { it.boundsInRoot.top }
            fun descriptions(label: String) = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).filter {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
            }.sortedBy { it.boundsInRoot.top }
            fun click(label: String, index: Int = 0) {
                check(nodes(label)[index].config[SemanticsActions.OnClick].action!!.invoke())
                frame()
            }
            fun capture(name: String) {
                val bitmap = Bitmap.createBitmap(780, 1320, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                val dir = File("build/card-render").apply { mkdirs() }
                File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            repeat(40) {
                frame()
                if (nodes(command).isEmpty()) Thread.sleep(10)
            }
            fun clip() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
            val secondCopy = checkNotNull(descriptions("复制代码").getOrNull(1))
            check(secondCopy.config[SemanticsActions.OnClick].action!!.invoke())
            frame()
            check(clip() == checkVersion) { "Second block: ${clip()}" }
            click("横滚")
            val copyButton = checkNotNull(descriptions("复制代码").firstOrNull())
            val copyBounds = copyButton.boundsInRoot
            val copyX = copyBounds.center.x
            val copyY = copyBounds.center.y
            fun tapCopy() {
                val downTime = android.os.SystemClock.uptimeMillis()
                fun dispatch(action: Int) {
                    val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
                    val position = MotionEvent.PointerCoords().apply { x = copyX; y = copyY; pressure = 1f }
                    val event = MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), action, 1,
                        arrayOf(pointer), arrayOf(position), 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
                    (root as View).dispatchTouchEvent(event)
                    event.recycle()
                }
                dispatch(MotionEvent.ACTION_DOWN)
                dispatch(MotionEvent.ACTION_UP)
                frame()
            }
            tapCopy()
            check(clip() == command) { "First block: ${clip()}" }
            check(nodes("已复制").isNotEmpty())
            frame(220)
            capture("commands")
            controller.windowFocusChanged(true)
            (root as View).requestFocus()
            frame()
            val bounds = nodes(command).single().boundsInRoot
            val time = android.os.SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
                val position = MotionEvent.PointerCoords().apply {
                    x = bounds.left + bounds.width * 7f / command.length
                    y = bounds.center.y
                    pressure = 1f
                }
                val event = MotionEvent.obtain(time, android.os.SystemClock.uptimeMillis(), action, 1, arrayOf(pointer),
                    arrayOf(position), 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
                (root as View).dispatchTouchEvent(event)
                event.recycle()
            }
            touch(MotionEvent.ACTION_DOWN)
            main.idleFor(Duration.ofMillis(650))
            touch(MotionEvent.ACTION_UP)
            frame(200)
            frame()
            capture("word")
            val copy = checkNotNull(menu).components.filterIsInstance<TextContextMenuItem>().single { it.key == TextContextMenuKeys.CopyKey }
            copy.onClick(object : TextContextMenuSession { override fun close() {} })
            frame()
            check(clip() == "install") { "Selected word: ${clip()}" }
            permission = true
            frame(550)
            frame(500)
            capture("permission")
            click("跳过")
            check(granted == false)
        } finally {
            view.disposeComposition()
            recomposer.cancel()
            worker.cancel()
            controller.pause().stop().destroy()
        }
    }

}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN")
class CardRenderTest {
    @Test fun fileSummariesUseDistinctPathsAndShowOnlyTheSingleFileName() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        fun file(name: String, path: String, field: String = "path"): Block.Tool {
            val args = buildJsonObject { put(field, path) }
            return Block.Tool(name, name, name, args.toString(), args, ToolState.Done, null, null, null, 0, 1)
        }
        val edits = listOf(file("edit", "D:/docs/协作.md"), file("write", "D:\\docs\\协作.md", "file_path"))
        check(ToolPresentation.fileTitle(context, edits) == "已编辑 协作.md")
        val batch = edits + file("file_write", "D:/docs/协作.md\nD:/other/协作.md\nD:/PROJECT.md")
        check(ToolPresentation.fileTitle(context, batch) == "已编辑 3 个文件")
        check(processCounts(batch)[ProcessKind.File] == 3)
        val reads = List(6) { file("read", "./协作.md") }
        check(ToolPresentation.fileTitle(context, reads) == "已读取 协作.md")
        check(ToolPresentation.fileTitle(context, reads + file("file_read", "PROJECT.md")) == "已读取 2 个文件")
        val commands = List(13) { file("bash", "") }
        check(ToolPresentation.groupTitle(context, edits + commands) == "已编辑 1 个文件 · 已运行 13 条命令")
        val calls = List(17) { file("mcp__magpie_artifacts__publish", "") } + List(4) { file("web_search", "") }
        check(ToolPresentation.groupTitle(context, calls) == "已使用 Magpie Artifacts 集成 · 已运行 17 条命令 · 已搜索网页 4 次")
    }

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
                var transcript by mutableStateOf("transcript")
                var about = ""
                var continued = 0
                val expanded = mutableStateMapOf<String, Boolean>()
                var approval by mutableStateOf(false)
                var request by mutableStateOf(0)
                val typing = """{"node":"e391","screen":"main","text":"喜鹊"}"""
                val receipt = """Android screen tool "screen_type" (risk: write, needs unlock) wants to run with $typing"""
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
                                if (transcript.isNotEmpty()) {
                                    val commands = List(6) { call.copy(key = "cmd$it", state = ToolState.Done, endTime = null) }
                                    if (transcript == "interrupted") {
                                        val error = TurnError("engine_lost", "", "PACKAGE_UPDATED", null)
                                        ErrorRow(turn.copy(status = TurnStatus.Failed, error = error), error,
                                            { error("must not replay") }, { about = it }, { continued++ }, retryable = true)
                                        return@Column
                                    }
                                    if (transcript == "delivery") {
                                        RunningIndicator(SessionLive("status", running = true,
                                            assistantPreview = AssistantReplyPreview("a", 1, 1, thinking = true)), null, docked = true)
                                        OutgoingBubble("帮我看看这两张图。", false)
                                        OutgoingBubble("这条消息发送失败了。", true)
                                        ReconnectNotice(Block.Notice("retry", "", LLM_RETRY,
                                            retry = LlmRetry(2, 2, 5, RetryReason.Network))) {}
                                        return@Column
                                    }
                                    if (transcript == "running") {
                                        val live = turn.copy(blocks = listOf(
                                            call.copy(key = "finished", state = ToolState.Done, endTime = 23000),
                                            call.copy(key = "edit", name = "edit", args = buildJsonObject { put("path", "协作.md") }),
                                            call.copy(key = "failed", state = ToolState.Error, error = "exit code: 1"),
                                            call.copy(key = "active", state = ToolState.Running, endTime = null)), status = TurnStatus.Running)
                                        conversationRows(Conversation(listOf(live)), emptyMap()).forEach { row ->
                                            if (row is ConversationRow.Text) DshMarkdown(row.block.text)
                                            else TurnProcessRow(row, "", null, {}) { key, open -> expanded[key] = open }
                                        }
                                        return@Column
                                    }
                                    val history = commands + commands.take(2).map { it.copy(key = "img" + it.key, name = "view_image") } +
                                        Block.Text("a", "我核对了命令记录，接下来检查文件搜索。", false) +
                                        blocks.first() + call.copy(key = "timed", state = ToolState.Done, endTime = 23000) +
                                        Block.Text("b", "文件可以正常打开，返回对话后仍停在刚才的位置。", false)
                                    val example = if (transcript == "live") turn.copy(blocks = listOf(
                                        history[8], commands.first().copy(name = "grep"), commands[1].copy(name = "glob"),
                                        call.copy(arguments = "{}", args = buildJsonObject { put("command", "tail -n 100 logs/" + "service-".repeat(8) + ".log") }),
                                        commands[2].copy(name = "custom_tool"), blocks.first()))
                                    else turn.copy(blocks = history, status = TurnStatus.Completed)
                                    val rows = conversationRows(Conversation(listOf(example)), expanded)
                                    rows.forEach { row ->
                                        if (row is ConversationRow.Text) Column(Modifier.padding(vertical = 8.dp)) {
                                            DshMarkdown(row.block.text)
                                        } else TurnProcessRow(row, "", null, {}) { key, open -> expanded[key] = open }
                                    }
                                    return@Column
                                }
                                if (showShell) {
                                    CodeCard("echo " + "long-output ".repeat(15) + "\nline".repeat(20),
                                        label = "Shell", scrollHorizontally = true, maxHeight = 100.dp,
                                        copyValue = "echo test")
                                    return@Column
                                }
                                blocks.forEach { block ->
                                    TurnProcessRow(ConversationRow.Step(turn, block, live = false, grouped = false), "s", null, {}) { _, _ -> }
                                }
                                Spacer(Modifier.height(24.dp))
                                if (!approval) QuestionCard(qs, { sent++; answer=it }, { error("whole form skipped") })
                                else ApprovalCard(PendingApproval("a$request", "s", "screen_type", null, receipt, typing, Risk.write, true, true,
                                    modelPurpose = if (request == 0) "在模型服务中查找喜鹊网关入口。" else null),
                                    { comment=it;true }) { result=it }
                            }
                        }
                    }
                }
                view.createComposition()
                val root = view.getChildAt(0) as RootForTest
                val main=shadowOf(android.os.Looper.getMainLooper())
                fun layout(ms:Long=50) {
                    main.idleFor(Duration.ofMillis(ms))
                    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, width, height)
                    // The fixed-size host can skip layout while newly composed rows still need a pass.
                    root.measureAndLayoutForTest()
                }
                fun picture(name:String) {
                    val bitmap = Bitmap.createBitmap(width, when (name) { "folded", "live" -> 800; "delivery" -> 540; "transcript" -> 1060; else -> height }, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(bitmap))
                    val folder = File("build/card-render").apply { mkdirs() }
                    File(folder, "$name-$width.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
                layout(510)
                val owner = root.semanticsOwner
                fun all() = owner.getAllSemanticsNodes(mergingEnabled = true)
                fun node(label:String) = all().single { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == label } == true }
                fun click(label:String) {
                    check(node(label).config[SemanticsActions.OnClick].action!!.invoke())
                    layout()
                }
                fun tap(node: SemanticsNode) {
                    val bounds = node.boundsInRoot
                    val x = bounds.center.x
                    val y = bounds.center.y
                    val downTime = android.os.SystemClock.uptimeMillis()
                    fun dispatch(action: Int) {
                        val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
                        val position = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f }
                        val event = MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), action, 1,
                            arrayOf(pointer), arrayOf(position), 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
                        view.dispatchTouchEvent(event)
                        event.recycle()
                    }
                    dispatch(MotionEvent.ACTION_DOWN)
                    dispatch(MotionEvent.ACTION_UP)
                    layout()
                }
                fun verify(label:String) {
                    val l = node("跳过").boundsInRoot
                    val r = node(label).boundsInRoot
                    check(l.right<=r.left && l.left>=0 && r.right<=width && l.center.y==r.center.y)
                }
                fun waitForBody(label: String) {
                    repeat(30) {
                        layout()
                        if (all().any { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { label in it.text } == true }) return
                        Thread.sleep(5)
                    }
                    error("Missing text: $label")
                }
                waitForBody("文件可以正常打开")
                check(all().none { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "以下是正文" } == true })
                picture("folded")
                fun processHeader() = all().single { row ->
                    row.config.contains(SemanticsActions.OnClick) &&
                        row.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith("已完成") } == true
                }
                val header = processHeader()
                check(header.config[SemanticsActions.OnClick].action!!.invoke())
                layout(510)
                check(expanded[processExpansionKey(turn)] == true)
                waitForBody("文件可以正常打开")
                node("以下是正文")
                fun compactRow(title: String): SemanticsNode {
                    val label = owner.getAllSemanticsNodes(mergingEnabled = false).single { candidate ->
                        candidate.config.getOrNull(SemanticsProperties.Text)?.any { it.text == title } == true
                    }
                    val row = generateSequence(label) { it.parent }.first {
                        it.config.getOrNull(SemanticsProperties.Role) == Role.Button &&
                            it.config.getOrNull(SemanticsActions.OnClick)?.action != null
                    }
                    check(row.size.width >= width - 50 && row.size.height in 64..72) {
                        "$title at width $width measured ${row.size}, bounds=${row.boundsInRoot}"
                    }
                    return row
                }
                val groupRow = compactRow("已运行 6 条命令")
                val images = compactRow("已查看 2 张图像")
                val summary = processHeader()
                check(groupRow.boundsInRoot.top - summary.boundsInRoot.bottom in 0f..8f) {
                    "Summary ${summary.boundsInRoot}, commands ${groupRow.boundsInRoot}"
                }
                check(images.boundsInRoot.top == groupRow.boundsInRoot.bottom) {
                    "Commands ${groupRow.boundsInRoot}, images ${images.boundsInRoot}"
                }
                picture("transcript")
                check(groupRow.config[SemanticsActions.OnClick].action!!.invoke())
                layout()
                check(expanded["turn/group/cmd0"] == true)
                check(all().count { row ->
                    row.config.getOrNull(SemanticsProperties.Text)?.any { "tail -n 100 logs/service.log" in it.text } == true
                } == 6)
                picture("group")
                node("命令已在 23s 内运行完成")
                node("已查看 2 张图像")
                waitForBody("文件可以正常打开")
                transcript = "running"
                layout(510)
                for (label in listOf("正在执行 3 条命令", "1 步失败", "编辑", "正在运行命令", "失败")) check(all().any {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> label in text.text } == true
                })
                picture("running")
                transcript = "delivery"
                layout(510)
                node("正在思考")
                click("正在重新连接 2/5")
                node("与模型服务的连接中断了。")
                for (label in listOf("正在发送", "发送失败")) check(all().any {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
                })
                picture("delivery")
                transcript = "interrupted"
                layout(510)
                node("应用更新中断了本轮任务")
                picture("interrupted")
                click("重试")
                click("提出优化")
                check(continued == 1 && about == "About")
                click("查看详情")
                val dialog = checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
                check(dialog.isShowing)
                val dialogRoot = (dialog.window!!.decorView as android.view.ViewGroup).descendants
                    .filterIsInstance<RootForTest>().first()
                val labels = dialogRoot.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
                check(labels.any { "PACKAGE_UPDATED" in it } && labels.containsAll(listOf("导出到文件", "复制", "分享", "关闭"))) { labels }
                check(all().none { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "导出到文件" } == true })
                controller.get().onBackPressedDispatcher.onBackPressed()
                layout(150)
                transcript = "live"
                layout(510)
                waitForBody("对照下载进度与通知栏")
                picture("live")
                transcript = ""
                layout(510)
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
                node("操作需确认")
                node("模型目的 · 在模型服务中查找喜鹊网关入口。")
                node("请求操作 · 手机主屏 · 输入“喜鹊”")
                val left = node("本轮允许").boundsInRoot
                val right = node("本次允许").boundsInRoot
                check(left.right <= right.left && right.right <= width && left.center.y == right.center.y)
                check(all().none { it.config.getOrNull(SemanticsProperties.Text)?.any { t ->
                    "本对话允许" in t.text || "screen_type" in t.text || "e391" in t.text } == true })
                click("本轮允许")
                check(result == ApprovalOutcome.AllowTurn)
                request++
                layout(510)
                node("请求操作 · 手机主屏 · 输入“喜鹊”")
                check(all().none { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> "模型目的" in t.text } == true })
                picture("fallback")
                click("本次允许")
                check(result == ApprovalOutcome.AllowOnce)
                request++
                result = null
                layout(510)
                val input=all().single { it.config.contains(SemanticsActions.SetText) }
                check(input.config[SemanticsActions.SetText].action!!.invoke(androidx.compose.ui.text.AnnotatedString("先跳过这一步")))
                layout()
                picture("comment")
                val send = all().single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("发送并跳过") == true }
                check(send.config[SemanticsActions.OnClick].action!!.invoke())
                layout()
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
