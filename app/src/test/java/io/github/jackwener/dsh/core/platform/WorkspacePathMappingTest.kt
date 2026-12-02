package io.github.jackwener.dsh.core.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspacePathMappingTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun canonicalPrivateHomeMapsToTheMountedAliasInLinux() {
        val androidData = temporary.newFolder("android-data")
        val home = File(androidData, "files/home").apply { mkdirs() }
        val project = File(home, "old project/src").apply { mkdirs() }
        val result = File(project, "output.txt").apply { writeText("original") }
        val mountedHomePath = File(temporary.root, "mounted-data/files/home").path
        // Model Android's two spellings without needing elevated symlink privileges on Windows.
        val mountedHome = object : File(mountedHomePath) {
            override fun getCanonicalFile(): File = home.canonicalFile
        }

        assertEquals(mountedHome.path, Workspace.pathForLinux(mountedHome, home.canonicalPath))
        val mountedProject = File(mountedHome, "old project/src")
        assertEquals(mountedProject.path, Workspace.pathForLinux(mountedHome, project.canonicalPath))
        assertEquals("home/old project/src/output.txt", Workspace.docIdOf(mountedHome, result))
    }

    @Test fun sharedStorageAndSiblingDirectoriesAreLeftAlone() {
        val home = temporary.newFolder("home")
        val sibling = temporary.newFolder("homework")
        val shared = "/storage/emulated/0/agent/Project"

        assertEquals(shared, Workspace.pathForLinux(home, shared))
        assertEquals(sibling.path, Workspace.pathForLinux(home, sibling.path))
        assertNull(Workspace.docIdOf(home, sibling))
    }
}
