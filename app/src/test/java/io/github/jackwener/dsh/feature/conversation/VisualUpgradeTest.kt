package io.github.jackwener.dsh.feature.conversation

import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class VisualUpgradeTest {
    private val sample = File("../js/packages/prompts/reply-visual.js").readLines().single {
        it.startsWith("""{"type":"cards","layout":"grid"""")
    }
    private val metric = """{"variant":"metric","title":"A","value":1}"""
    private fun payload(items: String, preview: String = "") =
        """{"type":"cards","layout":"grid",$preview"cards":[$items],"fallback":"备用文字"}"""
    private fun fence(raw: String) = "```sugardot-visual\n$raw\n```"
    private fun flags(json: String) = (resolveVisual(json) as ReplyPart.Cards).cards.map { it.preview }

    @Test fun previewPositionsAcrossAllLayouts() {
        val outer = sample.replace(""","preview":true""", "").replace(""""cards":[""", """"preview":true,"cards":[""")
        assertNotEquals(sample, outer)
        for (layout in listOf("grid", "carousel", "compact", "stack")) for (source in listOf(sample, outer)) {
            val text = fence(source.replace("grid", layout))
            val cards = replyParts(text).single() as ReplyPart.Cards
            assertEquals(layout, cards.layout)
            assertEquals(listOf(true, true), cards.cards.map { it.preview })
            assertEquals(listOf("86%", "62%"), cards.cards.map { it.value })
            assertNull(visualFeedback(text))
            assertEquals(cards, replyParts(text, streaming = true).single())
        }
    }

    @Test fun booleanFlagsCannotEraseExamples() {
        val explicit = metric.dropLast(1) + ""","preview":false}"""
        assertEquals(listOf(true), flags(payload(explicit, """"preview":true,""")))
        assertEquals(listOf(false, true), flags(payload("$explicit," + explicit.replace("false", "true"))))
        assertEquals(listOf(true), flags("""{"type":"card","variant":"notice","title":"X","fallback":"X"}"""))
        for (bad in listOf("null", "1", "\"true\"", "{}")) {
            assertTrue(resolveVisual(payload(metric, """"preview":$bad,""")) is ReplyPart.Unrendered)
            assertTrue(resolveVisual(payload(explicit.replace("false", bad), """"preview":true,""")) is ReplyPart.Unrendered)
        }
    }

    @Test fun scopeAndNestedErrors() {
        for (n in listOf(0, 1, 2, 3, 4, 8, 9)) {
            val raw = payload(List(n) { metric }.joinToString())
            if (n in 1..8) assertEquals(n, flags(raw).size) else assertTrue(resolveVisual(raw) is ReplyPart.Unrendered)
        }
        val bad = payload("$metric," + """{"variant":"progress","title":"秘密","progress":100.001}""")
        val failure = resolveVisual(bad) as ReplyPart.Unrendered
        assertTrue(failure.error.startsWith("cards[1].progress"))
        assertTrue(failure.raw.isEmpty())
        assertFalse(visualFeedback(fence(bad))!!.contains("秘密"))
        val parts = replyParts("前文\n${fence(bad)}\n中间\n${fence(sample)}\n后文")
        assertEquals(5, parts.size)
        assertEquals("备用文字", parts[1].readableText().trim())
        assertTrue(parts[3] is ReplyPart.Cards)
        for (extra in listOf(""""source":"turn.usage",""", """"secret":"private",""")) {
            val rejected = resolveVisual(payload(metric, extra)) as ReplyPart.Unrendered
            assertFalse(rejected.error.contains("secret"))
        }
        assertTrue(resolveVisual(payload(metric).replace("备用文字", "")) is ReplyPart.Unrendered)
        assertTrue(resolveVisual(payload("""{"variant":"trend","title":"T","history":[0]}""")) is ReplyPart.Unrendered)
    }

    @Test fun completedBlocksStayStableWhileSurroundingTextChanges() {
        val cache = ClosedVisualCache()
        val text = fence(sample)
        assertEquals(ReplyPart.Loading, replyParts(text.dropLast(3), true, cache = cache).single())
        val first = replyParts(text, true, cache = cache).first()
        assertSame(first, replyParts("$text\n更多文字", cache = cache).first())
        assertNotSame(first, replyParts(text.replace("86%", "87%"), cache = cache).first())
    }

    @Test fun staticFragmentsAndResponsiveLimits() {
        assertEquals(1, cardGridColumns(290f, 1f))
        assertEquals(2, cardGridColumns(320f, 1f))
        assertEquals(1, cardGridColumns(360f, 1.3f))
        assertEquals(420.dp, fragmentHeight(420))
        assertNull(fragmentHeight(1025))
        for (raw in listOf("<div style='background:linear-gradient(red,blue)'>样例</div>",
            "<div style='display:grid;grid-template-columns:1fr 1fr'><b>A</b><b>B</b></div>",
            "<svg><circle cx='10' cy='10' r='8'/></svg>")) {
            assertTrue(replyParts("```sugardot-html\n$raw\n```").single() is ReplyPart.Html)
        }
        for (raw in listOf("<b>".repeat(201), "<p>" + "a".repeat(6000), "<a href='x'>link</a>", "<script>x</script>")) {
            val rejected = replyParts("```sugardot-html\n$raw\n```").single() as ReplyPart.Unrendered
            assertEquals("", rejected.raw)
            assertFalse(rejected.description.isNullOrBlank())
        }
    }
}
