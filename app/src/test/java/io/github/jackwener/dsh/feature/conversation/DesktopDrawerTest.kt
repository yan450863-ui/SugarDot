package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.remote.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DesktopDrawerTest {
    private fun row(id: String) = DesktopRow(id, id, "DSH · demo", false, 123L)

    @Test fun separatesSourceAndPathAndSortsByActivity() {
        val rows = listOf(row("a").copy(project = "Codex · work/demo", assistant = "codex"),
            row("b").copy(project = "Codex · other/demo", assistant = "codex"),
            row("c").copy(project = "work/demo"),
            row("d").copy(project = "Codex · work/demo", assistant = "codex", updated = 999))
        val groups = desktopProjects(rows, "")
        assertEquals(3, groups.size)
        assertEquals(listOf("d", "a"), groups.values.first().map { it.id })
        assertEquals(2, desktopProjects(rows, "work/").size)
        assertEquals("b", desktopProjects(rows, "other").values.single().single().id)
    }

    @Test fun defaultFirstAndDistinctWorkspaceIds() {
        val rows = listOf(row("a").copy(project = "工作间", projectId = "1"),
            row("b").copy(project = "工作间", projectId = "2"), row("c").copy(project = ""))
        assertEquals(listOf("c", "a", "b"), desktopProjects(rows, "").values.map { it.single().id })
        assertEquals(2, desktopProjects(rows, "工作间").size)
    }

    @Test fun followsPaginationDeduplicatesAndExcludesCreateAction() = runBlocking {
        val calls = mutableListOf<Int>()
        val rows = readDesktopRows(true) { offset ->
            calls += offset
            when (offset) {
                0 -> DesktopReply(sessions = listOf(row("a"), row("codex:new")), next = 41)
                41 -> DesktopReply(next = 83)
                else -> DesktopReply(sessions = listOf(row("a"), row("b").copy(updated = 999)))
            }
        }
        assertEquals(listOf(0, 41, 83), calls)
        assertEquals(listOf("b", "a"), rows.map { it.id })
        assertEquals(listOf("demo", "demo"), rows.map { it.project })
    }

    @Test fun restoredLabelUsesOriginalIdAcrossPagesAndStopsAtMatch() = runBlocking {
        val visits = mutableListOf<Int>()
        val match = readDesktopRows(true, find = "saved") { offset ->
            visits += offset
            if (offset == 0) DesktopReply(sessions = listOf(row("other").copy(title = "saved")), next = 1)
            else DesktopReply(sessions = listOf(row("saved")), next = 2)
        }
        assertEquals(listOf(0, 1), visits)
        assertEquals("saved", match.single().id)
        assertEquals("demo", match.single().project)
        assertTrue(readDesktopRows(true, find = "codex:new") { DesktopReply(sessions = listOf(row("codex:new"))) }.isEmpty())
    }

    @Test fun invalidPageDoesNotLeakPartialList() {
        assertThrows(DesktopFailure::class.java) { runBlocking { readDesktopRows(true) { DesktopReply(sessions = listOf(row("a")), next = 0) } } }
        assertThrows(DesktopFailure::class.java) { runBlocking { readDesktopRows(true) { if (it != 0) throw DesktopFailure("locked") else DesktopReply(sessions = listOf(row("a")), next = 4) } } }
    }

    @Test fun desktopNotebookCannotSeePhoneOrAnotherComputersNotes() {
        val request = ChatRecordsRequest(notebookSession = "desktop:pc1:a", includeLegacy = false)
        assertTrue(request.includes("desktop:pc1:a"))
        assertFalse(request.includes(null))
        assertFalse(request.includes("desktop:pc2:a"))
        assertFalse(request.includes("desktop:pc1:b"))
        assertTrue(ChatRecordsRequest(notebookSession = "phone").includes(null))
    }

    @Test fun remotePickerUsesOnlyLiveModelsAndNoMadeUpLimit() {
        val model = DesktopModel("pc", "fast", efforts = listOf(DesktopEffort("high", "High")))
        val routes = remoteModelRoutes(listOf(model, model, model.copy(model = "old", stale = true)), "Default") { _, name -> name }
        val route = routes.single()
        assertEquals(listOf("fast"), route.models)
        assertNull(route.window("fast"))
        assertEquals(listOf("@default", "high"), route.levels("fast").map { it.first })
        assertNull(route.defaultLevel("fast"))
    }

    @Test fun remotePickerUsesNativeStopsAndDoesNotPinImplicitDefault() {
        val entry = DesktopModel("p", "a", providerName = "Cloud", window = 128000, defaultEffort = "medium",
            efforts = listOf("low", "medium", "high").map { DesktopEffort(it, it) })
        val route = remoteModelRoutes(listOf(entry), "Default") { id, _ -> id }.single()
        assertEquals("Cloud", route.name)
        assertEquals(128000L, route.window("a"))
        assertEquals("medium", route.defaultLevel("a"))
        assertEquals(listOf("low", "medium", "high"), route.levels("a").map { it.first })
        assertEquals("", entry.confirmedEffort(entry, "medium", false))
        assertEquals("", entry.confirmedEffort(entry.copy(provider = "other", effort = "high"), "medium", false))
        assertEquals("high", entry.confirmedEffort(entry.copy(effort = "high"), "high", false))
        assertEquals("medium", entry.confirmedEffort(entry, "medium", true))
    }

    @Test fun replyMetricsUseTheSameDenominatorAndOnlyTimedOutput() {
        val usage = DesktopUsage(400, 125, 800, 100, 20, 1000, 1, 1)
        val stats = DesktopStats(usage, 1000, 5000, 300, 100, 2000).metrics()
        assertEquals(1300L, stats.usage.input)
        assertEquals(0.8, stats.usage.cacheHitRate!!, 0.0)
        assertTrue(stats.usage.displayHitRate().startsWith("≈"))
        assertEquals(4000L, stats.elapsed)
        assertEquals(50.0, stats.rate!!, 0.0)
        assertTrue(stats.approximate)
        assertNull(DesktopStats(usage).metrics().rate)
        assertEquals("?", DesktopUsage(uncached = 10).asUsage().displayHitRate())
        assertEquals(0.0, DesktopUsage(uncached = 10, reportedInput = 10).asUsage().cacheHitRate!!, 0.0)
    }

    @Test fun legacyReadAndOlderPageDoNotOverwriteTheLiveSummary() {
        val legacy = kotlinx.serialization.json.Json.decodeFromString<DesktopReply>("""{"messages":[{"seq":3,"role":"assistant","text":"a"}]}""")
        assertNull(legacy.summary)
        assertNull(legacy.messages.single().stats)
        val current = legacy.copy(summary = DesktopMetrics(turns = 8))
        assertEquals(8, current.mergePage(legacy.copy(summary = DesktopMetrics(turns = 2)), true).summary?.turns)
    }

    @Test fun findUsesRealSequenceAndClearsOnSwitch() {
        val items = listOf(DesktopMessage(4, "user", "question"), DesktopMessage(9, "assistant", "Answer"),
            DesktopMessage(19, "user", "question"))
        assertEquals(listOf(19L, 4L), desktopMatches(items, "").map { it.seq })
        assertEquals(9L, desktopMatches(items, " answer ").single().seq)
        val browser = DesktopBrowse()
        browser.select(row("a"))
        browser.session = DesktopSummary(null, false, 3, timeline = items)
        browser.jumpTo = 4
        browser.olderRequested = true
        browser.select(row("b"))
        assertNull(browser.session)
        assertNull(browser.jumpTo)
        assertFalse(browser.olderRequested)
    }
}
