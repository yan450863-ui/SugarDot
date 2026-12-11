package io.github.jackwener.dsh.core.workspace

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceSnapshotsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun snapshotsSeeShellStyleChangesWithoutToolEvents() {
        val root = temporary.newFolder("project")
        File(root, "modified.txt").writeText("before")
        File(root, "deleted.txt").writeText("gone")
        val before = WorkspaceSnapshots.capture(root)
        File(root, "modified.txt").writeText("after")
        File(root, "deleted.txt").delete()
        File(root, "created.txt").writeText("new")
        File(root, "node_modules").mkdir()
        File(root, "node_modules/dependency.txt").writeText("ignored")
        val after = WorkspaceSnapshots.capture(root)
        val changed = WorkspaceSnapshots.changes(before, after).associateBy { it.relativePath }
        assertEquals(setOf("created.txt", "modified.txt", "deleted.txt"), changed.keys)
        assertEquals("added", changed.getValue("created.txt").kind)
        assertEquals("deleted", changed.getValue("deleted.txt").kind)
        assertEquals("before", changed.getValue("modified.txt").beforeText)
        assertEquals("after", changed.getValue("modified.txt").afterText)
        assertFalse(after.partial)
    }

    @Test fun incompleteScansDoNotClaimMissingFilesWereDeleted() {
        val before = WorkspaceSnapshot("/project", 1, mapOf("file.txt" to WorkspaceFileStamp(4, 1)), false)
        val partial = WorkspaceSnapshot("/project", 2, emptyMap(), true)
        assertTrue(WorkspaceSnapshots.changes(before, partial).isEmpty())
        assertEquals("deleted", WorkspaceSnapshots.changes(before, partial.copy(partial = false)).single().kind)
    }
}
