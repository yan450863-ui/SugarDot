package io.github.jackwener.dsh.core.workspace

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.platform.Workspace
import io.github.jackwener.dsh.core.session.MainConversation
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class WorkspaceRepositoryTest {
    private lateinit var app: Application
    private lateinit var root: File

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        File(app.filesDir, "workspaces").deleteRecursively()
        root = File(Workspace.home(app), "project-test").apply { mkdirs() }
    }

    @Test
    fun privateDirectoriesInitializeAndKeepSeparateProjectFilesOnRelaunch() = runBlocking {
        val repository = WorkspaceRepository(app)
        assertEquals(SharedDirectoryState.Unchecked, repository.sharedDirectoryState.value)
        assertEquals(File(app.filesDir, "agent"), repository.rootDirectory())
        assertEquals(SharedDirectoryState.Ready, repository.initializeSharedDirectory())
        assertTrue(repository.defaultChatsDirectory().isDirectory)
        val newChat = repository.ensure("default-chat")
        assertEquals(repository.defaultChatsDirectory().canonicalFile, File(newChat.rootPath).parentFile)
        val project = repository.createProject("验收项目")
        assertEquals(File(repository.rootDirectory(), project.name).canonicalPath, project.path)
        assertFalse(repository.isPrivateWorkspace(File(app.filesDir, "workspaces/index.json").path))
        val existing = File(project.path, "existing.txt").apply { writeText("keep") }

        val reopened = WorkspaceRepository(app)
        assertEquals(SharedDirectoryState.Ready, reopened.initializeSharedDirectory())
        assertEquals(SharedDirectoryState.Ready, reopened.sharedDirectoryState.value)
        assertEquals(project, reopened.project(project.id))
        assertEquals(newChat, reopened.ensure("default-chat"))
        assertEquals("keep", existing.readText())
    }

    @Test
    fun mainConversationReopensItsOwnWorkspaceWithoutChangingOldProjectsOrChats() = runBlocking {
        val repo = WorkspaceRepository(app)
        val defaultChat = repo.ensure("existing-chat")
        val project = repo.createProject("Existing project")
        repo.selectProject("project-chat", project.id)
        repo.setSelectedProject(project.id)
        val main = (1..3).map { async { repo.ensure(MainConversation.ID, defaultChat.rootPath) } }.awaitAll().distinct().single()
        val directory = File(main.rootPath)
        assertEquals(repo.rootDirectory().canonicalFile, directory.parentFile)
        assertTrue(repo.isPrivateWorkspace(main.rootPath))
        assertNull(main.projectId)
        assertFalse(main.legacy)
        repo.createFile(MainConversation.ID, "", "note.txt", "main chat only")

        val reopened = WorkspaceRepository(app)
        assertEquals(main, reopened.ensure(MainConversation.ID))
        assertEquals("main chat only", reopened.readText(MainConversation.ID, "note.txt").text)
        assertEquals(defaultChat, reopened.ensure("existing-chat"))
        assertEquals(project.path, reopened.ensure("project-chat").rootPath)
        assertEquals(project.id, reopened.state.value.selectedProjectId)
        assertFalse(reopened.listFiles("existing-chat").any { it.name == "note.txt" })
        assertFalse(reopened.listPrivateProjectDirectories("").any { it.name == directory.name })
    }

    @Test
    fun mainConversationWorkspaceCannotBecomeAProject() = runBlocking {
        val repo = WorkspaceRepository(app)
        val project = repo.createProject("Project")
        val main = repo.ensure(MainConversation.ID)
        val directory = File(main.rootPath)
        val nested = File(directory, "nested").apply { mkdir() }
        assertTrue(runCatching { repo.selectProject(MainConversation.ID, project.id) }.isFailure)
        assertTrue(runCatching { repo.promote(MainConversation.ID, "Main") }.isFailure)
        assertTrue(runCatching { repo.attachFolder(main.rootPath) }.isFailure)
        assertTrue(runCatching { repo.attachFolder(nested.path) }.isFailure)
        assertTrue(runCatching { repo.createProject("Child project", File(directory, "new").path) }.isFailure)
        assertTrue(runCatching { repo.inspectProjectDirectory(main.rootPath) }.isFailure)
        assertEquals(main, repo.ensure(MainConversation.ID))
        assertEquals(listOf(project), repo.state.value.projects)
    }

    @Test
    fun privateDirectoryConflictPreservesTheExistingFile() = runBlocking {
        val repository = WorkspaceRepository(app)
        val existing = repository.rootDirectory().apply { writeText("existing file") }

        assertEquals(SharedDirectoryState.Unavailable, repository.initializeSharedDirectory())
        assertEquals("existing file", existing.readText())
    }

    @Test fun folderRegistrationIsStableAndDoesNotOverwriteInstructions() = runBlocking {
        File(root, "AGENTS.md").writeText("existing project")
        val repository = WorkspaceRepository(app)
        val first = repository.attachFolder(root.path, "Project")
        val second = repository.attachFolder(File(root, ".").path, "Other name")
        assertEquals(first.id, second.id)
        assertEquals(1, repository.state.value.projects.size)
        assertEquals("existing project", File(root, "AGENTS.md").readText())
        repository.selectProject("first-chat", first.id)
        repository.setSelectedProject(first.id)
        val restored = WorkspaceRepository(app)
        assertEquals(File(app.filesDir, "workspaces/index.json").readText(), first.id, restored.binding("first-chat")?.projectId)
        assertEquals(first.id, restored.state.value.selectedProjectId)
    }

    @Test fun mutationsReloadLatestIndexAndUnbindingPreservesFiles() = runBlocking {
        val first = WorkspaceRepository(app)
        val second = WorkspaceRepository(app)
        val project = first.attachFolder(root.path)
        first.selectProject("first", project.id)
        second.selectProject("second", project.id)
        val persisted = WorkspaceRepository(app)
        assertNotNull(File(app.filesDir, "workspaces/index.json").readText(), persisted.binding("first"))
        assertNotNull(persisted.binding("second"))
        File(root, "keep.txt").writeText("keep")
        persisted.selectProject("first", null)
        assertNull(persisted.binding("first"))
        assertEquals("keep", File(root, "keep.txt").readText())
    }

    @Test fun selectedProjectIsRetainedWhenItsDirectoryDisappears() = runBlocking {
        val repository = WorkspaceRepository(app)
        val project = repository.attachFolder(root.path)
        assertTrue(root.deleteRecursively())
        val binding = repository.selectProject("chat", project.id)
        assertEquals(project.path, binding?.rootPath)
        assertThrows(WorkspaceAccessException::class.java) { runBlocking { repository.ensure("chat") } }
        assertEquals(project.id, WorkspaceRepository(app).binding("chat")?.projectId)
    }

    @Test fun corruptedIndexIsPreservedAndBlocksWrites() = runBlocking {
        val directory = File(app.filesDir, "workspaces").apply { mkdirs() }
        val file = File(directory, "index.json").apply { writeText("broken-json") }
        val repository = WorkspaceRepository(app)
        assertNotNull(repository.state.value.error)
        assertTrue(runCatching { repository.attachFolder(root.path) }.isFailure)
        assertEquals("broken-json", file.readText())
    }

    @Test fun incompleteAtomicWriteKeepsThePreviousIndex() = runBlocking {
        val repository = WorkspaceRepository(app)
        val project = repository.attachFolder(root.path)
        File(app.filesDir, "workspaces/index.json.new").writeText("unfinished")
        val restored = WorkspaceRepository(app)
        assertEquals(project, restored.project(project.id))
        assertNull(restored.state.value.error)
        restored.selectProject("retried", project.id)
        assertEquals(project.id, WorkspaceRepository(app).binding("retried")?.projectId)
    }

    @Test fun failedWriteDoesNotPublishAnUnsavedBinding() = runBlocking {
        val repository = WorkspaceRepository(app)
        val project = repository.attachFolder(root.path)
        val blocker = File(app.filesDir, "workspaces/index.json.new").apply { mkdir() }
        File(blocker, "occupied").writeText("occupied")
        assertThrows(IOException::class.java) { runBlocking { repository.selectProject("unsaved", project.id) } }
        assertNull(repository.binding("unsaved"))
        assertNull(WorkspaceRepository(app).binding("unsaved"))
        assertEquals(project, WorkspaceRepository(app).project(project.id))
    }

    @Test fun parallelRepositoriesPreserveAllBindings() = runBlocking {
        val project = WorkspaceRepository(app).attachFolder(root.path)
        val repositories = List(8) { WorkspaceRepository(app) }
        val bound = repositories.mapIndexed { index, repository ->
            async { repository.selectProject("parallel-$index", project.id) }
        }.awaitAll()
        val persisted = WorkspaceRepository(app)
        assertEquals(repositories.size, persisted.state.value.bindings.size)
        assertTrue(bound.all { it != null && persisted.binding(it.sessionId) == it })
    }

    @Test fun repeatedBaselineKeepsChangesAcrossResumedPrompts() = runBlocking {
        val changes = WorkspaceChanges(app)
        val source = File(root, "work.txt").apply { writeText("original") }
        changes.captureBefore("resume-test", root.path)
        source.writeText("partial result")
        changes.captureBefore("resume-test", root.path)
        source.writeText("completed")
        changes.captureAfter("resume-test", root.path)
        val difference = changes.latest("resume-test")!!.changes.single { it.relativePath == "work.txt" }
        assertEquals("original", difference.beforeText)
        assertEquals("completed", difference.afterText)
        changes.captureBefore("resume-test", root.path)
        source.writeText("next turn")
        changes.captureAfter("resume-test", root.path)
        assertEquals("completed", changes.latest("resume-test")!!.changes.single().beforeText)
    }

}
