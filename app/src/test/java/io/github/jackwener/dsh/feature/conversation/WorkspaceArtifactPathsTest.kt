package io.github.jackwener.dsh.feature.conversation

import java.io.File
import io.github.jackwener.dsh.core.workspace.WorkspaceChange
import io.github.jackwener.dsh.core.workspace.WorkspaceChangeSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceArtifactPathsTest {
    @Test fun turnSummaryUsesOnlyChangeCountsAndMarksPartialSnapshots() {
        val changes = WorkspaceChangeSet("id", "chat", "/workspace", 1, 2, listOf(
            WorkspaceChange("private.txt", "modified"), WorkspaceChange("gone", "deleted"),
            WorkspaceChange("a", "added"), WorkspaceChange("b", "added")), true, "")
        assertEquals("≈文件 +2 −1 修改", changeSummary(changes))
        fun single(kind: String) = changeSummary(changes.copy(partial = false, changes = listOf(WorkspaceChange("a", kind))))
        assertEquals("文件 +1", single("added"))
        assertEquals("文件 −1", single("deleted"))
        assertEquals("文件修改", single("modified"))
        assertNull(changeSummary(changes.copy(changes = emptyList())))
    }

    private val root = File("/storage/emulated/0/agent/design")
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun acceptsEncodedNamesAndSharedStorageAliases() {
        assertEquals("图纸/设计 + 注释.svg", WorkspaceArtifactPaths.relativeLink(root,
            "./图纸/设计%20+%20注释.svg"))
        assertEquals("docs/a.svg", WorkspaceArtifactPaths.relativeLink(root,
            "file:///sdcard/agent/design/docs/a.svg"))
        assertEquals("readme.md", WorkspaceArtifactPaths.relativeLink(root,
            "sandbox:/storage/emulated/0/agent/design/readme.md"))
        assertEquals("docs/a+b #.svg", WorkspaceArtifactPaths.relativeLink(root,
            "file://localhost/sdcard/agent/design/docs/a+b%20%23.svg?mode=preview#image"))
        assertEquals("docs/report%.md", WorkspaceArtifactPaths.relativeLink(root, "./docs//./report%25.md"))
    }

    @Test
    fun acceptsVerifiedPrivateDataAliasesInBothDirections() {
        val canonical = File("/data/user/0/io.github.jackwener.dsh.linux/files/agent/design")
        val launcher = File("/data/data/io.github.jackwener.dsh.linux/files/agent/design")
        assertEquals("docs/a.svg", WorkspaceArtifactPaths.relativeLink(canonical,
            "file:///data/data/io.github.jackwener.dsh.linux/files/agent/design/docs/a.svg"))
        assertEquals("docs/a.svg", WorkspaceArtifactPaths.relativeLink(launcher,
            "sandbox:/data/user/0/io.github.jackwener.dsh.linux/files/agent/design/docs/a.svg"))
        assertNull(WorkspaceArtifactPaths.relativeLink(launcher, "/data/user/10/io.github.jackwener.dsh.linux/files/agent/design/docs/a.svg"))
        assertNull(WorkspaceArtifactPaths.relativeLink(launcher, "/data/data/another.app/files/agent/design/docs/a.svg"))
        assertNull(WorkspaceArtifactPaths.relativeLink(launcher, "sandbox:/workspace/design/docs/a.svg"))
    }

    @Test
    fun rejectsOutsideAndNonFileDestinations() {
        listOf("../private.txt", "%2e%2E/private.txt", "%2f%2fother-host/file", "file://server/data.txt",
            "http://example.org/out.txt", "content://authority/file.txt", "/storage/emulated/0/agent/design-b/secret.txt",
            "/data/data/app/key.txt", "/sdcard/agent/design", "%5c..%5csecret", "%00bad", "file:relative/a.svg",
            "file://localhost//remote/private.txt", "./%43%3a/absolute.txt", "sandbox:///sdcard/agent/design/a.svg").forEach { path ->
            assertNull(path, WorkspaceArtifactPaths.relativeLink(root, path))
        }
    }

    @Test
    fun givesPriorityToExactPathAndTheTurnsWorkingDirectory() {
        val workspace = temp.newFolder("project")
        workspace.resolve("a.svg").writeText("root")
        writeFile(workspace, "changes/a.svg")
        val changed = listOf("changes/a.svg")
        assertEquals("a.svg", WorkspaceArtifactPaths.resolveLink(workspace, "./a.svg", changed))
        val cwd = "/sdcard/agent/design/src"
        assertEquals(listOf("src/a.svg", "a.svg"), WorkspaceArtifactPaths.relativeCandidates(root, "./a.svg", cwd))
        assertEquals(listOf("a.svg"), WorkspaceArtifactPaths.relativeCandidates(root, "/sdcard/agent/design/a.svg", cwd))
        assertEquals(listOf("a.svg"), WorkspaceArtifactPaths.relativeCandidates(root, "./a.svg", "/sdcard/agent/other"))
    }

    @Test
    fun fallsBackOnlyToAUniqueExistingChangedFileFromThisTurn() {
        val workspace = temp.newFolder("project")
        writeFile(workspace, "a/report + 1.svg")
        writeFile(workspace, "old/report + 1.svg")
        workspace.resolve("directory/report + 1.svg").mkdirs()
        val link = "missing/report%20+%201.svg"
        val changed = listOf("a/report + 1.svg", "a/report + 1.svg", "absent/report + 1.svg", "directory/report + 1.svg")
        assertEquals("a/report + 1.svg", WorkspaceArtifactPaths.resolveLink(workspace, link, changed))
        assertNull(WorkspaceArtifactPaths.resolveLink(workspace, link, changed + "old/report + 1.svg"))
        assertNull(WorkspaceArtifactPaths.resolveLink(workspace, link, emptyList()))
        assertNull(WorkspaceArtifactPaths.resolveLink(workspace, "/unrelated/report%20+%201.svg", changed))
        assertNull(WorkspaceArtifactPaths.resolveLink(workspace, "../report%20+%201.svg", changed))
        assertNull(WorkspaceArtifactPaths.resolveLink(workspace, "directory/report%20+%201.svg", changed))
    }

    @Test
    fun escapingSymlinksCannotBeOpenedOrUsedToTriggerFallback() {
        val outside = temp.newFolder("outside").apply { resolve("a.svg").writeText("private") }
        val workspace = temp.newFolder("project")
        writeFile(workspace, "safe/a.svg")
        try {
            java.nio.file.Files.createSymbolicLink(workspace.resolve("escape").toPath(), outside.toPath())
        } catch (failure: java.io.IOException) {
            assumeNoException(failure)
        } catch (failure: UnsupportedOperationException) {
            assumeNoException(failure)
        }
        assertNull(WorkspaceArtifactPaths.resolveLink(workspace, "escape/a.svg", listOf("safe/a.svg")))
        assertNull(WorkspaceArtifactPaths.resolveLink(workspace, "missing/a.svg", listOf("escape/a.svg")))
        assertEquals("safe/a.svg", WorkspaceArtifactPaths.resolveLink(workspace, "missing/a.svg", listOf("escape/a.svg", "safe/a.svg")))
    }

    private fun writeFile(workspace: File, path: String) {
        workspace.resolve(path).apply {
            parentFile?.mkdirs()
            writeText("generated file")
        }
    }

    @Test
    fun findsLinkDestinationsWithoutTreatingCodeAsLinks() {
        val reply = """[结果](<output/流程图 v2.svg>)
            |`[代码例子](nothing.txt)`
            |```md
            |[样例](demo.txt)
            |```
            |[带括号](report(v2).txt)
            |""".trimMargin()
        val files = WorkspaceArtifactPaths.markdownDestinations(reply).mapNotNull {
            WorkspaceArtifactPaths.relativeLink(root, it)
        }
        assertEquals(listOf("output/流程图 v2.svg", "report(v2).txt"), files)
    }

    @Test
    fun resolvesGeneratedMarkdownImagesOnlyInsideTheReplyWorkspace() {
        val workspace = temp.newFolder("image-workspace")
        writeFile(workspace, "images/generated image.png")
        val reply = "![Generated](./images/generated%20image.png) ![Remote](https://example.org/pixel.png) ![Outside](../private.png)"
        val paths = WorkspaceArtifactPaths.markdownDestinations(reply).mapNotNull {
            WorkspaceArtifactPaths.resolveLink(workspace, it, emptyList())
        }
        assertEquals(listOf("images/generated image.png"), paths)
    }

    @Test
    fun listsOnlyReadableFilesExplicitlySharedInTheReply() {
        listOf("out/new file.txt", "existing.txt", "internal.tmp").forEach { writeFile(root, it) }
        val changes = listOf("out/new file.txt", "internal.tmp")
        val replies = listOf("[Report](out/new%20file.txt) · [Website](https://example.com)",
            "[Existing](existing.txt) · [Duplicate](out/new%20file.txt) · [Missing](gone.txt)")
        assertEquals(listOf("out/new file.txt", "existing.txt"), WorkspaceArtifactPaths.sharedFiles(root, replies, changes, null))
        assertEquals(emptyList<String>(), WorkspaceArtifactPaths.sharedFiles(root, listOf("Internal file: `internal.tmp`"), changes, null))
    }
}
