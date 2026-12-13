package io.github.jackwener.dsh.feature.sessiondetails

import io.github.jackwener.dsh.core.workspace.WorkspaceChange
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class ChangeDiffTest {
    private fun diff(a: String, b: String) = taskDiff(WorkspaceChange("main.kt", "modified", beforeText = a, afterText = b))

    @Test fun addedDeletedAndMetadataAreDistinct() {
        assertEquals(2, taskDiff(WorkspaceChange("a", "added", afterText = "x\ny\n")).added)
        assertEquals(1, taskDiff(WorkspaceChange("b", "deleted", beforeText = "x")).removed)
        val missing = taskDiff(WorkspaceChange("c", "modified", beforeText = "abc"))
        assertTrue(missing.rows.isEmpty() && missing.note != null)
        assertTrue(diff("abc", "abc\n").raw.contains("No newline"))
        assertEquals(1, diff("abc\r\n", "abc\n").removed)
    }

    @Test fun rowsReconstructBothVersions() {
        val seed = Random(58)
        fun source(size: Int) = List(size) { seed.nextInt(6) }.joinToString("\n")
        for (size in listOf(3, 8, 43, 1700)) repeat(10) {
            val a = source(size)
            val b = source(size + 1)
            val d = diff(a, b)
            assertEquals(a, d.rows.filter { it.old != null }.joinToString("") { it.text })
            assertEquals(b, d.rows.filter { it.new != null }.joinToString("") { it.text })
            assertEquals((1..size).toList(), d.rows.mapNotNull { it.old })
            assertEquals((1..size + 1).toList(), d.rows.mapNotNull { it.new })
        }
    }

    @Test fun collapseKeepsContextAndEveryChange() {
        val a = (1..2000).joinToString("\n")
        val doc = diff(a, a.replace("\n13\n", "\n例\n").replace("\n1900\n", "\n另\n"))
        val lines = condensedLines(doc.rows)
        assertEquals(2, doc.added)
        assertEquals(2, doc.removed)
        assertEquals(3, lines.count { it.mark == '@' })
        assertTrue(lines.size < 30)
        assertEquals(listOf(13, 1900), lines.filter { it.mark == '+' }.map { it.new })
    }

    @Test fun separateGitContextsAndHunks() {
        val patch = "diff --git a/稿 件.md b/稿 件.md\n--- a/稿 件.md\t\n+++ b/稿 件.md\t\n@@ -12,1 +12,2 @@\n-old\n+new\n+++ text\n@@ -70 +71 @@\n 末尾\n"
        val files = gitFiles(buildJsonObject {
            put("staged", patch + "diff --git a/f b/f\ndeleted file mode 100644\n--- a/f\n+++ /dev/null\n@@ -1 +0,0 @@\n-x\n")
            put("working", patch); put("untracked", "目录/新增\n")
        })
        assertEquals(listOf("稿 件.md", "f", "稿 件.md", "目录/新增"), files.map { it.path })
        assertTrue(files[1].deleted)
        val doc = gitDiffDocument(files.first())
        assertEquals(2, doc.added)
        assertEquals(1, doc.removed)
        assertEquals(71, doc.rows.last().new)
        assertEquals(patch, doc.raw)
        assertNull(doc.before)
        assertTrue(gitDiffDocument(files.last()).rows.isEmpty())
    }

    @Test fun fullContextRetainsBothFileVersionsIncludingMissingNewline() {
        val input = "diff --git a/a b/a\n--- a/a\n+++ b/a\n@@ -1,2 +1,2 @@\n header\r\n-before\n\\ No newline at end of file\n+after\n"
        val doc = gitDiffDocument(gitFiles(buildJsonObject { put("working", input); put("workingFull", true) }).single())
        assertEquals("header\r\nbefore", doc.before)
        assertEquals("header\r\nafter\n", doc.after)
    }
}
