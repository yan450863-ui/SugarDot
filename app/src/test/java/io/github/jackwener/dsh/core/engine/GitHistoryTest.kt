package io.github.jackwener.dsh.core.engine

import io.github.jackwener.dsh.feature.conversation.gitLevels
import org.junit.Assert.*
import org.junit.Test
import io.github.jackwener.dsh.feature.conversation.contextRects
import io.github.jackwener.dsh.feature.conversation.contextPercent

class GitHistoryTest {
    @Test fun diffOnlyAcceptsFullObjectIds() {
        val id = "a".repeat(40)
        assertTrue(diffCommand(id, null).contains("--no-textconv"))
        assertTrue(diffCommand(id, id).endsWith("$id $id --"))
        assertThrows(IllegalArgumentException::class.java) { diffCommand("HEAD; echo bad", null) }
        assertThrows(IllegalArgumentException::class.java) { diffCommand(id, "--help") }
    }

    @Test fun mapMovesAndFillsBounds() {
        val first = contextRects(listOf(500L, 250L, 1L), .9f)
        val next = contextRects(listOf(500L, 250L, 1L), .25f)
        assertEquals(1f, first.values.sumOf { (it.width * it.height).toDouble() }.toFloat(), .001f)
        assertTrue(next.getValue(-1).width < first.getValue(-1).width)
        assertTrue(first.getValue(0).width * first.getValue(0).height > first.getValue(1).width * first.getValue(1).height)
        assertEquals("12.5%", contextPercent(125, 1000))
        assertEquals("<0.1%", contextPercent(1, 10000))
    }

    private fun record(hash: String, parents: String, refs: String = "") =
        listOf(hash, parents, "2026-12-27", refs, "说明 | 分支 • 1").joinToString(0.toChar().toString())

    @Test fun readsAuthorFromNewLogAndAcceptsOlderOutput() {
        val rows = parseHistory("main\n" + record("b", "a") + 0.toChar() + "林 | A\n" + record("a", "")).second
        assertEquals("林 | A", rows.first().author)
        assertEquals("", rows.last().author)
    }

    @Test fun mergeSplitsAndRejoins() {
        val (name, rows) = parseHistory(listOf("main", record("d", "b c", "HEAD -> main, tag: v2"),
            record("c", "a", "feature"), record("b", "a"), record("a", "")).joinToString("\n"))
        assertEquals("main", name)
        assertTrue(rows.first().current)
        assertEquals("tag: v2", rows.first().labels)
        assertEquals("说明 | 分支 • 1", rows.last().subject)
        val graph = gitLevels(rows)
        assertEquals(listOf(listOf("d"), listOf("b", "c"), listOf("a")), graph)
    }

    @Test fun longerBranchKeepsSharedParentBelowBothBranches() {
        val rows = parseHistory(listOf("main", record("d", "b c"), record("c", "e"),
            record("e", "a"), record("b", "a"), record("a", "missing")).joinToString("\n")).second
        assertEquals(listOf(listOf("d"), listOf("b", "c"), listOf("a", "e"), listOf("a")), gitLevels(rows))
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
