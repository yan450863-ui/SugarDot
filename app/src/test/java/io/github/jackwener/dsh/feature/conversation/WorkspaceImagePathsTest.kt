package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceImagePathsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun generatedFileDoesNotDependOnAssistantEcho() {
        val root = temp.newFolder()
        val name = "image-8fc96665-aae1-411b-9a2c-2d5f71c8702a.png"
        root.resolve(name).writeText("test")
        assertEquals(listOf(name), workspaceInlineImagePaths(root, listOf("已完成。"),
            listOf("已生成图片：[$name](./$name)"), emptyList(), null))
    }

    @Test fun previewsLinkedRasterAndSvgWithoutDuplicatingExplicitEmbed() {
        val root = temp.newFolder()
        for (name in listOf("chart.svg", "render.png", "raw.html")) root.resolve(name).writeText("test")
        assertEquals(listOf("chart.svg"), workspaceInlineImagePaths(root,
            listOf("[图表](./chart.svg) [预览](./render.png)\n\n![图](./render.png)\n\n[HTML](./raw.html)"),
            emptyList(), emptyList(), null))
    }

    @Test fun rejectsRemoteUnavailableAndOutsideWorkspace() {
        val root = temp.newFolder()
        assertTrue(workspaceInlineImagePaths(root,
            listOf("[remote](https://example.org/a.png) [wrong](../photo.png) [missing](./photo.webp)"),
            listOf("[unrelated](./a.png)"), emptyList(), null).isEmpty())
    }

    @Test fun usesTurnChangeListAndKeepsEachImageOnce() {
        val root = temp.newFolder()
        val actual = root.resolve("out").apply { mkdir() }.resolve("图 表.webp")
        actual.writeText("test")
        assertEquals(listOf("out/图 表.webp"), workspaceInlineImagePaths(root,
            listOf("[图](./图%20表.webp) [图](./out/图%20表.webp)"), emptyList(),
            listOf("out/图 表.webp"), null))
    }
}
