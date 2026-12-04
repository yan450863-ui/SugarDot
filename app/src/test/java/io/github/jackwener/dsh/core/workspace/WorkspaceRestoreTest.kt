package io.github.jackwener.dsh.core.workspace

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceRestoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `restoring a modified text verifies both versions`() {
        val root = temporary.newFolder()
        val file = File(root, "note.md").apply { writeText("after") }
        val change = WorkspaceChange("note.md", "modified", beforeText = "before", afterText = "after")
        assertEquals(FileVerification.Matches, WorkspaceRestore.verify(root, change))
        WorkspaceRestore.restore(root, change)
        assertEquals("before", file.readText())
        assertEquals(FileVerification.Changed, WorkspaceRestore.verify(root, change))
    }

    @Test fun `later edits and recreated deleted files are protected`() {
        val root = temporary.newFolder()
        val file = File(root, "note.md").apply { writeText("user changed it") }
        val modified = WorkspaceChange("note.md", "modified", beforeText = "before", afterText = "after")
        assertThrows(IllegalArgumentException::class.java) { WorkspaceRestore.restore(root, modified) }
        val deleted = WorkspaceChange("note.md", "deleted", beforeText = "before")
        assertThrows(IllegalArgumentException::class.java) { WorkspaceRestore.restore(root, deleted) }
        assertEquals("user changed it", file.readText())
    }

    @Test fun `removed text is restored and added files go to project trash`() {
        val root = temporary.newFolder()
        WorkspaceRestore.restore(root, WorkspaceChange("folder/note.md", "deleted", beforeText = "restored"))
        val file = File(root, "folder/note.md")
        assertEquals("restored", file.readText())
        WorkspaceRestore.restore(root, WorkspaceChange("folder/note.md", "added", afterText = "restored"))
        assertFalse(file.exists())
        assertEquals("restored", File(root, ".sugardot-trash").walkTopDown().first { it.isFile }.readText())
    }

    @Test fun `metadata only and escaping paths never restore`() {
        val root = temporary.newFolder()
        val change = WorkspaceChange("large.bin", "modified", beforeSize = 500_000, afterSize = 600_000)
        assertEquals(FileVerification.Unrecorded, WorkspaceRestore.verify(root, change))
        assertThrows(IllegalArgumentException::class.java) { WorkspaceRestore.restore(root, change) }
        assertThrows(IllegalArgumentException::class.java) { WorkspaceRestore.restore(root, WorkspaceChange("../outside", "deleted", beforeText = "bad")) }
    }
}
