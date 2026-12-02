package io.github.jackwener.dsh.core.workspace

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceFilesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun pathsStayInsideTheProject() {
        val root = temporary.newFolder("project")
        assertEquals(File(root, "src/main.py"), WorkspaceFiles.resolve(root, "src/main.py"))
        assertThrows(IllegalArgumentException::class.java) { WorkspaceFiles.resolve(root, "../other") }
        assertThrows(IllegalArgumentException::class.java) { WorkspaceFiles.resolve(root, root.absolutePath) }
        assertThrows(IllegalArgumentException::class.java) { WorkspaceFiles.validName("../project") }
        assertFalse(WorkspaceFiles.inside(root, File(root.parentFile, "project-other")))
    }

    @Test fun staleRuleEditsDoNotOverwriteExternalChanges() {
        val root = temporary.newFolder("rules")
        val empty = WorkspaceFiles.readText(root, "AGENTS.md")
        assertFalse(empty.exists)
        assertNull(empty.revision)
        val saved = WorkspaceFiles.writeText(root, "AGENTS.md", "Original instructions", empty.revision)
        File(root, "AGENTS.md").writeText("External update")
        assertThrows(WorkspaceConflictException::class.java) {
            WorkspaceFiles.writeText(root, "AGENTS.md", "Stale editor", saved.revision)
        }
        assertEquals("External update", File(root, "AGENTS.md").readText())
        assertEquals(listOf("AGENTS.md"), root.listFiles()!!.map { it.name })
    }

    @Test fun truncatedTextCannotBeSavedOverTheFullFile() {
        val root = temporary.newFolder("large")
        val source = File(root, "large.txt").apply { writeText("x".repeat(500)) }
        val text = WorkspaceFiles.readText(root, "large.txt", 40)
        assertTrue(text.truncated)
        assertEquals(40, text.text.length)
        assertNull(text.revision)
        assertThrows(WorkspaceConflictException::class.java) {
            WorkspaceFiles.writeText(root, "large.txt", "short", text.revision)
        }
        assertEquals(500L, source.length())
    }

    @Test fun renamesNeverReplaceExistingFiles() {
        val root = temporary.newFolder("rename")
        File(root, "first.txt").writeText("first")
        File(root, "second.txt").writeText("second")
        assertThrows(WorkspaceConflictException::class.java) { WorkspaceFiles.rename(root, "first.txt", "second.txt") }
        assertEquals("first", File(root, "first.txt").readText())
        assertEquals("second", File(root, "second.txt").readText())
        assertThrows(IllegalArgumentException::class.java) { WorkspaceFiles.delete(root, "") }
    }
}
