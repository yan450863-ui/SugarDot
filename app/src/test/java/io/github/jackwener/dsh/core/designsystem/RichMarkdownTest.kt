package io.github.jackwener.dsh.core.designsystem

import dev.snipme.highlights.model.SyntaxLanguage
import org.junit.Assert.*
import org.junit.Test

class RichMarkdownTest {
    @Test fun inlineAndDisplayMathPreserveSourceOffsets() {
        val input = "速度 \\(v=x/t\\)，面积 \$x^2\$。\n\$\$\n\\frac{a}{b}\n\$\$\n\\[y=2\\]"
        val spans = formulaRanges(input)
        assertEquals(listOf("v=x/t", "x^2", "\\frac{a}{b}", "y=2"), spans.map { it.tex })
        assertEquals(listOf(false, false, true, true), spans.map { it.display })
        assertEquals("\$x^2\$", input.substring(spans[1].start, spans[1].end))
    }

    @Test fun priceCodeIncompleteAndLongExpressionsStayText() {
        for (sample in listOf("价格 \$5 和 \$10", "\$19.99, \$20", "`\$x\$`", "``\$\$x\$\$``", "\\\$x\\\$",
            "半条公式 \\(x", "\$\$尚未完成", "\$\$" + "x".repeat(2049) + "\$\$")) {
            assertTrue(sample.take(50), formulaRanges(sample).isEmpty())
        }
        assertEquals(listOf("a+b"), formulaRanges("`\$x\$` 和 \$a+b\$").map { it.tex })
    }

    @Test fun languageTagsAreStableAndStylingNeverMutatesCode() {
        assertEquals(SyntaxLanguage.KOTLIN, sourceLanguage("kt"))
        assertEquals(SyntaxLanguage.PYTHON, sourceLanguage("PY"))
        assertEquals(SyntaxLanguage.TYPESCRIPT, sourceLanguage("tsx extra"))
        val snippet = "fun hello() = println(\"糖点🤗\")\n"
        for (dark in listOf(true, false)) {
            val rich = highlightedCode(snippet, "kotlin", dark)
            assertEquals(snippet, rich.text)
            assertTrue(rich.spanStyles.any { snippet.substring(it.start, it.end) == "fun" })
        }
        val huge = snippet.repeat(2000)
        assertEquals(huge, highlightedCode(huge, "kt", false).text)
    }
}
