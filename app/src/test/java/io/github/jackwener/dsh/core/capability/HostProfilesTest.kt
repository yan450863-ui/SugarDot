package io.github.jackwener.dsh.core.capability

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.capability.tools.AppGuideTool
import io.github.jackwener.dsh.core.capability.tools.AppNoteTool
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class HostProfilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val portrait = HostDisplay(1080, 2400, 480, 0)
    private var display: HostDisplay? = portrait
    private val profiles by lazy { HostProfiles(context) { display } }
    private val call = CallContext("s", "c", false, viaEngine = true)
    private var learning = true
    private val notes by lazy { AppNotes(File(tmp.root, AppNotes.FILE), { "1" }) }
    private val experience by lazy { AppExperience(notes, { learning }) { it } }
    private val reader by lazy { AppGuideTool(AppKnowledge({ emptyList() }, notes) { it }, "com.sugar", profiles) { it } }
    private val writer by lazy { AppNoteTool(experience, "com.sugar", profiles) { it } }
    private fun update(id: String, vararg data: Pair<String, JsonElement>) = buildJsonObject {
        put("app", HostProfiles.HOST)
        put("id", id)
        put("action", "update")
        for ((k, v) in data) put(k, v)
    }

    @Before fun setup() {
        context.getSharedPreferences(HostProfiles.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun systemDisplayProvidesValidGeometry() {
        val screen = requireNotNull(HostDisplay.current(context))
        assertTrue(screen.width > 0 && screen.height > 0 && screen.dpi > 0)
        assertEquals(360, portrait.dpWidth)
        assertEquals(800, portrait.dpHeight)
        assertEquals(270, portrait.copy(rotation = 3).angle)
    }

    @Test fun modelReadsAndRevisesWithoutOverwritingSystemValues() = runBlocking {
        experience.newTurn("s", "检查定位")
        val args = buildJsonObject { put("app", HostProfiles.HOST) }
        val read = reader.invoke(args, call)
        val id = profiles.profile()!!.id
        assertTrue(read.ok)
        val body = read.content.filterIsInstance<Content.Text>().single().text
        assertTrue(body.contains("id=$id") && body.contains("1080x2400"))
        assertTrue(writer.invoke(update(id, "dx" to JsonPrimitive(5), "dy" to JsonPrimitive(-8)), call).ok)
        val first = profiles.profile()!!
        val note = "底部按钮中心略偏上"
        assertTrue(writer.invoke(update(first.id, "text" to JsonPrimitive(note)), call).ok)
        val after = HostProfiles(context) { portrait }.profile()!!
        assertEquals(portrait, after.screen)
        assertEquals(note, after.note)
        assertEquals(5, after.dx)
        assertEquals(-8, after.dy)
        assertTrue(notes.all.value.isEmpty())
        assertFalse(profiles.reset(first.id))
        assertTrue(profiles.reset(after.id))
        assertFalse(profiles.profile()!!.edited)
        assertFalse(profiles.update(update(id, "dx" to JsonPrimitive(4))).ok)
    }

    @Test fun calibrationNeverCrossesResolutionRotationOrDensity() {
        val args = update(profiles.profile()!!.id, "dx" to JsonPrimitive(12))
        assertTrue(profiles.update(args).ok)
        val saved = profiles.profile()!!
        assertTrue(saved.captureHint(1080, 2400).contains("(12,0)"))
        assertFalse(saved.captureHint(540, 1200).contains("(12,0)"))
        for (other in listOf(portrait.copy(dpi = 420), portrait.copy(rotation = 2),
            portrait.copy(width = 2400, height = 1080, rotation = 1))) {
            display = other
            assertFalse(profiles.profile()!!.edited)
            assertFalse(profiles.reset(saved.id))
        }
        display = null
        assertNull(profiles.profile())
        assertFalse(profiles.update(args).ok)
        display = portrait
        assertEquals(saved, profiles.profile())
    }

    @Test fun noBackgroundChildOrLearningDisabledEdits() = runBlocking {
        val args = update(profiles.profile()!!.id, "dx" to JsonPrimitive(4))
        assertFalse(writer.invoke(args, call).ok)
        experience.newTurn("s", "检查定位")
        assertFalse(writer.invoke(args, CallContext("s", "c", true, viaEngine = true)).ok)
        assertFalse(writer.invoke(args, CallContext("s/child", "c", false, viaEngine = true)).ok)
        learning = false
        assertFalse(writer.invoke(args, call).ok)
        assertFalse(profiles.profile()!!.edited)
    }

    @Test fun rejectInvalidOrSensitiveCorrectionsAndResetOnlyCurrentProfile() {
        val id = profiles.profile()!!.id
        for (field in listOf("width" to JsonPrimitive(20), "dx" to JsonPrimitive(91),
            "dy" to JsonPrimitive("8"), "dy" to JsonPrimitive(2.4), "text" to JsonPrimitive("https://example.com"),
            "text" to JsonPrimitive("a".repeat(161)), "text" to JsonPrimitive("a\nb"))) {
            assertFalse(profiles.update(update(id, field)).ok)
        }
        assertTrue(profiles.update(update(id, "dx" to JsonPrimitive(-3))).ok)
        val current = profiles.profile()!!.id
        assertTrue(profiles.update(update(current, "action" to JsonPrimitive("delete"))).ok)
        assertFalse(profiles.profile()!!.edited)
    }
}
