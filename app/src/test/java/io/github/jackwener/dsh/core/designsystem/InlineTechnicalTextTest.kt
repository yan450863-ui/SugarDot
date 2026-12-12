package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import org.junit.Assert.assertEquals
import org.junit.Test

class InlineTechnicalTextTest {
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

    @Test fun codeIsOneRegion() {
        assertEquals(listOf("custom --out file.txt"), marked(buildAnnotatedString {
            append("custom --out file.txt")
            addStyle(SpanStyle(fontFamily = FontFamily.Monospace), 0, length)
        }))
    }
}
