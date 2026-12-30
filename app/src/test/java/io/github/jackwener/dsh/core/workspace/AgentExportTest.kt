package io.github.jackwener.dsh.core.workspace

import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentExportTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun permitsOnlyNonRestrictedPrimaryStorageSubdirectories() {
        assertEquals("/Documents/导出文件", primaryExportFolderLabel("primary:Documents/导出文件"))
        assertEquals("/agent", primaryExportFolderLabel("primary:agent"))
        for (id in listOf("primary:", "primary:/", "primary:Android", "primary:android/obb/pkg", "primary:Android/data/pkg",
            "primary:Documents/../Android", "primary:Documents//Agent", "primary:Documents\\Agent", "ABCD-1234:Documents", "root:42")) {
            assertNull(id, primaryExportFolderLabel(id))
        }
    }

    @Test fun automaticAgentFolderCanOnlyBeADirectChildOfItsPersistedTree() {
        assertEquals("/Documents/SugarDot", exportDocumentLabel("primary:Documents", "primary:Documents/SugarDot"))
        assertEquals("/Documents/Agent", exportDocumentLabel("primary:Documents", "primary:Documents/Agent"))
        assertEquals("/Documents/agent", exportDocumentLabel("primary:Documents", "primary:Documents/agent"))
        assertEquals("/Documents", exportDocumentLabel("primary:Documents", "primary:Documents"))
        assertNull(exportDocumentLabel("primary:Documents", "primary:Documents2/Agent"))
        assertNull(exportDocumentLabel("primary:Documents", "primary:Documents/Elsewhere"))
        assertNull(exportDocumentLabel("primary:Documents", "primary:Documents/Elsewhere/Agent"))
    }

    @Test fun specificModelDestinationCanOnlyMatchTheCurrentlyAuthorizedFolder() {
        val selected = "/Documents/Other folder"
        for (request in listOf(selected, "Documents/Other folder", "/sdcard$selected", "/storage/emulated/0$selected/")) {
            assertTrue(request, matchesExportFolder(request, selected))
        }
        for (request in listOf("/Documents", "/Documents/Other folder/nested", "/sdcard/Android/Other folder", "/sdcard/../Documents/Other folder")) {
            assertFalse(request, matchesExportFolder(request, selected))
        }
    }

    @Test fun approvalCannotSurviveFolderChangeRevocationOrReselection() {
        val approved = AgentExportDestination("/Documents", "content://example/tree", "primary:Documents", "approval")
        requireAgentExportDestination(approved, approved.copy())
        assertThrows(WorkspaceConflictException::class.java) { requireAgentExportDestination(approved, null) }
        assertThrows(WorkspaceConflictException::class.java) { requireAgentExportDestination(approved, approved.copy(revision = "reselected")) }
        assertThrows(WorkspaceConflictException::class.java) {
            requireAgentExportDestination(approved, approved.copy(label = "/Documents/Agent", documentId = "primary:Documents/Agent"))
        }
    }

    @Test fun refusesAnExportQueuedBeforeItsProjectDirectoryChanged() {
        val approved = WorkspaceBinding("chat", "project", "/workspace/first")
        assertSame(approved, requireAgentExportBinding(approved, approved.copy()))
        assertThrows(WorkspaceConflictException::class.java) {
            requireAgentExportBinding(approved, approved.copy(rootPath = "/workspace/second", pendingProjectRoot = true))
        }
        assertThrows(WorkspaceConflictException::class.java) { requireAgentExportBinding(approved, null) }
    }

    @Test fun acceptsOnlyNonemptyRelativeFileSegments() {
        assertEquals(listOf("report space", "结果.json"), agentExportSegments("report space/结果.json"))
        for (input in listOf("", "/out.txt", "out/", "a//b", "../out.txt", "a/../out.txt", "./out.txt", "a\\out.txt", "a\u0000b")) {
            assertThrows(input, IllegalArgumentException::class.java) { agentExportSegments(input) }
        }
    }

    @Test fun sourceMustBeAnExistingPlainFileInsideWorkspace() {
        val root = temporary.newFolder("workspace").canonicalFile
        val nested = File(root, "artifacts").apply { mkdir() }
        val file = File(nested, "result.json").apply { writeText("{}") }
        assertEquals(file, exportSource(root, agentExportSegments("artifacts/result.json")))
        assertThrows(IllegalArgumentException::class.java) { exportSource(root, agentExportSegments("artifacts")) }
        assertThrows(FileNotFoundException::class.java) { exportSource(root, agentExportSegments("artifacts/missing.json")) }
    }

    @Test fun refusesLinksInAnyPathSegment() {
        val root = temporary.newFolder("workspace").canonicalFile
        val source = File(root, "result.json").apply { writeText("{}") }
        val outside = temporary.newFolder("outside").canonicalFile
        File(outside, "result.json").writeText("{}")
        try {
            Files.createSymbolicLink(File(root, "file-link").toPath(), source.toPath())
            Files.createSymbolicLink(File(root, "directory-link").toPath(), outside.toPath())
        } catch (failure: Exception) {
            assumeNoException("符号链接权限不可用", failure)
        }
        assertThrows(IllegalArgumentException::class.java) { exportSource(root, agentExportSegments("file-link")) }
        assertThrows(IllegalArgumentException::class.java) { exportSource(root, agentExportSegments("directory-link/result.json")) }
    }

    @Test fun exportOnlyReportsDirectoriesItCreated() {
        val root = temporary.newFolder("exports").canonicalFile
        val group = File(root, "默认对话").apply { mkdir() }
        val created = mutableListOf<File>()
        val file = reserveExportFile(root, listOf(group.name, "chat"), "first.txt") { created.add(it) }
        reserveExportFile(root, listOf(group.name, "chat"), "second.txt") { created.add(it) }
        assertEquals(listOf(file.parentFile), created)
    }

    @Test fun onlyReleaseTheSameEmptyDirectoryAfterTheLastBinding() {
        val workspace = temporary.newFolder("internal").canonicalFile
        val folder = temporary.newFolder("external").canonicalFile
        // Android supplies device and inode via lstat. JVM test files may have no fileKey.
        fun eligible(index: WorkspaceIndex = WorkspaceIndex(), current: String? = "1:42") =
            canReleaseExport(folder, "1:42", current, workspace, index)
        assertFalse(eligible(current = null))
        assertFalse(eligible(WorkspaceIndex(error = "unreadable")))
        val fork = WorkspaceBinding("fork", null, workspace.path)
        assertFalse(eligible(WorkspaceIndex(bindings = mapOf("fork" to fork))))
        val moved = fork.copy(rootPath = "other", defaultRoot = workspace.path)
        assertFalse(eligible(WorkspaceIndex(bindings = mapOf("fork" to moved))))
        assertFalse(eligible(WorkspaceIndex(projects = listOf(ProjectEntry("id", "project", folder.path)))))
        val hidden = File(folder, ".keep").apply { createNewFile() }
        assertFalse(eligible())
        assertTrue(hidden.delete())
        val child = File(folder, "empty").apply { mkdir() }
        assertFalse(eligible())
        assertTrue(child.delete())
        assertTrue(eligible())
        assertFalse(eligible(current = "1:43"))
        assertFalse(eligible(current = "2:42"))
    }

    @Test fun choosesFreeNamesWithoutOverwritingOrChangingExtensions() {
        assertEquals("report.json", nextAgentExportName("report.json", setOf("else.json")))
        assertEquals("report (3).json", nextAgentExportName("report.json", setOf("REPORT.json", "report (2).json")))
        assertEquals(".notes (2)", nextAgentExportName(".notes", setOf(".notes")))
    }
}
