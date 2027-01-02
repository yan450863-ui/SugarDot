package io.github.jackwener.dsh.core.skills

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.capability.ActionOutcome
import io.github.jackwener.dsh.core.capability.Content
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.session.LoggedEvent
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class SoftwareSkillBookTest {
    @Test fun diveUsesTheBookSwitchesAndRecordsOnlyLoadedSkills() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val book = SoftwareSkillBook(context)
        book.setEnabled("dive-control", false)
        assertEquals(setOf("dive-dialogue", "dive-guidance"), SoftwareSkillBook(context).diveSkills())
        book.recordDive("a", "dive-control")
        book.recordDive("a", "dive-dialogue")
        assertEquals(listOf("dive-dialogue"), book.recent.value.map { it.id })
        book.setGuidanceEnabled(false)
        assertTrue(book.diveSkills().isEmpty())
    }

    @Test fun diveStartsWithAPreviewFreshObservationOrMethodLookup() {
        assertNull(softwareSkillFor("app_launch", null))
        assertEquals(SUGARDIVE_SKILL, softwareSkillFor("app_launch", null, launchPreview = true)?.id)
        assertEquals(SUGARDIVE_SKILL, softwareSkillFor("screen_read", null, ActionOutcome.ReadChanged)?.id)
        for (name in listOf("screen_find", "app_guide"))
            assertEquals(SUGARDIVE_SKILL, softwareSkillFor(name, null)?.id)
        for (name in listOf("app_note", "app_list", "screen_tap", "screen_swipe", "file_read", "linux_exec"))
            assertNull(softwareSkillFor(name, null))
        assertEquals("user-handoff", softwareSkillFor("app_launch", "user_took_over", launchPreview = true)?.id)
        assertEquals("user-handoff", softwareSkillFor("screen_find", "not_authorized")?.id)
        assertEquals(TROUBLESHOOTING_SKILL, softwareSkillFor("app_guide", "invalid_args")?.id)
        assertEquals(TROUBLESHOOTING_SKILL, softwareSkillFor("screen_read", "result_unknown")?.id)
    }

    @Test fun diveOnlyAddsThePartsNewToThisConversationAndCompactionInterval() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val lookup = checkNotNull(softwareSkillFor("app_guide", null))
        val screen = checkNotNull(softwareSkillFor("screen_read", null, ActionOutcome.ReadChanged))
        val book = SoftwareSkillBook(context)
        val text = checkNotNull(book.guidance("methods", "", lookup))
        assertTrue("app_guide(app, id)" in text && "more=true" in text)
        assertTrue("app_note" !in text && "distancePct" !in text)
        val reopened = SoftwareSkillBook(context)
        val extra = checkNotNull(reopened.guidance("methods", "", screen, offerGuide = true))
        assertTrue("distancePct" in extra && "app_guide" !in extra && "app_note" !in extra)
        val learn = checkNotNull(reopened.guidance("methods", "", screen, offerGuide = true, offerLearning = true))
        assertTrue("app_note" in learn && "action=\"correct\"" in learn && "take effect immediately" in learn && "grants no authorization" in learn)
        assertTrue("app_guide" !in learn && "uncertain send" !in learn)
        assertNull(reopened.guidance("methods", "", screen, true, true))
        assertNull(reopened.guidance("methods", "", lookup, true, true))
        val after = checkNotNull(reopened.guidance("methods", "compact-1", screen, true, true))
        assertTrue("distancePct" in after && "app_guide" in after && "app_note" in after && "[input]" in after)
        assertTrue(after.length < 1400)
        assertNull(reopened.guidance("methods", "compact-1", screen, true, true))
        val other = checkNotNull(reopened.guidance("other", "", screen))
        assertTrue("app_guide" !in other && "app_note" !in other)
        assertEquals(SUGARDIVE_SKILL, reopened.recent.value.first().id)
    }

    @Test fun pausingTheBookPreservesIndividualChoicesAndPendingGuidance() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val screen = checkNotNull(softwareSkillFor("screen_find", null))
        val retry = checkNotNull(softwareSkillFor("screen_tap", "failed"))
        SoftwareSkillBook(context).apply {
            setEnabled(SUGARDIVE_SKILL, false)
            setGuidanceEnabled(false)
        }
        val book = SoftwareSkillBook(context)
        assertNull(book.guidance("paused", "", retry))
        book.setGuidanceEnabled(true)
        assertNull(book.guidance("paused", "", screen))
        assertNotNull(book.guidance("paused", "", retry))
        book.setEnabled(SUGARDIVE_SKILL, true)
    }

    @Test fun diveSwitchSurvivesReopenWithoutDisablingErrorGuidanceOrConsumingNewParts() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val screen = checkNotNull(softwareSkillFor("screen_find", null))
        SoftwareSkillBook(context).setEnabled(SUGARDIVE_SKILL, false)
        val book = SoftwareSkillBook(context)
        assertNull(book.guidance("switch", "", screen, true, true))
        assertNotNull(book.guidance("switch", "", checkNotNull(softwareSkillFor("screen_tap", "failed"))))
        book.setEnabled(SUGARDIVE_SKILL, true)
        assertNull(book.guidance("", "", screen))
        assertNotNull(book.guidance("switch", "", screen, true, true))
        assertNull(book.guidance("switch", "", screen))
    }

    @Test fun githubUsesItsOwnSwitchAndOnlyMatchesRelevantCommands() {
        val book = SoftwareSkillBook(ApplicationProvider.getApplicationContext<Application>())
        val guide = checkNotNull(softwareSkillFor("github_release", null))
        assertEquals(GITHUB_SKILL, guide.id)
        for (tool in listOf("github_account", "github_work", "service_cli", "github_release_upload")) {
            assertEquals(GITHUB_SKILL, softwareSkillFor(tool, null)?.id)
            assertNotEquals(GITHUB_SKILL, softwareSkillFor(tool, "cancelled")?.id)
        }
        for (cmd in listOf("gh release view v4", "command -v gh", "git clone https://github.com/owner/project")) {
            assertEquals(GITHUB_SKILL, softwareSkillFor("linux_exec", null, command = cmd)?.id)
        }
        assertNull(softwareSkillFor("linux_exec", null, command = "echo gh release"))
        assertEquals(GIT_SKILL, softwareSkillFor("linux_exec", null, command = "git clone https://github.com.example.net/a/b")?.id)
        assertEquals("user-handoff", softwareSkillFor("github_release", "user_declined")?.id)
        book.setEnabled(GITHUB_SKILL, false)
        assertNull(book.guidance("github", "", guide))
        book.setEnabled(GITHUB_SKILL, true)
        assertTrue(book.guidance("github", "", guide).orEmpty().contains("SHA-256"))
        assertNull(book.guidance("github", "", guide))
    }

    @Test fun gitSkillUsesOnlyGitCommandsAndHonorsTheSwitch() {
        val book = SoftwareSkillBook(ApplicationProvider.getApplicationContext<Application>())
        for (cmd in listOf("git status", "git -C demo diff", "sugarapp git . log", "sugarapp init demo web --git", "sugarapp snapshot demo fix")) {
            assertEquals(GIT_SKILL, softwareSkillFor("linux_exec", null, command = cmd)?.id)
        }
        assertNull(softwareSkillFor("linux_exec", null, command = "echo git status"))
        assertNull(softwareSkillFor("linux_exec", null, command = "echo sugarapp check demo"))
        assertEquals("development", softwareSkillFor("linux_exec", "linux_not_installed", command = "git status")?.id)
        val guide = checkNotNull(softwareSkillFor("linux_exec", null, command = "git status"))
        book.setEnabled(GIT_SKILL, false)
        assertNull(book.guidance("git", "", guide))
        book.setEnabled(GIT_SKILL, true)
        assertTrue(book.guidance("git", "", guide).orEmpty().contains("git diff --cached"))
        assertNull(book.guidance("git", "", guide))
    }

    @Test fun projectGuidanceLoadsOnceAfterARealHelperCallAndRespectsDisable() {
        val book = SoftwareSkillBook(ApplicationProvider.getApplicationContext<Application>())
        val skill = SoftwareSkill("development", "first:sugarapp")
        for (cmd in listOf("sugarapp doctor", "sugarapp init demo android", "sugarapp init demo kotlin",
            "sugarapp check demo", "sugarapp apk demo 1.0.0")) {
            assertEquals(skill, softwareSkillFor("linux_exec", null, command = cmd))
        }
        assertNull(softwareSkillFor("linux_exec", null, command = "sugarapp apkfake demo"))
        assertEquals("user-handoff", softwareSkillFor("linux_exec", "user_declined", command = "sugarapp doctor")?.id)
        book.setEnabled(skill.id, false)
        assertNull(book.guidance("project", "", skill))
        book.setEnabled(skill.id, true)
        val text = checkNotNull(book.guidance("project", "", skill))
        for (term in listOf("androidJavaKit", "doctor.modules", "kotlin", "gradle", "V1", "SugarDot-Android-2.zip",
            "sugarapp init slug kotlin", "sugarapp apk slug 1.0.0", "sugarapp release slug 1.0.0", "unsigned, aligned APK",
            "设置 → 增强模块 → 编程工具", "488 MB", "SDK terms", "导入", "sugarapp gradle", "assembleDebug|test|tasks",
            "Default offline", "network authorization")) {
            assertTrue(term, text.contains(term))
        }
        assertNull(book.guidance("project", "", skill))
    }

    @Test fun linuxExecutionErrorsUseDevelopmentGuidance() {
        for (error in listOf("linux_not_installed", "linux_busy", "linux_failed", "linux_exit", "timeout")) {
            assertEquals(SoftwareSkill("development", error), softwareSkillFor("linux_exec", error))
        }
        assertNull(softwareSkillFor("linux_exec", null))
        assertNull(softwareSkillFor("file_read", "linux_not_installed"))
        assertEquals("user-handoff", softwareSkillFor("linux_exec", "user_declined")?.id)
    }

    private val download = checkNotNull(softwareSkillFor("browser_act", "download_unsupported"))
    private val downloadOpen = checkNotNull(softwareSkillFor("browser_open", "download_unsupported"))

    @Test fun failedOrIncompleteCompactionDoesNotRefreshHints() {
        val events = listOf(event(1, "compaction/end", "ok"), event(2, "compaction/start", "pending"),
            event(3, "compaction/end"), event(4, "compaction/end", "failed", failed = true),
            LoggedEvent(5, "compaction/end", 5, buildJsonObject { put("compactionId", "cancelled"); put("success", false) }))
        assertEquals("ok", softwareSkillInterval(events))
        assertEquals("", softwareSkillInterval(events.drop(1)))
    }

    @Test fun skipsSameSkillAcrossTurnsAndRestartsUntilSuccessfulCompaction() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val book = SoftwareSkillBook(context)
        val events = mutableListOf(event(1, "turn/start"))
        assertNotNull(book.guidance("a", softwareSkillInterval(events), download))
        events += event(2, "turn/start")
        assertNull(book.guidance("a", softwareSkillInterval(events), downloadOpen))
        val reopened = SoftwareSkillBook(context)
        events += event(3, "compaction/start", "failed")
        events += event(4, "compaction/end", "failed", failed = true)
        assertNull(reopened.guidance("a", softwareSkillInterval(events), download))
        events += event(5, "compaction/end", "complete")
        assertNotNull(reopened.guidance("a", softwareSkillInterval(events), downloadOpen))
        assertNull(reopened.guidance("a", softwareSkillInterval(events), download))
        assertNotNull(reopened.guidance("b", softwareSkillInterval(events), download))
    }

    @Test fun failingToolAddsGuidanceOnceAndKeepsHandoff() {
        val base = ToolResult(false, listOf(Content.Text("{\"handoffUrl\":\"https://example.test/file.txt\"}")),
            "download_unsupported", "Could not save attachment")
        val book = SoftwareSkillBook(ApplicationProvider.getApplicationContext<Application>())
        val guidance = checkNotNull(book.guidance("handoff", "", download))
        assertTrue(guidance.contains("handoff link"))
        val result = base.appendText(guidance, includeInError = false)
        assertEquals(base.errorCode, result.errorCode)
        assertEquals(base.errorMessage, result.errorMessage)
        val detail = result.content.filterIsInstance<Content.Text>().joinToString("\n") { it.text }
        assertEquals(1, Regex("SugarDot software guidance:").findAll("${result.errorMessage}\n$detail").count())
        assertEquals((base.content.single() as Content.Text).text, detail.substringBefore("\n\n"))
    }

    @Test fun troubleshootingLoadsForVerifiedNoEffectAndSharesTheIntervalWithUncertainWrites() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val book = SoftwareSkillBook(context)
        assertNull(softwareSkillFor("screen_read", null, ActionOutcome.ReadUnchanged))
        assertNull(softwareSkillFor("screen_tap", null, ActionOutcome.Effective))
        val noEffect = checkNotNull(softwareSkillFor("screen_tap", null, ActionOutcome.NoEffect))
        val uncertain = checkNotNull(softwareSkillFor("file_move_to_agent", "result_unknown"))
        assertEquals(TROUBLESHOOTING_SKILL, noEffect.id)
        assertEquals("no_effect", noEffect.reason)
        assertEquals(TROUBLESHOOTING_SKILL, uncertain.id)
        assertNotNull(book.guidance("retry", "", noEffect))
        assertNull(book.guidance("retry", "", uncertain))
        assertNotNull(book.guidance("retry", "next", uncertain))
        assertEquals("user-handoff", softwareSkillFor("screen_tap", "not_authorized")?.id)
        assertEquals("browser-network", softwareSkillFor("browser_wait", "browser_wait_timeout")?.id)
    }

    @Test fun downloadToolsLoadReceiptGuidanceWithoutReplacingRefusals() {
        assertEquals("browser-download", softwareSkillFor("browser_download", null)?.id)
        assertEquals("browser-download", softwareSkillFor("jian_download_status", "timeout")?.id)
        assertEquals("browser-download", softwareSkillFor("browser_download", "result_unknown")?.id)
        assertEquals("user-handoff", softwareSkillFor("browser_download", "user_declined")?.id)
    }

    @Test fun previousSkillTextReloadsOnceInTheSameInterval() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val prefs = context.getSharedPreferences("software_skill_book", 0)
        prefs.edit().putStringSet("loaded:legacy", setOf("interval:one", "browser-download")).commit()
        assertNotNull(SoftwareSkillBook(context).guidance("legacy", "one", download))
        assertNull(SoftwareSkillBook(context).guidance("legacy", "one", download))
        prefs.edit().putStringSet("loaded:legacy", setOf("interval:one",
            softwareSkillStamp("browser-download", "SugarDot software guidance:", "Old copy"))).commit()
        assertNotNull(SoftwareSkillBook(context).guidance("legacy", "one", download))
        assertNull(SoftwareSkillBook(context).guidance("legacy", "one", download))
    }

    private fun event(seq: Long, type: String, id: String? = null, failed: Boolean = false) =
        LoggedEvent(seq, type, seq, buildJsonObject {
            if (id != null) put("compactionId", id)
            if (failed) put("error", "summary failed") else if (type == "compaction/end") put("error", JsonNull)
        })
}
