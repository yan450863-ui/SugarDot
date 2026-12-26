package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import org.junit.Assert.assertEquals
import org.junit.Test

class InlineTechnicalTextTest {
    @Test fun changesFoldWithoutHidingOrdinaryExamples() {
        assertEquals(true, isChangeBlock("doc.txt | 1 +\n 2 files changed, 2 insertions(+), 1 deletion(-)", "text"))
        assertEquals(true, isChangeBlock("+added", "diff"))
        assertEquals(true, isChangeBlock("--- a/file\n+++ b/file", null))
        assertEquals(false, isChangeBlock("val x = a\n    + b\n    - c", "kt"))
        assertEquals(false, isChangeBlock("git diff --stat", "sh"))
    }

    @Test fun onlySourceLabelsUsePills() {
        assertEquals(true, isSourceLink("[cpolar](https://www.cpolar.com/help)"))
        assertEquals(true, isSourceLink("[2](https://example.org/article)"))
        assertEquals(false, isSourceLink("[查看原文](https://example.org)"))
        assertEquals(false, isSourceLink("[example.org](https://example.org.other.com)"))
        assertEquals(false, isSourceLink("[1](file:///tmp/test)"))
        assertEquals(false, isSourceLink("[1](https://example.org"))
    }

    private fun marked(source: AnnotatedString): List<String> {
        val result = technicalText(source)
        assertEquals(source.text, result.text)
        assertEquals(source.getLinkAnnotations(0, source.length), result.getLinkAnnotations(0, result.length))
        return result.getStringAnnotations("dsh.technical", 0, result.length).map { result.text.substring(it.start, it.end) }
    }

    @Test fun commandsAndNames() {
        assertEquals(listOf("git status", "design-system-light.css", "app-3.1.12.apk", "说明.md"),
            marked(AnnotatedString("运行git status，检查design-system-light.css和 app-3.1.12.apk、说明.md。")))
    }

    @Test fun paths() {
        assertEquals(listOf("C:\\项目\\main.kt", "~/src/test", "src/Main.kt", "/agent/默认对话", "./gradlew assembleRelease"),
            marked(AnnotatedString("路径 C:\\项目\\main.kt、~/src/test、src/Main.kt和/agent/默认对话。执行 ./gradlew assembleRelease")))
    }

    @Test fun linksAndProse() {
        assertEquals(emptyList<String>(), marked(buildAnnotatedString {
            append("readme.md 和 https://example.com/index.html，版本 3.1.12，12/24。")
            addLink(LinkAnnotation.Url("https://example.com"), 0, 9)
        }))
    }

    @Test fun wrappedCodeExcludesPaddingAndFollowingProse() {
        val text = "写 color 和 text ，被拒绝"
        fun box(i: Int): Rect {
            val x = if (i < 2) 300f + i * 10f else (i - 2) * 10f
            val y = if (i < 2) 0f else 20f
            return Rect(x, y, x + 10f, y + 20f)
        }
        assertEquals(null, technicalBounds(text, 1, 2, ::box))
        assertEquals(Rect(0f, 20f, 50f, 40f), technicalBounds(text, 2, 8, ::box))
        assertEquals(Rect(80f, 20f, 120f, 40f), technicalBounds(text, 9, 15, ::box))
    }

    @Test fun codeIsOneRegion() {
        assertEquals(listOf("custom --out file.txt"), marked(buildAnnotatedString {
            append("custom --out file.txt")
            addStyle(SpanStyle(fontFamily = FontFamily.Monospace), 0, length)
        }))
    }
}
