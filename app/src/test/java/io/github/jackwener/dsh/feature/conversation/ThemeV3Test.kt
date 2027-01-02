package io.github.jackwener.dsh.feature.conversation

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.data.*
import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.tools.FileTools
import io.github.jackwener.dsh.core.platform.DeviceShell
import io.github.jackwener.dsh.core.platform.ShellAccess
import io.github.jackwener.dsh.core.platform.ShizukuShell
import io.github.jackwener.dsh.core.platform.adb.LocalAdb
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import android.graphics.BitmapFactory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

class ThemeV3Test {
    private fun turn(n: Long, json: String, image: JsonObject? = null) = Turn("t$n", null,
        UserMsg(n, n, "theme", 0, 0, attachments = listOfNotNull(image)),
        listOf(Block.Text("b$n", THEME_TAG + json, false)), n, n, TurnStatus.Completed, null, Usage())
    private val one = turn(1, """{"name":"Sea","wall":"coast","size":20}""")
    private val two = turn(2, """{"bubble":"#001122"}""")
    private val book = ThemeLibrary()
    private fun offer(vararg turns: Turn, session: String = "chat", library: ThemeLibrary = book) =
        themeOffer(session, turns.toList(), turns.last(), library)

    @Test fun legacyAndIndependentModesSurviveReopen() {
        val old = ThemeLibrary.load(null, ThemeMode.Dark)
        val meadow = old.applied(old.get("meadow").copy(mode = ThemeMode.Light))
        val restored = ThemeLibrary.load(Json.encodeToString(ThemeLibrary.serializer(), meadow), ThemeMode.System)
        assertEquals(ThemeMode.Light, restored.current.mode)
        assertEquals(ThemeMode.Dark, restored.get("glow").mode)
        assertEquals(ThemeMode.System, restored.get("night").mode)
        assertTrue(restored.personal.isEmpty())
        assertTrue(restored.get("lake").mode.useDarkPalette(true))
        assertFalse(restored.get("lake").mode.useDarkPalette(false))
    }

    @Test fun corruptOrUnknownNeverWritesFallback() {
        for (raw in listOf("{", """{"active":"gone"}""", """{"active":"x","personal":{"x":{"id":"x","photo":"../../x"}}}""")) {
            val result = ThemeLibrary.load(raw, ThemeMode.Light)
            assertEquals("glow", result.current.id)
            assertTrue(result.recovered)
            assertTrue(runCatching { result.applied(result.current) }.isFailure)
        }
    }

    @Test fun scopeDraftUpdateAndStaleReplay() {
        val a = offer(one)!!.skin
        val b = offer(one, two)!!.skin
        assertEquals(a.id, b.id)
        assertEquals(20, b.size)
        assertNotEquals(a.id, offer(one, session = "other")!!.skin.id)
        assertNotEquals(a.id, offer(one, turn(3, """{"name":"Other","fresh":true}"""))!!.skin.id)
        val modified = book.applied(a.copy(mode = ThemeMode.Dark, leading = 170))
        val updated = offer(one, two, library = modified)!!.skin
        assertEquals(170, updated.leading)
        assertEquals(ThemeMode.Dark, updated.mode)
        assertTrue(runCatching { modified.applied(updated).applied(a) }.isFailure)
        assertEquals(1, modified.applied(updated).personal.size)
    }

    @Test fun untrustedPayloadAndInterruptedRepliesRejected() {
        for (field in listOf("\"id\":\"glow\"", "\"photo\":\"/secret\"", "\"size\":75", "\"wall\":\"https://x\"",
            "\"script\":true", "\"wall\":\"photo\"", "\"bubble\":\"#123\"", "\"radius\":-1")) {
            assertNull(offer(one, turn(2, "{$field}")))
        }
        assertNull(offer(one.copy(status = TurnStatus.Stopped)))
        assertNull(offer(one.copy(status = TurnStatus.Failed)))
        assertNull(offer(one.copy(status = TurnStatus.Running)))
    }

    @Test fun partialLayoutInheritsActiveSkinAndContinuesAfterSaveAs() {
        val active = book.get("meadow").copy(id = "local", name = "Private", weight = 500)
        val started = book.applied(active)
        val first = turn(1, """{"name":"Paper","layout":"reading","header":"plain","timeline":true,"controlRadius":4}""")
        val draft = offer(first, library = started)!!.skin
        assertEquals(active.base, draft.base)
        assertEquals(500, draft.weight)
        assertFalse(draft.showUserBox || draft.showReplyBox)
        assertTrue(draft.boxed && draft.timeline)
        assertEquals("plain", draft.header)
        assertEquals(4, draft.controlRadius)
        assertEquals(DshType.chatInput.fontSize, draft.chatStyle(DshType.chatInput, null).fontSize)
        assertEquals(active, started.current)
        val installed = started.applied(draft)
        val second = turn(2, """{"layout":"reverse","replyWidth":70,"replyFill":"#152535","input":"floating"}""")
        val next = offer(first, second, library = installed)!!
        assertTrue(next.skin.showReplyBox)
        val copy = next.skin.copy(id = next.copyId)
        val forked = installed.applied(copy)
        val restored = ThemeLibrary.load(Json.encodeToString(ThemeLibrary.serializer(), forked), ThemeMode.System)
        assertEquals(draft, restored.get(draft.id))
        val edited = offer(first, second, turn(3, """{"gap":16}"""), library = restored)!!.skin
        assertEquals(copy.copy(gap = 16, revision = 3), edited)
        assertEquals("floating", edited.promptStyle()["input"]?.jsonPrimitive?.content)
        assertTrue(edited.promptStyle().keys.intersect(setOf("id", "name", "revision", "photo")).isEmpty())
        assertNull(offer(first, turn(2, """{"layout":"html"}""")))
        assertNull(offer(first, turn(2, """{"replyWidth":4}""")))
    }

    @Test fun customFacesAndFillsFollowTheDraft() {
        val face = "font-" + "1".repeat(32)
        val first = turn(1, """{"name":"Iris","face":"$face","inputFill":"#152535","headerFill":"#fff0D2","gradientEnd":"#aaccff"}""")
        assertNull(offer(first))
        val fonts = book.copy(fonts = mapOf(face to "My font"))
        val draft = offer(first, two, library = fonts)!!.skin
        assertEquals(face, draft.face)
        assertFalse(draft.promptStyle().containsKey("face"))
        assertEquals("#aaccff", draft.gradientEnd)
        assertEquals("#fff0D2", draft.headerFill)
        assertEquals("#152535".skinColor(), draft.composerColor(SugarDsh))
        val dark = draft.copy(wall = "plain", base = "#08151E", opacity = 100)
        assertEquals("#08151E".skinColor().toArgb(), dark.wallColor(false).toArgb())
        assertEquals("#FFFFFF".skinColor(), dark.messageInk(false, androidx.compose.ui.graphics.Color.Transparent, SugarDsh))
        val photo = dark.copy(wall = "photo", wallFill = "#234567", opacity = 0)
        assertEquals("#234567".skinColor(), photo.wallColor(true))
        assertNull(offer(first, turn(3, """{"inputFill":"#xyz"}"""), library = fonts))
    }

    @Test fun settingsAndIconsFollowOneOffer() {
        val image = buildJsonObject { put("type", "image"); put("data", "YWJj") }
        val first = turn(1, """{"name":"Pine","settingsFill":"#123128","cardFill":"#EFF9F0","iconTint":"#22594B","iconStyle":"outline","icons":{"model":1,"send":"pine.svg"}}""", image)
        val draft = offer(first)!!
        assertTrue(draft.settingsFirst)
        assertEquals(image, draft.imageSources["model"])
        assertEquals(listOf("pine.svg"), draft.files)
        assertEquals("#123128".skinColor(), draft.skin.settingsPalette(SettingsDsh).bgBase)
        val next = offer(first, turn(2, """{"icons":{"send":null},"corner":12}"""))!!
        assertEquals(mapOf("model" to image), next.imageSources)
        assertEquals("outline", next.skin.iconStyle)
        assertEquals(draft.skin.composerRadius, next.skin.composerRadius)
        assertEquals(JsonPrimitive("#EFF9F0"), next.skin.promptStyle()["cardFill"])
        assertTrue(offer(first, turn(3, """{"name":"Default","fresh":true}"""))!!.imageSources.isEmpty())
        assertNull(offer(first, turn(4, """{"icons":{"send":1}}""")))
        assertNull(offer(first, turn(4, """{"icons":{"stop":1}}""", image)))
    }

    @Test fun frameEditsKeepOtherCornersAndImages() {
        val image = buildJsonObject { put("type", "image"); put("data", "YWJj") }
        val first = turn(1, """{"name":"Mint","boxed":true,"userFrame":{"corners":[4,17,21,9],"stroke":2},"replyFrame":{"padding":18},"fills":{"user":1,"card":"mint.png"}}""", image)
        val draft = offer(first)!!
        assertTrue(draft.settingsFirst)
        assertEquals(listOf("mint.png"), draft.files)
        val edit = offer(first, turn(2, """{"userFrame":{"padding":10},"cardFrame":{"strokeColor":"#348067","imageAlpha":45},"fills":{"card":null}}"""))!!
        assertEquals(SkinFrame(listOf(4, 17, 21, 9), stroke = 2, padding = 10), edit.skin.userFrame)
        assertEquals(18, edit.skin.replyFrame.padding)
        assertEquals(45, edit.skin.cardFrame.imageAlpha)
        assertEquals(mapOf("user" to image), edit.imageSources)
        assertEquals(2, edit.skin.promptStyle()["userFrame"]!!.jsonObject["stroke"]!!.jsonPrimitive.int)
        assertNull(offer(first, turn(3, """{"radius":14}"""))!!.skin.userFrame.corners)
        assertNull(offer(first, turn(3, """{"userFrame":{"corners":[28,6]}}""")))
        assertNull(offer(first, turn(3, """{"fills":{"send":1}}""", image)))
    }

    @Test fun imageOriginFollowsOnlyThisDesign() {
        val image = buildJsonObject { put("type", "image"); put("data", "YWJj") }
        val first = turn(1, """{"name":"Photo","wall":"photo"}""", image)
        assertEquals(image, offer(first, two)!!.image)
        assertNull(offer(first, turn(3, """{"fresh":true,"name":"Next","wall":"photo"}""")))
        val own = offer(first)!!.skin.copy(photo = java.util.UUID.randomUUID().toString())
        val next = offer(first, two, library = book.applied(own))!!
        assertNull(next.image)
        assertEquals(own.photo, next.skin.photo)
        val replacement = buildJsonObject { put("type", "image"); put("data", "ZGVm") }
        val alternate = turn(2, """{"wall":"photo"}""", replacement)
        val followUp = offer(first, alternate, turn(3, """{"size":19}"""), library = book.applied(own))!!
        assertEquals(replacement, followUp.image)
        assertEquals("", followUp.skin.photo)
        assertEquals(own.id, followUp.skin.id)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN")
class ThemeV3RenderTest {
    // Keep Compose's frame clock and the app's DataStore in one Robolectric application.
    @Test fun previewTrialUndoAndSave() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val face = installWorkspaceFont()
            realEditorAndReplyCard(controller.get(), face)
            trialMovesShortRepliesAndRecolorsSettingsUntilUndo(controller.get(), face)
            privatePhotoRoundTripAndConcurrentSave()
        } finally { controller.pause().stop().destroy() }
    }

    private fun installWorkspaceFont() = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val workspaces = WorkspaceRepository(app)
        workspaces.ensure("theme")
        val shell = DeviceShell(ShizukuShell(app, ShellAccess(app)), LocalAdb(app))
        val tool = FileTools(app, shell, workspaces).tools.single { it.name == "theme_font_install" }
        val path = "attachments/Arvo.ttf"
        val file = workspaces.fileFor("theme", path)
        file.parentFile!!.mkdirs()
        val args = buildJsonObject { put("path", path) }
        val call = CallContext("theme", "install", false)
        file.writeText("not a font")
        assertEquals("invalid_font", tool.invoke(args, call).errorCode)
        file.writeBytes(requireNotNull(javaClass.getResourceAsStream("/fonts/Arvo-Regular.ttf")).use { it.readBytes() })
        val original = app.skinBooks().first()!!.current
        val result = tool.invoke(buildJsonObject { put("path", file.path) }, call)
        assertTrue(result.errorMessage, result.ok)
        assertTrue(tool.invoke(args, call).ok)
        val book = app.skinBooks().first()!!
        val face = book.fonts.keys.single()
        val text = (result.content.single() as io.github.jackwener.dsh.core.capability.Content.Text).text
        assertEquals(face, Json.parseToJsonElement(text.substringAfter("Theme patch: ")).jsonObject["face"]!!.jsonPrimitive.content)
        assertEquals("Arvo", book.fonts.getValue(face))
        assertEquals(original, book.current)
        assertTrue(file.delete())
        assertTrue(app.themeFontFile(face).isFile)
        face
    }

    private fun privatePhotoRoundTripAndConcurrentSave() = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val initial = app.skinBooks().first()!!
        val skin = Skin(id = "private-photo", wall = "photo", name = "Private", size = 19)
        val image = Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888)
        assertTrue(app.saveSkin(skin, initial.personal[skin.id], image, drafts = mapOf("add" to image, "user" to image)))
        val restored = app.skinBooks().first()!!.current
        val icon = app.skinImageFile(restored.images.getValue("add"))
        val fill = app.skinImageFile(restored.images.getValue("user"))
        assertTrue(fill.isFile && fill != icon)
        val archive = java.io.ByteArrayOutputStream()
        app.writeSkinPackage(SkinDraft(restored), restored.name, archive)
        val imported = readSkinPackage(archive.toByteArray().inputStream())
        assertNotEquals(restored.id, imported.skin.id)
        assertEquals(32, imported.image?.width)
        assertEquals(setOf("add", "user"), imported.images.keys)
        assertTrue(imported.skin.images.isEmpty() && imported.skin.photo.isEmpty())
        assertEquals(restored, app.skinBooks().first()!!.current)
        assertTrue(icon.isFile)
        assertFalse("iconImages" in restored.promptStyle())
        val file = File(app.filesDir, "theme-v3/" + restored.photo + ".jpg")
        val bytes = file.readBytes()
        assertEquals(32, BitmapFactory.decodeByteArray(bytes, 0, bytes.size).width)
        assertTrue(app.saveSkin(restored.copy(mode = ThemeMode.Dark), restored))
        val toggled = app.skinBooks().first()!!.current
        assertEquals(restored.copy(mode = ThemeMode.Dark), toggled)
        assertTrue(file.exists())
        val inherited = restored.copy(id = "new-chat", name = "Copy")
        assertTrue(app.saveSkin(inherited, null))
        val copy = app.skinBooks().first()!!.current
        assertNotEquals(restored.photo, copy.photo)
        val copiedIcon = app.skinImageFile(copy.images.getValue("add"))
        assertNotEquals(icon, copiedIcon)
        assertTrue(File(app.filesDir, "theme-v3/" + copy.photo + ".jpg").readBytes().contentEquals(bytes))
        app.changeSkin { toggled }
        assertTrue(runCatching { app.changeSkin { check(it.current == restored); restored } }.isFailure)
        assertEquals(toggled, app.skinBooks().first()!!.current)
        assertTrue(app.saveSkin(toggled.copy(wall = "plain", images = emptyMap()), toggled))
        assertTrue(copiedIcon.isFile && !icon.exists())
        assertTrue(app.skinImageFile(copy.images.getValue("user")).isFile && !fill.exists())
        assertFalse(file.exists())
        app.changeSkin { initial.current }
    }

    private fun trialMovesShortRepliesAndRecolorsSettingsUntilUndo(activity: ComponentActivity, face: String) {
        val view = ComposeView(activity)
        activity.setContentView(view)
        val skin = Skin(id = "chat-trial", name = "松绿", layout = "reverse", wall = "plain",
            boxed = true, accent = "#1C634D", controlRadius = 6, mode = ThemeMode.Light, face = face)
        var fontReady = false
        var current: Skin? = null
        var saved: Skin? = null
        var settingsColor = 0
        view.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f)) {
                DshTheme {
                    current = LocalSkin.current
                    fontReady = LocalThemeFont.current != null
                    saved = LocalThemeLibrary.current?.current
                    FeedbackHost {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            ThemeTrialBar()
                            ReplySurface { ReplyProse("短回复") }
                            SettingsTheme {
                                settingsColor = Dsh.colors.selectionAccent.toArgb()
                                ChoiceStrip(listOf("排队", "插话"), 0, Modifier.fillMaxWidth()) {}
                            }
                            ThemeReplyCard(ThemeOffer(skin, null), saved?.takeIf { it.id == skin.id })
                        }
                    }
                }
            }
        }
        view.createComposition()
        val root = view.getChildAt(0) as RootForTest
        fun waitForText(label: String): SemanticsNode {
            repeat(40) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                view.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1500, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, 640, 1500)
                root.measureAndLayoutForTest()
                if (saved != null && (current?.face != face || fontReady)) root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                    .firstOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == label } == true }
                    ?.let { return it }
                Thread.sleep(10)
            }
            error("Missing $label")
        }
        fun click(label: String) = check(waitForText(label).config[SemanticsActions.OnClick].action!!.invoke())
        val before = waitForText("短回复").boundsInRoot.left
        val original = saved
        val accent = settingsColor
        click("试用")
        waitForText("撤销")
        assertEquals(skin, current)
        assertEquals(original, saved)
        assertEquals(skin.accent.skinColor().toArgb(), settingsColor)
        assertTrue(waitForText("短回复").boundsInRoot.left > 320f)
        click("撤销")
        waitForText("试用")
        assertEquals(original, current)
        assertFalse(fontReady)
        assertEquals(original, saved)
        assertEquals(accent, settingsColor)
        assertEquals(before, waitForText("短回复").boundsInRoot.left, 1f)
        click("试用")
        click("应用")
        waitForText("已应用")
        assertEquals(skin, saved)
        view.disposeComposition()
    }

    private fun themePackage(activity: ComponentActivity, face: String): Uri {
        val wall = BitmapFactory.decodeResource(activity.resources, io.github.jackwener.dsh.R.drawable.theme_v3_lake)
        val tile = Bitmap.createScaledBitmap(wall, 360, 480, true)
        val icon = BitmapFactory.decodeResource(activity.resources, io.github.jackwener.dsh.R.drawable.ext_layers)
        val skin = Skin(id = "private-id", name = "湖光", face = face, wall = "photo", mode = ThemeMode.Light,
            accent = "#155571", bubble = "#103951", boxed = true, replyFill = "#FFFFFF", opacity = 75,
            settingsFill = "#E4F0F6", cardFill = "#FFFFFF", input = "floating",
            userFrame = SkinFrame(listOf(18, 18, 4, 18), 2, "#357EA4", 14),
            replyFrame = SkinFrame(listOf(4, 21, 21, 21), 1, "#50A2AB", 18),
            cardFrame = SkinFrame(listOf(5, 18, 5, 18), 1, "#4382A2", 10, 26))
        val draft = SkinDraft(skin, image = wall, images = fillSlots.associateWith { tile } + ("model" to icon))
        val file = File("build/theme-v3/SugarDot-湖光.zip").apply { parentFile!!.mkdirs() }
        activity.writeSkinPackage(draft, skin.name, file.outputStream())
        val uri = Uri.parse("content://test.theme/lake.zip")
        shadowOf(activity.contentResolver).registerInputStreamSupplier(uri) { file.inputStream() }
        val preview = readSkinPackage(file.inputStream())
        assertEquals(skin.copy(id = preview.skin.id, face = "system"), preview.skin)
        assertNotEquals(skin.id, preview.skin.id)
        assertEquals(draft.images.keys, preview.images.keys)
        assertNotNull(preview.image)
        assertTrue(runCatching { readSkinPackage(file.readBytes().copyOf(500).inputStream()) }.isFailure)
        return uri
    }

    private fun realEditorAndReplyCard(activity: ComponentActivity, face: String) {
        val archive = themePackage(activity, face)
        val layers = activity.resources.openRawResource(io.github.jackwener.dsh.R.drawable.ext_layers).use { it.readBytes() }
        val attachment = buildJsonObject {
            put("type", "image")
            put("data", android.util.Base64.encodeToString(layers, android.util.Base64.NO_WRAP))
        }
        val landscape = buildJsonObject {
            put("type", "image")
            val bytes = activity.resources.openRawResource(io.github.jackwener.dsh.R.drawable.theme_v3_lake).use { it.readBytes() }
            put("data", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
        }
        for (tag in listOf("editor", "home", "night", "card", "reading", "custom", "fonts", "mix", "settings", "icons", "shape", "edge", "frames", "tiles", "package")) {
            val view = ComposeView(activity)
            activity.setContentView(view)
            val editing = tag in listOf("editor", "home", "night", "fonts", "mix", "icons", "shape", "edge", "package")
            val book = ThemeLibrary(active = if (editing && tag != "night") "meadow" else "night", fonts = mapOf(face to "Arvo"))
            view.setContent {
                CompositionLocalProvider(LocalDensity provides Density(2f)) {
                    DshTheme(book.current.mode) {
                        val base = if (editing) SettingsDsh else NightSugar
                        CompositionLocalProvider(LocalThemeLibrary provides book, LocalSkin provides book.current,
                            LocalDshColors provides book.current.palette(base)) {
                            if (editing) ThemeEditorContent({})
                            else Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                val theme = if (tag == "reading") Skin(id = "chat-2", name = "纸页", mode = ThemeMode.Light,
                                    layout = "reading", wall = "plain", base = "#F4DCAB", accent = "#825226",
                                    face = "serif", input = "floating", header = "plain", timeline = true,
                                    replyInk = "#50301E", controlRadius = 7, corner = 14)
                                else if (tag == "custom") Skin(id = "chat-3", name = "海盐 · Arvo", mode = ThemeMode.Light,
                                    face = face, base = "#BDE8DA", gradientEnd = "#F8E8BD", opacity = 100,
                                    bubble = "#15584D", accent = "#15584D", input = "floating",
                                    headerFill = "#16433F", inputFill = "#FFF7E1", controlRadius = 12)
                                else if (tag == "settings") Skin(id = "chat-4", name = "松影", mode = ThemeMode.Light,
                                    settingsFill = "#14382D", cardFill = "#F0F8EE", iconStyle = "outline",
                                    corner = 14, iconTint = "#266B53", accent = "#256149")
                                else if (tag == "frames" || tag == "tiles") Skin(id = "chat-5", name = "湖光", mode = ThemeMode.Light,
                                    wall = "plain", base = "#EDF5F9", opacity = 100, accent = "#155571", boxed = true,
                                    bubble = "#103951", replyFill = "#FFFFFF", settingsFill = "#E4F0F6", cardFill = "#FFFFFF",
                                    userFrame = SkinFrame(listOf(18, 18, 4, 18), 2, "#357EA4", 14, 30),
                                    replyFrame = SkinFrame(listOf(4, 21, 21, 21), 1, "#50A2AB", 18, 38),
                                    cardFrame = SkinFrame(listOf(5, 18, 5, 18), 2, "#4382A2", 10, 26))
                                else book.current.copy(id = "chat-1", name = "星海")
                                CompositionLocalProvider(LocalSkin provides theme,
                                    LocalDshColors provides theme.palette(if (theme.mode == ThemeMode.Light) SugarDsh else NightSugar)) {
                                    val sources = when (tag) {
                                        "settings" -> mapOf("model" to attachment)
                                        "frames" -> mapOf("user" to landscape, "reply" to landscape)
                                        "tiles" -> mapOf("card" to landscape)
                                        else -> emptyMap()
                                    }
                                    ThemeReplyCard(ThemeOffer(theme, null, imageSources = sources, settingsFirst = tag in listOf("settings", "tiles")), null)
                                }
                            }
                        }
                    }
                }
            }
            view.createComposition()
            val root = view.getChildAt(0) as RootForTest
            var captured: Bitmap? = null
            val actions = when (tag) {
                "package" -> listOf("导入")
                "home" -> listOf("首页", "放大预览", "收起预览")
                "fonts" -> listOf("文字", "Arvo", "系统", "Arvo")
                "mix" -> listOf("主题色", "输入栏", "RGB")
                "settings" -> listOf("对话", "首页", "设置")
                "icons" -> listOf("设置与图标", "图标", "单色线框")
                "shape" -> listOf("气泡", "回复", "形状", "四角")
                "edge" -> listOf("设置与图标", "卡片", "描边", "#226099")
                else -> emptyList()
            }
            var clicked = 0
            val exported = java.io.ByteArrayOutputStream()
            for (attempt in 1..50) {
                view.measure(View.MeasureSpec.makeMeasureSpec(780, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1680, View.MeasureSpec.AT_MOST))
                view.layout(0, 0, 780, view.measuredHeight)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                view.measure(View.MeasureSpec.makeMeasureSpec(780, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1680, View.MeasureSpec.AT_MOST))
                view.layout(0, 0, 780, view.measuredHeight)
                root.measureAndLayoutForTest()
                if (actions.isNotEmpty()) {
                    val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                    fun find(text: String) = nodes.firstOrNull { n ->
                        (n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true ||
                            n.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(text)) &&
                            n.config.getOrNull(SemanticsActions.OnClick) != null
                    }
                    if (clicked < actions.size) {
                        if (find(actions[clicked])?.config?.get(SemanticsActions.OnClick)?.action?.invoke() == true) {
                            clicked++
                            if (tag == "package") {
                                val request = shadowOf(activity).nextStartedActivityForResult
                                assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.intent.action)
                                activity.activityResultRegistry.dispatchResult(request.requestCode, android.app.Activity.RESULT_OK, Intent().setData(archive))
                            }
                        }
                        continue
                    }
                    if (attempt < 10) continue
                    if (tag == "package") {
                        if (find("加入并应用") == null) { Thread.sleep(30); continue }
                        assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.Text)?.any { label -> label.text == "湖光" } == true })
                        assertTrue(find("导入")!!.boundsInRoot.right <= find("导出")!!.boundsInRoot.left)
                        assertTrue(find("导出")!!.boundsInRoot.right <= find("分享")!!.boundsInRoot.left)
                        if (clicked == 1) {
                            val target = Uri.parse("content://test.theme/export.zip")
                            shadowOf(activity.contentResolver).registerOutputStream(target, exported)
                            assertTrue(find("导出")!!.config[SemanticsActions.OnClick].action!!.invoke())
                            val request = shadowOf(activity).nextStartedActivityForResult
                            assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.intent.action)
                            assertEquals("SugarDot-湖光.zip", request.intent.getStringExtra(Intent.EXTRA_TITLE))
                            activity.activityResultRegistry.dispatchResult(request.requestCode, android.app.Activity.RESULT_OK, Intent().setData(target))
                            clicked++
                            continue
                        }
                        if (find("导出")!!.config.contains(SemanticsProperties.Disabled)) { Thread.sleep(30); continue }
                        val copy = readSkinPackage(exported.toByteArray().inputStream())
                        assertEquals("湖光", copy.skin.name)
                        assertEquals(fillSlots + "model", copy.images.keys)
                    } else if (tag == "settings" || tag == "icons") {
                        assertTrue(find("设置")!!.config[SemanticsProperties.Selected])
                        assertTrue(find("设置")!!.boundsInRoot.right <= find("放大预览")!!.boundsInRoot.left)
                        if (tag == "icons") assertTrue(find("单色线框")!!.config[SemanticsProperties.Selected])
                        else {
                            if (find("试用")?.config?.contains(SemanticsProperties.Disabled) != false) continue
                            val lastRow = nodes.single { node ->
                                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "主题" } == true
                            }
                            assertTrue(lastRow.boundsInRoot.bottom <= find("松影")!!.boundsInRoot.top)
                        }
                    } else if (tag == "home") {
                        val home = find("首页")!!
                        assertTrue(home.config[SemanticsProperties.Selected])
                        assertTrue(home.boundsInRoot.right <= find("放大预览")!!.boundsInRoot.left)
                        assertNull(find("撤销"))
                    } else if (tag == "fonts") {
                        assertNotNull(find("安装字体"))
                        assertTrue(find("Arvo")!!.config[SemanticsProperties.Selected])
                        assertFalse(find("系统")!!.config[SemanticsProperties.Selected])
                    } else if (tag == "shape") {
                        val sliders = listOf("左上", "右上", "右下", "左下", "内边距").map { name ->
                            nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(name) }
                        }
                        if (attempt == 10) {
                            assertTrue(sliders.first().config[SemanticsActions.SetProgress].action!!.invoke(4f))
                            continue
                        }
                        assertEquals(4f, sliders.first().config[SemanticsProperties.ProgressBarRangeInfo].current)
                        assertEquals(20f, sliders[1].config[SemanticsProperties.ProgressBarRangeInfo].current)
                    } else if (tag == "edge") {
                        assertTrue(find("#226099")!!.config[SemanticsProperties.Selected])
                    } else if (tag == "mix") {
                        val red = nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("R") }
                        if (attempt == 10) {
                            assertTrue(red.config[SemanticsActions.SetProgress].action!!.invoke(205f))
                            continue
                        }
                        assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "#CD8080" })
                    }
                }
                if (tag == "frames" || tag == "tiles") {
                    val ready = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).any {
                        it.config.getOrNull(SemanticsProperties.Text)?.any { label -> label.text == "试用" } == true &&
                            !it.config.contains(SemanticsProperties.Disabled)
                    }
                    if (!ready) { Thread.sleep(30); continue }
                }
                val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(shot))
                // A placeholder has one flat color. Wait for the actual decoded landscape.
                fun textured(y: Int, left: Int, right: Int) = (left..right).map { shot.getPixel(it, y) }.distinct().size > 15
                // Check unobscured wallpaper beside the greeting and all four photo thumbnails.
                val loaded = when (tag) {
                    "home", "fonts", "mix", "icons", "shape", "edge", "package" -> true
                    "frames" -> textured(202, 445, 625) && textured(322, 101, 281) &&
                        (420..425).any { shot.getPixel(it, 232) == "#357EA4".skinColor().toArgb() }
                    "tiles" -> textured(202, 89, 269) &&
                        (64..69).any { shot.getPixel(it, 232) == "#4382A2".skinColor().toArgb() }
                    "settings" -> (205..255 step 3).any { textured(it, 102, 148) } &&
                        listOf("#14382D", "#F0F8EE", "#266B53").all { hex ->
                        val wanted = hex.skinColor().toArgb()
                        (40..540 step 2).any { y -> (75..700 step 2).any { shot.getPixel(it, y) == wanted } }
                    }
                    "editor", "night" -> (220..330 step 12).any { textured(it, 75, 260) } &&
                        (650..780 step 12).any { y -> listOf(183, 315, 447, 579).all { textured(y, it, it + 86) } }
                    "card" -> (124..200 step 12).any { textured(it, 55, 260) }
                    "custom" -> listOf("#16433F", "#FFF7E1").all { hex ->
                        val wanted = hex.skinColor().toArgb()
                        (40..450 step 6).any { y -> (80..700 step 8).any { shot.getPixel(it, y) == wanted } }
                    } && textured(140, 65, 255)
                    else -> (60..280 step 6).any { textured(it, 80, 700) } &&
                        (view.height - 160 until view.height step 4).any { y ->
                            (450..710 step 4).any { shot.getPixel(it, y) == "#825226".skinColor().toArgb() }
                        }
                }
                if (loaded) { captured = shot; break }
                shot.recycle()
                Thread.sleep(30)
            }
            assertTrue(view.height in 360..1680)
            if (tag == "card") assertTrue("Card height ${view.height}", view.height < 850)
            val bitmap = requireNotNull(captured) { "Image not ready: $tag" }
            val folder = File("build/theme-v3").apply { mkdirs() }
            File(folder, "$tag.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            view.disposeComposition()
        }
    }
}
