package io.github.jackwener.dsh.core.workspace

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.session.pendingSessionDirectory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class WorkspaceMoveTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test fun pendingMoveRejectsStaleCwdButHonorsNewSubfolder() = runBlocking {
        val repo = WorkspaceRepository(app)
        val old = repo.ensure("chat")
        val project = repo.createProject("新项目")
        val folder = File(project.path, "子文件夹").apply { mkdir() }
        assertEquals(project.path, pendingSessionDirectory(project.path, old.rootPath))
        assertEquals(project.path, pendingSessionDirectory(project.path, null))
        assertEquals(folder.path, pendingSessionDirectory(project.path, folder.path))
    }

    @Test fun movesOnlyOneBindingAndReturnsToOriginalFilesAcrossRestart() = runBlocking {
        val repo = WorkspaceRepository(app)
        val original = repo.ensure("chat")
        val first = repo.createProject("甲")
        val second = repo.createProject("乙")
        val other = repo.selectProject("other", first.id)
        repo.setSelectedProject(first.id)
        val ownFile = File(original.rootPath, "same.txt").apply { writeText("private") }
        val sharedFile = File(first.path, "same.txt").apply { writeText("shared") }
        assertTrue(repo.moveSessionToProject("chat", first.id))
        assertTrue(repo.moveSessionToProject("chat", second.id))
        val reopened = WorkspaceRepository(app)
        val moved = checkNotNull(reopened.binding("chat"))
        assertEquals(second.path, moved.rootPath)
        assertEquals(second.id, moved.projectId)
        assertTrue(moved.pendingProjectRoot)
        assertFalse(reopened.moveSessionToProject("chat", second.id))
        reopened.markProjectRootApplied("chat", first.path)
        assertEquals(moved, reopened.binding("chat"))
        reopened.markProjectRootApplied("chat", second.path)
        assertFalse(checkNotNull(reopened.binding("chat")).pendingProjectRoot)
        assertTrue(reopened.moveSessionToProject("chat", null))
        assertEquals(original.copy(pendingProjectRoot = true), reopened.binding("chat"))
        assertEquals(first.id, reopened.state.value.selectedProjectId)
        assertEquals(other, reopened.binding("other"))
        assertEquals("private", ownFile.readText())
        assertEquals("shared", sharedFile.readText())
        assertFalse(File(second.path, "same.txt").exists())
    }

    @Test fun defaultDestinationNeverReusesProjectOrAnotherChatsFolder() = runBlocking {
        val repo = WorkspaceRepository(app)
        val original = repo.ensure("chat")
        val project = repo.createProject("项目")
        repo.inherit("chat", "fork")
        repo.moveSessionToProject("chat", project.id)
        repo.selectProject("other", project.id)
        for (id in listOf("chat", "other")) {
            assertTrue(repo.moveSessionToProject(id, null))
            val binding = checkNotNull(repo.binding(id))
            assertNull(binding.projectId)
            assertTrue(binding.pendingProjectRoot)
            assertEquals(repo.defaultChatsDirectory().canonicalFile, File(binding.rootPath).parentFile)
            assertNotEquals(original.rootPath, binding.rootPath)
        }
        assertNotEquals(repo.binding("chat")?.rootPath, repo.binding("other")?.rootPath)
        assertEquals(original.copy(sessionId = "fork"), repo.binding("fork"))
    }

    @Test fun missingDestinationAndFailedIndexWriteKeepPreviousBinding() = runBlocking {
        val repo = WorkspaceRepository(app)
        val original = repo.ensure("chat")
        val project = repo.createProject("可用")
        val missing = repo.createProject("失效")
        assertTrue(File(missing.path).delete())
        for (target in listOf("unknown", missing.id)) {
            assertThrows(IOException::class.java) { runBlocking { repo.moveSessionToProject("chat", target) } }
        }
        val blocker = File(app.filesDir, "workspaces/index.json.new").apply { mkdir() }
        File(blocker, "occupied").writeText("occupied")
        assertThrows(IOException::class.java) { runBlocking { repo.moveSessionToProject("chat", project.id) } }
        assertEquals(original, repo.binding("chat"))
        assertEquals(original, WorkspaceRepository(app).binding("chat"))
    }
}
