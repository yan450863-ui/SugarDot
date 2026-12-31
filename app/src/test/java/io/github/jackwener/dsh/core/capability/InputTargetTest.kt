package io.github.jackwener.dsh.core.capability

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Point
import android.graphics.Rect
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.SurroundingText
import android.text.InputType
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.platform.DeviceShell
import io.github.jackwener.dsh.core.platform.ShellAccess
import io.github.jackwener.dsh.core.platform.ShizukuShell
import io.github.jackwener.dsh.core.platform.adb.LocalAdb
import io.github.jackwener.dsh.service.DshAccessibilityService
import io.github.jackwener.dsh.service.DshInputMethodService
import io.github.jackwener.dsh.service.ScreenSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class InputTargetTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val pkg = "com.tencent.mm"
    private fun node(label: String = "", left: Int = 100) = AccessibilityNodeInfo.obtain(View(app)).apply {
        packageName = pkg
        isEditable = label.isEmpty()
        isEnabled = true
        isVisibleToUser = true
        isClickable = true
        text = label
        setBoundsInScreen(Rect(left, 500, left + 100, 560))
    }

    private fun page(vararg nodes: AccessibilityNodeInfo) = ScreenSnapshot(7, nodes.first().packageName.toString(),
        nodes.map { UiElement("View", null, null, null, 0, 0) }, nodes.toList(), nodes.first().windowId)

    @Test fun soleFocusedAndExplicitTargets() {
        val a = node()
        val b = node(left = 250)
        assertSame(a, (page(a).inputTarget(app.packageName) as InputTarget.Editor).node)
        assertEquals(InputTarget.Ambiguous, page(a, b).inputTarget(app.packageName))
        b.isFocused = true
        assertSame(b, (page(a, b).inputTarget(app.packageName) as InputTarget.Editor).node)
        assertSame(a, (page(a, b).inputTarget(app.packageName, a) as InputTarget.Editor).node)
        assertEquals(InputTarget.Missing, page(a, b).inputTarget(app.packageName, node("发送")))
    }

    @Test fun ocrMustBeInsideExactlyOneEditor() {
        val a = node()
        val b = node(left = 150)
        fun at(x: Int) = page(a, b).inputTarget(app.packageName, ocr = Point(x, 520))
        assertSame(a, (at(100) as InputTarget.Editor).node)
        assertEquals(InputTarget.Ambiguous, at(150))
        assertSame(b, (at(200) as InputTarget.Editor).node)
        assertEquals(InputTarget.Missing, at(250))
    }

    @Test fun disabledForeignAndOwnAppAreExcluded() {
        val a = node().apply { isEnabled = false }
        val b = node().apply { packageName = "another.app" }
        assertEquals(InputTarget.Missing, page(a, b).inputTarget(app.packageName))
        assertEquals(InputTarget.WindowChanged, page(a).inputTarget(pkg))
        assertEquals(InputTarget.WindowChanged, ScreenSnapshot(7, pkg, emptyList(), emptyList()).inputTarget(app.packageName))
        assertEquals(InputTarget.WindowChanged, page(node().apply { packageName = "com.android.systemui" }).inputTarget(app.packageName))
        a.isEnabled = true
        a.isPassword = true
        assertTrue((page(a).inputTarget(app.packageName) as InputTarget.Editor).node.isPassword)
    }

    @Test fun visualComposerRequiresTheRightRowAndExactMessage() {
        fun line(text: String, x: Int, y: Int) = OcrLine(text, x, y, Rect(x-25,y-14,x+25,y+14))
        val lines = listOf(line("文件传输助手", 360, 92), line("678", 185, 930), line("发送", 650, 930))
        fun check(sample: List<OcrLine> = lines, body: String = "678", y: Int = 930) =
            VisualChat.check(sample, 720, 1560, 650, y, body, "微信", "在后台打开微信，给文件传输助手发送678")
        assertNull(check())
        assertSame(lines[1], VisualChat.composer(lines, 720, 1560))
        assertNull(VisualChat.composer(lines + lines[1], 720, 1560))
        assertNull(VisualChat.composer(lines.dropLast(1), 720, 1560))
        assertNull(check(lines + line("话音", 85, 935)))
        assertNull(check(lines.toMutableList().apply { set(1, line("678|", 195, 930)) }))
        assertEquals(DirectMessage.Issue.DRAFT, check(lines + line("其他", 321, 930)))
        assertEquals(DirectMessage.Issue.DRAFT, check(body = "679"))
        assertEquals(DirectMessage.Issue.BUTTON_POSITION, check(y = 331))
        assertEquals(DirectMessage.Issue.BUTTON, check(lines + lines.last()))
        assertEquals(DirectMessage.Issue.RECIPIENT, check(listOf(line("其他联系人", 300, 91)) + lines.drop(1)))
        assertNull(AgentScreen.gestureCommand(0, 1, 2, 1, 2, 0))
        assertEquals("input -d 7 swipe 5 10 30 41 300", AgentScreen.gestureCommand(7,5,10,30,41,300))
    }

    @Test fun voiceSwitchRequiresOneAlignedButtonInSameApp() {
        val voice = node("可按住转文字")
        val key = node("键盘", 0)
        fun choose(vararg buttons: AccessibilityNodeInfo) = page(voice, *buttons).inputTarget(app.packageName)
        assertSame(key, (choose(key) as InputTarget.Keyboard).node)
        voice.text = "按住转文字"
        assertEquals(InputTarget.Voice, choose())
        assertSame(key, (choose(key) as InputTarget.Keyboard).node)
        voice.text = "按住 说话"
        assertEquals(InputTarget.Voice, choose(node("发送", 0)))
        assertEquals(InputTarget.Voice, choose(key, node("切换键盘", 0)))
        assertEquals(InputTarget.Voice, choose(node("键盘", 300)))
        key.isClickable = false
        assertEquals(InputTarget.Voice, choose(key))
        key.isClickable = true
        key.packageName = "another.app"
        assertEquals(InputTarget.Voice, choose(key))
        voice.packageName = "another.app"
        assertSame(key, (choose(key) as InputTarget.Keyboard).node)
    }

    private fun withEditor(displayId: Int = 7, check: suspend (TextInput, DshAccessibilityService, AccessibilityNodeInfo) -> Unit) = runBlocking {
        val service = DshAccessibilityService()
        ReflectionHelpers.setField(service, "mBase", app)
        val editor = node()
        val window = AccessibilityWindowInfo.obtain()
        shadowOf(window).apply {
            setId(41)
            setFocused(true)
            setDisplayId(displayId)
            setType(AccessibilityWindowInfo.TYPE_APPLICATION)
            setRoot(editor)
        }
        shadowOf(editor).setAccessibilityWindowInfo(window)
        shadowOf(service).setWindowsOnDisplay(displayId, listOf(window))
        if (displayId != 0) {
            val main = AccessibilityWindowInfo.obtain()
            shadowOf(main).apply {
                setId(1)
                setDisplayId(0)
                setType(AccessibilityWindowInfo.TYPE_APPLICATION)
                setFocused(true)
                setRoot(node("前台").apply { packageName = "main.app" })
            }
            shadowOf(service).setWindowsOnDisplay(0, listOf(main))
        }
        val input = TextInput(app, DeviceShell(ShizukuShell(app, ShellAccess(app)), LocalAdb(app)))
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("test", "前台"))
        var clipChanges = 0
        clipboard.addPrimaryClipChangedListener { clipChanges++ }
        ReflectionHelpers.setStaticField(DshAccessibilityService::class.java, "instance", service)
        try {
            check(input, service, editor)
            assertEquals(0, clipChanges)
            assertEquals("前台", clipboard.primaryClip!!.getItemAt(0).text.toString())
        } finally {
            ReflectionHelpers.setStaticField(DshAccessibilityService::class.java, "instance", null)
        }
    }

    private val info = EditorInfo().apply { packageName = pkg; inputType = InputType.TYPE_CLASS_TEXT }
    private val owner = BackgroundIme.Owner(7, 41, pkg)

    private fun bind(service: DshAccessibilityService, read: () -> String, commit: (String) -> Unit): BackgroundIme {
        val ime = BackgroundIme(owner, info, "a11y_ime", { true }, {
            val s = read()
            SurroundingText(s, s.length, s.length, 0)
        }, { _, _ -> fail("Unexpected selection") }, commit)
        ReflectionHelpers.setField(service, "backgroundIme", ime)
        return ime
    }

    @Test fun rejectedNodeUsesOnlyTheBoundConnection() = withEditor { input, service, editor ->
        editor.isFocused = true
        editor.text = "旧"
        shadowOf(editor).setOnPerformActionListener { _, _ -> false }
        var writes = 0
        bind(service, { editor.text.toString() }) { writes++; editor.text = editor.text.toString() + it }
        assertNull(input.type(service, editor, "草稿", true, 7) { false })
        assertEquals("旧草稿", input.type(service, editor, "草稿", true, 7) { true }?.fieldText)
        assertEquals(1, writes)
        shadowOf(editor).setOnPerformActionListener { _, _ -> editor.text = "部分"; false }
        assertNull(input.type(service, editor, "更多", true, 7) { true })
        assertEquals(1, writes)
    }

    @Test fun focusChangeCannotReusePreviousFieldConnection() = withEditor { input, service, editor ->
        bind(service, { "" }) { fail("Previous field must never receive the new draft") }
        shadowOf(editor).setOnPerformActionListener { action, _ ->
            if (action == AccessibilityNodeInfo.ACTION_FOCUS) editor.isFocused = true
            action == AccessibilityNodeInfo.ACTION_FOCUS
        }
        assertNull(input.type(service, editor, "123", false, 7) { true })
        assertTrue(editor.isFocused)
    }

    @Test fun noNodeDraftIsVerifiedOnceAndNeverOverwritten() = withEditor { _, service, editor ->
        editor.isEditable = false
        var draft = ""
        var writes = 0
        val ime = bind(service, { draft }) { writes++; draft += it }
        suspend fun write(text: String, append: Boolean = false) = ime.write(service, owner, text, append, null, null) { true }
        assertEquals("123", write("123")?.fieldText)
        assertEquals("123", write("123")?.fieldText)
        assertNull(write("覆盖"))
        assertEquals("123🌿", write("🌿", true)?.fieldText)
        assertEquals(2, writes)
        val partial = bind(service, { draft }) { writes++; draft += it.take(1) }
        assertNull(requireNotNull(partial.write(service, owner, "文字", true, null, null) { true }).fieldText)
        assertEquals(3, writes)
    }

    @Test fun mainWindowCanLoseFocusDuringBackgroundEditing() = withEditor { _, service, _ ->
        val main = service.windowsOnAllDisplays.get(0).single()
        shadowOf(main).setFocused(false)
        shadowOf(service).setWindowsOnDisplay(0, listOf(main))
        assertEquals(owner, BackgroundIme.owner(service, info))
        shadowOf(service).setWindowsOnDisplay(0, emptyList())
        assertNull(BackgroundIme.owner(service, info))
    }

    @Test fun wrongDisplayWindowPackageAndExpiredSessionCannotWrite() = withEditor { _, service, editor ->
        val ime = bind(service, { "" }) { fail("Must not write") }
        assertEquals(owner, BackgroundIme.owner(service, info))
        for (target in listOf(owner.copy(display = 0), owner.copy(window = 2), owner.copy(pkg = "other")))
            assertNull(ime.write(service, target, "123", false, null, null) { true })
        var checks = 0
        assertNull(ime.write(service, owner, "123", false, null, null) { ++checks == 1 })
        assertNull(ime.write(service, owner, "验证码", false, null, null) { true })
        info.hintText = "Verification code"
        assertNull(BackgroundIme.owner(service, info))
        info.hintText = null
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertNull(BackgroundIme.owner(service, info))
        info.inputType = InputType.TYPE_CLASS_TEXT
        ReflectionHelpers.setField(service, "backgroundIme", null)
        assertNull(ime.write(service, owner, "123", false, null, null) { true })
        editor.packageName = "main.app"
        info.packageName = "main.app"
        assertNull(BackgroundIme.owner(service, info))
    }

    @Test fun finishedDshEditorCannotCommitOrSubmit() {
        val ime = DshInputMethodService()
        ReflectionHelpers.setField(ime, "editor", info)
        ime.onFinishInput()
        assertNull(ReflectionHelpers.getField<EditorInfo?>(ime, "editor"))
        assertFalse(ime.commit("123", false))
        assertFalse(ime.editorAction(false))
    }

    @Test fun agentDisplayWritesDraftWithoutFocusPasteOrKeys() = withEditor { input, service, editor ->
        shadowOf(editor).setOnPerformActionListener { action, args ->
            assertEquals(AccessibilityNodeInfo.ACTION_SET_TEXT, action)
            editor.text = args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)
            true
        }
        assertEquals("测试🌿", input.type(service, editor, "测试🌿", false, 7)?.fieldText)
        assertEquals("测试🌿\n第二行", input.type(service, editor, "\n第二行", true, 7)?.fieldText)
        shadowOf(editor).setOnPerformActionListener { _, _ -> false }
        assertNull(input.type(service, editor, "abc", false, 7))
        assertNull(input.type(service, editor, "中文", false, 7))
        editor.isPassword = true
        assertNull(input.type(service, editor, "private", false, 7))
        assertEquals(List(4) { AccessibilityNodeInfo.ACTION_SET_TEXT }, shadowOf(editor).performedActions)
    }

    @Test fun acceptedButUnchangedOnAgentDisplayNeverRetries() = withEditor { input, service, editor ->
        editor.text = "旧"
        shadowOf(editor).setOnPerformActionListener { _, _ -> true }
        assertEquals("unchanged", input.type(service, editor, "旧", false, 7)?.method)
        val result = requireNotNull(input.type(service, editor, "草稿", false, 7))
        assertEquals("旧", result.fieldText)
        assertFalse(TextInput.exactReadback("草稿", result.fieldText))
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_SET_TEXT), shadowOf(editor).performedActions)
    }

    @Test fun partialWritesStopOnBothDisplays() {
        for (display in listOf(7, 0)) withEditor(display) { input, service, editor ->
            editor.text = "旧"
            shadowOf(editor).setOnPerformActionListener { _, _ -> editor.text = "草"; true }
            val result = requireNotNull(input.type(service, editor, "草稿", false, display))
            assertNull(result.fieldText)
            assertEquals("草", editor.text.toString())
            assertEquals(listOf(AccessibilityNodeInfo.ACTION_SET_TEXT), shadowOf(editor).performedActions)
        }
    }
}
