package io.github.jackwener.dsh.core.capability

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Point
import android.graphics.Bitmap
import io.github.jackwener.dsh.core.capability.tools.ScreenTools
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

    @Test fun editorShapeRejectsBlankMovedAndOffScreenTargets() {
        val image = Bitmap.createBitmap(192, 256, Bitmap.Config.ARGB_8888)
        fun shape() = ScreenTools.editorShape(image, 90, 200)
        assertNull(shape())
        for (x in 20..164) for (y in 190..210) image.setPixel(x, y, -1)
        val saved = shape()
        assertNotNull(saved)
        image.setPixel(90, 50, -1)
        assertEquals(saved, shape())
        assertNotEquals(saved, ScreenTools.editorShape(image, 90, 187))
        assertNull(ScreenTools.editorShape(image, -1, 200))
        assertNull(ScreenTools.editorShape(image, 90, image.height))
    }

    @Test fun screenshotIgnoresCaretAndDistantChangesButStopsOnMovedRow() {
        val old = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val now = old.copy(Bitmap.Config.ARGB_8888, true)!!
        for (y in 0..63) now.setPixel(32, y, -1)
        for (x in 0..63) now.setPixel(x, 0, -1)
        assertTrue(ScreenTools.sameRegion(old, now, 32, 32))
        for (y in 26..38) for (x in 24..40) now.setPixel(x, y, -1)
        assertFalse(ScreenTools.sameRegion(old, now, 32, 32))
    }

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

    private fun withEditor(displayId: Int = 7, expectedClipChanges: Int = 0, check: suspend (TextInput, DshAccessibilityService, AccessibilityNodeInfo) -> Unit) = runBlocking {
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
            assertEquals(expectedClipChanges, clipChanges)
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
        assertNotNull(input.type(service, editor, "草稿", true, 7) { true })
        assertEquals("旧草稿", editor.text.toString())
        assertEquals(1, writes)
        shadowOf(editor).setOnPerformActionListener { _, _ -> editor.text = "部分"; false }
        assertNull(requireNotNull(input.type(service, editor, "更多", true, 7) { true }).fieldText)
        assertEquals(1, writes)
    }

    @Test fun wrongDraftInSameWindowCannotBeReplaced() = withEditor { _, service, _ ->
        val ime = bind(service, { "另一个草稿" }) { fail() }
        assertNull(ime.write(service, owner, "123", false, "旧") { true })
    }

    @Test fun actionOnlyNodesAreDiscoveredAndWrittenWithoutFocusOnBothScreens() {
        for (display in listOf(0, 7)) withEditor(display) { input, service, editor ->
            editor.isEditable = false
            editor.isClickable = false
            editor.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT)
            val page = service.snapshot(display)
            assertTrue(page.elements.single().editable)
            assertEquals(editor, (page.inputTarget(app.packageName) as InputTarget.Editor).node)
            shadowOf(editor).setOnPerformActionListener { action, args ->
                assertEquals(AccessibilityNodeInfo.ACTION_SET_TEXT, action)
                editor.text = args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)
                true
            }
            assertEquals("草稿", input.type(service, editor, "草稿", false, display)?.fieldText)
            assertFalse(editor.isFocused)
        }
    }

    @Test fun liveImeWorksWithoutFieldFocusAndReusesVerifiedMethodOnBothScreens() {
        for (display in listOf(0, 7)) withEditor(display) { input, service, editor ->
            val window = service.windowsOnAllDisplays.get(display).single()
            shadowOf(window).setFocused(false)
            shadowOf(service).setWindowsOnDisplay(display, listOf(window))
            shadowOf(editor).setOnPerformActionListener { action, _ ->
                assertEquals(AccessibilityNodeInfo.ACTION_SET_TEXT, action)
                false
            }
            var writes = 0
            val ime = BackgroundIme(owner.copy(display = display), info, "a11y_ime", { true }, {
                val value = editor.text.toString()
                SurroundingText(value, value.length, value.length, 0)
            }, { _, _ -> fail() }, { writes++; editor.text = editor.text.toString() + it })
            ReflectionHelpers.setField(service, "backgroundIme", ime)
            assertEquals("第一", input.type(service, editor, "第一", false, display) { true }?.fieldText)
            assertEquals("第一行", input.type(service, editor, "行", true, display, preferred = "a11y_ime") { true }?.fieldText)
            assertEquals(listOf(AccessibilityNodeInfo.ACTION_SET_TEXT), shadowOf(editor).performedActions)
            assertEquals(2, writes)
            assertFalse(editor.isFocused)
        }
    }

    @Test fun savedPasteUsesNodeDirectlyAndRestoresClipboard() = withEditor(0, expectedClipChanges = 2) { input, service, editor ->
        editor.isEditable = false
        editor.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_PASTE)
        shadowOf(editor).setOnPerformActionListener { action, _ ->
            assertEquals(AccessibilityNodeInfo.ACTION_PASTE, action)
            editor.text = app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text
            true
        }
        assertEquals("直接粘贴", input.type(service, editor, "直接粘贴", false, preferred = "paste")?.fieldText)
        assertFalse(editor.isFocused)
    }

    @Test fun savedKeysBypassRejectedNodeOnAgentDisplay() = withEditor { input, service, editor ->
        val result = input.type(service, editor, "abc", false, 7, keys = { editor.text = "abc"; true },
            preferred = "display_keys") { true }
        assertEquals("abc", result?.fieldText)
        assertTrue(shadowOf(editor).performedActions.isEmpty())
    }

    @Test fun hiddenEditorOnEitherScreenUsesLiveChannelOnce() {
        for (display in listOf(0, 7)) withEditor(display) { _, service, editor ->
            editor.isEditable = false
            val target = owner.copy(display = display)
            var draft = ""
            var writes = 0
            val ime = BackgroundIme(target, info, "a11y_ime", { true }, {
                SurroundingText(draft, draft.length, draft.length, 0)
            }, { _, _ -> fail() }, { writes++; draft = it })
            ReflectionHelpers.setField(service, "backgroundIme", ime)
            assertSame(ime, BackgroundIme.connected(service, target, "dsh_ime"))
            assertNull(BackgroundIme.connected(service, target.copy(window = 1)))
            val current = requireNotNull(BackgroundIme.connected(service, target, "a11y_ime"))
            assertEquals("搜索", current.write(service, target, "搜索", false) { true }?.fieldText)
            assertEquals(1, writes)
            assertTrue(shadowOf(editor).performedActions.isEmpty())
        }
    }

    @Test fun noNodeReplacementAndAppendAreReadBackOnce() = withEditor { _, service, editor ->
        editor.isEditable = false
        var value = "旧"
        var start = 1
        val writes = mutableListOf<String>()
        val ime = BackgroundIme(owner, info, "a11y_ime", { true }, {
            SurroundingText(value, start, value.length, 0)
        }, { a, _ -> start = a }, {
            writes.add(it)
            value = value.take(start) + it
            start = value.length
        })
        ReflectionHelpers.setField(service, "backgroundIme", ime)
        repeat(2) { assertEquals("新67890", ime.write(service, owner, "新67890", false) { true }?.fieldText) }
        assertEquals("新67890🌿", ime.write(service, owner, "🌿", true) { true }?.fieldText)
        assertEquals(listOf("新67890", "🌿"), writes)
    }

    @Test fun noNodePartialOrLostConnectionNeverRetries() = withEditor { _, service, _ ->
        for (lost in listOf(false, true)) {
            var writes = 0
            val ime = bind(service, { if (writes == 0) "" else "草" }) {
                writes++
                if (lost) ReflectionHelpers.setField(service, "backgroundIme", null)
            }
            assertNull(requireNotNull(ime.write(service, owner, "草稿", false) { true }).fieldText)
            assertEquals(1, writes)
        }
    }

    @Test fun delayedReadbackDoesNotRepeatCommit() = withEditor { _, service, _ ->
        var reads = 0
        var writes = 0
        val ime = bind(service, { if (++reads < 3) "" else "123" }) { writes++ }
        assertEquals("123", ime.write(service, owner, "123", false) { true }?.fieldText)
        assertEquals(1, writes)
    }

    @Test fun delayedInitialDraftAndSelectionNeverRepeatAnEdit() = withEditor { _, service, _ ->
        var reads = 0
        var selections = 0
        var writes = 0
        var value = "旧"
        val ime = BackgroundIme(owner, info, "a11y_ime", { true }, {
            when (++reads) {
                1 -> null
                2, 3 -> SurroundingText(value, 1, 1, 0)
                else -> SurroundingText(value, 0, value.length, 0)
            }
        }, { _, _ -> selections++ }, { writes++; value = it })
        ReflectionHelpers.setField(service, "backgroundIme", ime)
        assertEquals("新", ime.write(service, owner, "新", false) { true }?.fieldText)
        assertEquals(1, selections)
        assertEquals(1, writes)
        assertNull(ime.write(service, owner, "其他", false, original = "") { true })
        assertEquals(1, writes)
    }

    @Test fun unreadableOrUnselectedDraftIsNotOverwritten() = withEditor { _, service, _ ->
        for (value in listOf(null, SurroundingText("旧", 1, 1, 0), SurroundingText("旧", 1, 1, 3))) {
            val ime = BackgroundIme(owner, info, "a11y_ime", { true }, { value }, { _, _ -> }, { fail() })
            ReflectionHelpers.setField(service, "backgroundIme", ime)
            assertNull(ime.write(service, owner, "123", false) { true })
        }
    }

    @Test fun keysRequireUniqueEmptyEditorAndPlainText() = withEditor { input, service, editor ->
        editor.isFocused = false
        editor.text = ""
        shadowOf(editor).setOnPerformActionListener { _, _ -> false }
        var writes = 0
        suspend fun type(text: String) = input.type(service, editor, text, false, 7, keys = {
            assertEquals(pkg, it)
            writes++
            editor.text = text
            true
        }) { true }
        assertNull(type("中文"))
        assertEquals("Ab123", type("Ab123")?.fieldText)
        assertNull(type("456"))
        assertEquals(1, writes)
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
            assertNull(ime.write(service, target, "123", false) { true })
        var checks = 0
        assertNull(ime.write(service, owner, "123", false) { ++checks == 1 })
        info.hintText = "Verification code"
        assertNull(BackgroundIme.owner(service, info))
        info.hintText = null
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertNull(BackgroundIme.owner(service, info))
        info.inputType = InputType.TYPE_CLASS_TEXT
        ReflectionHelpers.setField(service, "backgroundIme", null)
        assertNull(ime.write(service, owner, "123", false) { true })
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
        assertNotNull(input.type(service, editor, "测试🌿", false, 7))
        assertEquals("测试🌿", editor.text.toString())
        assertNotNull(input.type(service, editor, "\n第二行", true, 7))
        assertEquals("测试🌿\n第二行", editor.text.toString())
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
        assertNull(result.fieldText)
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
