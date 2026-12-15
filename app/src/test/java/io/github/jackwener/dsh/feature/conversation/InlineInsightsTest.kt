package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.*
import org.junit.Test

class InlineInsightsTest {
    private fun fenced(json: String) = "```sugardot-visual\n$json\n```"
    private fun parse(json: String) = replyParts(fenced(json)).single()
    @Test fun ambiguousMatrixFromModelKeepsTheOriginalBehindItsDescription() {
        val raw = """{"version":1,"type":"matrix","items":[{"label":"方案 A","values":[{"column":"方案 A","value":15},{"column":"方案 B","value":12}]},{"label":"方案 B","values":[{"column":"方案 A","value":15},{"column":"方案 B","value":12}]}],"columns":[{"label":"耗时(ms)"},{"label":"离线支持"}],"fallback":"方案 B 更省时且都支持离线。"}"""
        val part = parse(raw) as ReplyPart.Unrendered
        assertEquals(raw, part.raw)
        assertEquals("方案 B 更省时且都支持离线。", part.readableText().trim())
    }
    private val overview = """{"type":"metrics","items":[{"label":"延迟","value":12,"previous":15,"unit":"ms","better":"lower","history":[11,15,12],"status":"正常"}]}"""
    private val matrix = """{"type":"matrix","title":"芯片","columns":["甲","乙","丙"],"items":[{"label":"延迟 (ms)","values":[18,12,12],"better":"lower"},{"label":"格式","values":["A","A","A"]}],"fallback":"甲较慢"}"""
    @Test fun matrixHighlightsTiesAndPreservesPlainText() {
        val m = parse(matrix) as ReplyPart.Matrix
        assertEquals(setOf(1,2), m.rows.first().best)
        assertTrue(m.rows.first().different)
        assertFalse(m.rows.last().different)
        assertFalse(ComparisonRow("消耗", listOf("2", "2.0"), "lower").different)
        assertTrue(replyTextForCopy(fenced(matrix)).contains("延迟 (ms)\t18\t12\t12"))
        assertTrue((parse(matrix.replace("18,12,12", "18,12,\"未知\"")) as ReplyPart.Matrix).rows.first().best.isEmpty())
        val bad = matrix.replace("18,12,12", "18,12")
        val failure = parse(bad) as ReplyPart.Unrendered
        assertEquals(bad, failure.raw)
        assertEquals("甲较慢", failure.description)
        assertTrue(failure.error.contains("values"))
    }
    @Test fun compareZeroAndPercentAndLowerIsBetter() {
        assertEquals(Change("+4 次", null, null), change("0", "4", "次", null))
        assertEquals(Change("-3 ms", "-20%", true), change("15", "12", "ms", "lower"))
        assertEquals(Change("+2 个百分点", null, true), change("96", "98", "%", "higher"))
        assertEquals(Change("不变", null, null), change("2", "2.0", "元", "higher"))
        assertEquals(Change("+1.1", null, null), change("-1", "0.1", "", null))
    }
    @Test fun differenceFilterPreservesIdentifiersAndComparesActualNumbersByValue() {
        val text = parse(matrix.replace("18,12,12", "\"001\",\"01\",\"1\"")) as ReplyPart.Matrix
        assertTrue(text.rows.first().different)
        assertTrue(text.rows.first().best.isEmpty())
        val numeric = parse(matrix.replace("18,12,12", "1,1.00,1.0").replace(",\"better\":\"lower\"", "")) as ReplyPart.Matrix
        assertFalse(numeric.rows.first().different)
    }
    @Test fun metricTrendAndInvalidBounds() {
        val metric = (parse(overview) as ReplyPart.Data).rows.first()
        assertEquals(listOf(11.0, 15.0, 12.0), metric.history)
        assertTrue(replyTextForCopy(fenced(overview)).contains("15ms → 12ms · 正常"))
        assertTrue(parse(overview.replace("11,15,12", "11,15,9")) is ReplyPart.Unrendered)
        assertTrue(parse(overview.replace("\"value\":12", "\"value\":1e-9999999")) is ReplyPart.Unrendered)
        val changes = """{"type":"changes","items":[{"label":"延迟","before":18,"after":-1}]}"""
        assertEquals("18", (parse(changes) as ReplyPart.Data).rows.single().previous)
        assertTrue(parse(changes.replace("before", "missing")) is ReplyPart.Unrendered)
    }
}
