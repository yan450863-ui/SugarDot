package io.github.jackwener.dsh.core.engine

import io.github.jackwener.dsh.core.capability.tools.validateLinuxRoot
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LinuxToolProcessTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun defaultChatAndLegacyHomeRemainUsableAndRelativeCwdUsesTheSessionDirectory() {
        for (name in arrayOf("agent/默认对话/甲", "home")) {
            val root = folder.newFolder(*name.split('/').toTypedArray()).canonicalFile
            val current = File(root, "中文 项目").apply { mkdir() }
            val child = File(current, "src").apply { mkdir() }
            validateLinuxRoot(root, root, root)
            assertEquals(root, LinuxToolWorkspace.resolve(root, null, null).cwd)
            assertEquals(current, LinuxToolWorkspace.resolve(root, current.path, null).cwd)
            assertEquals(child, LinuxToolWorkspace.resolve(root, current.path, "src").cwd)
            assertEquals(root, LinuxToolWorkspace.resolve(root, current.path, "~").cwd)
        }
    }

    @Test fun canonicalAndLauncherSpellingsAgreeButSymlinkEscapesAreRejected() {
        val parent = folder.newFolder("data", "data").canonicalFile
        val user = folder.newFolder("data", "user")
        val alias = File(user, "0")
        try { Files.createSymbolicLink(alias.toPath(), parent.toPath()) }
        catch (error: java.nio.file.FileSystemException) { assumeNoException(error) }
        val root = File(parent, "app/files/agent/会话").apply { mkdirs() }
        val launcherRoot = File(alias, "app/files/agent/会话")
        validateLinuxRoot(root, root, launcherRoot)
        validateLinuxRoot(root, launcherRoot, launcherRoot)
        assertEquals(launcherRoot, LinuxToolWorkspace.resolve(launcherRoot, root.path, ".").cwd)
        val other = folder.newFolder("outside")
        Files.createSymbolicLink(File(root, "escape").toPath(), other.toPath())
        assertThrows(IllegalArgumentException::class.java) { LinuxToolWorkspace.resolve(root, null, "escape") }
    }

    @Test fun differentRootSiblingPrefixParentBadCwdAndReplacedBindingAreRejected() {
        val root = folder.newFolder("project").canonicalFile
        val sibling = folder.newFolder("project-other").canonicalFile
        for (path in listOf("..", "../project-other", sibling.path, "missing", "bad\u0000name")) {
            assertThrows(IllegalArgumentException::class.java) { LinuxToolWorkspace.resolve(root, null, path) }
        }
        assertThrows(IllegalArgumentException::class.java) { LinuxToolWorkspace.resolve(root, sibling.path, root.path) }
        assertThrows(IllegalArgumentException::class.java) { validateLinuxRoot(sibling, root, sibling) }
    }

    @Test fun toolMountsAreNarrowAndTheShellReceivesTheExactCommandAsOneArgument() {
        val workspace = File("/data/user/0/app/files/agent/默认对话/甲")
        val command = listOf("/bin/bash", "--noprofile", "--norc", "-c", "python3 -V && git --version")
        val args = LinuxEngineLauncher.prootArguments(File("/linux-v2/runtime"), command, workspace, listOf(workspace),
            File("/cache/resolv.conf"), File("/cache/tmp"))
        val mounts = args.zipWithNext().filter { it.first == "-b" }.map { it.second.substringBefore(':') }
        assertTrue(workspace.path in mounts)
        assertFalse(mounts.any { it in setOf("/dev", "/storage", "/sdcard", "/proc", "/sys", workspace.parent) })
        assertTrue("--kill-on-exit" in args && "-0" !in args)
        assertEquals(command, args.takeLast(command.size))
    }

    @Test fun outputOffsetsPreserveBothStreamsAndDoNotSplitUnicodePairs() {
        val output = LinuxToolOutput()
        output.drain("甲😀乙".byteInputStream(), false)
        output.drain("错误".byteInputStream(), true)
        val first = output.page(0, 2)
        assertEquals("甲", first.stdout)
        assertTrue(first.more)
        val second = output.page(first.next, 3)
        assertEquals("😀乙", second.stdout)
        val last = output.page(second.next)
        assertEquals("错误", last.stderr)
        assertFalse(last.more || last.truncated)
        assertThrows(IllegalArgumentException::class.java) { output.page(2) }
        assertThrows(IllegalArgumentException::class.java) { output.page(Int.MAX_VALUE) }
    }

    @Test fun capStillDrainsLongLinesAndLargeStreams() {
        val input = ("字".repeat(4095) + "😀" + "x".repeat(600_000)).byteInputStream()
        val output = LinuxToolOutput(4097)
        output.drain(input, true)
        val page = output.page(0)
        assertTrue(page.stderr.endsWith("😀"))
        assertEquals(4097, page.next)
        assertTrue(page.truncated)
        assertFalse(page.more)
        assertEquals(0, input.available())
    }
}
