package io.github.jackwener.dsh.core.engine

import io.github.jackwener.dsh.feature.conversation.gitLanes
import org.junit.Assert.*
import org.junit.Test

class GitHistoryTest {
    private fun record(hash: String, parents: String, refs: String = "") =
        listOf(hash, parents, "2026-12-27", refs, "说明 | 分支 • 1").joinToString(0.toChar().toString())

    @Test fun mergeSplitsAndRejoins() {
        val (name, rows) = parseHistory(listOf("main", record("d", "b c", "HEAD -> main, tag: v2"),
            record("c", "a", "feature"), record("b", "a"), record("a", "")).joinToString("\n"))
        assertEquals("main", name)
        assertTrue(rows.first().current)
        assertEquals("tag: v2", rows.first().labels)
        assertEquals("说明 | 分支 • 1", rows.last().subject)
        val graph = gitLanes(rows)
        assertEquals(listOf("b", "c"), graph[0].after)
        assertEquals(1, graph[1].lane)
        assertEquals(listOf("a"), graph[2].after)
        assertTrue(graph.last().after.isEmpty())
    }

    @Test fun detachedHeadCanFollowAnotherBranch() {
        val rows = parseHistory("HEAD\n" + record("a", "b", "main") + "\n" + record("b", "", "HEAD")).second
        assertFalse(rows.first().current)
        assertTrue(rows.last().current)
    }

    @Test fun unbornBranchHasNoFakeVersions() {
        assertTrue(parseHistory("main\n").second.isEmpty())
    }
}
