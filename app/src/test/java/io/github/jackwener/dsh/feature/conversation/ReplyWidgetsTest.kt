package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.*
import org.junit.Test

class ReplyWidgetsTest {
    private val fields = """[{"type":"slider","id":"n","label":"人数","min":1,"max":8,"value":3},{"id":"price","type":"number","label":"单价","value":2.55}]"""
    private fun calc(formula: String, input: String = fields) = resolveVisual(
        """{"type":"calculator","title":"预算","fields":$input,"formula":"$formula","unit":"元","fallback":"预算仅供参考"}""",
    )
    private fun form(part: ReplyPart) = (part as ReplyPart.Widget).widget as ReplyWidget.Form
    private fun card(type: String, contents: String) = resolveVisual("""{"type":"$type","title":"示例",$contents}""")

    @Test fun decimalMathRecomputesAndRejectsInvalidValues() {
        val budget = form(calc("(n * price - 0.5) / 2"))
        assertEquals("3.58元", budget.compute(budget.initial))
        assertEquals("2.75元", budget.compute(listOf("2", "3")))
        for (n in listOf("0", "9", "2.5", "", "1e99")) assertNull(budget.compute(listOf(n, "3")))
        assertNull(budget.compute(listOf("3", "1.1234567")))
        assertNull(form(calc("n / price")).compute(listOf("3", "0")))
        assertTrue(budget.plainText().contains("预算仅供参考"))
    }

    @Test fun onlyAllowsBoundedExpressions() {
        for (bad in listOf("eval(n)", "n * missing", "n()", "n+", "-".repeat(30)+"1", "1e99", "", "n = 1")) {
            assertTrue(bad, calc(bad) is ReplyPart.Unrendered)
        }
        assertTrue(calc("n", fields.replace("price", "n")) is ReplyPart.Unrendered)
        assertTrue(calc("n", fields.replace("\"max\":8", "\"max\":1900000")) is ReplyPart.Unrendered)
    }

    @Test fun exactFractionalStepsWithNegativeMinimum() {
        val slider = form(calc("n", """[{"id":"n","type":"slider","label":"档位","min":-1,"max":1,"step":0.25,"value":0.5}]""")).fields.single()
        assertEquals(6, slider.index("0.50"))
        assertEquals("-0.75", slider.at(1))
        assertFalse(slider.valid("-0.85"))
    }

    @Test fun validatesEachPageBeforeDraft() {
        val questionnaire = form(card("form", """"steps":[{"title":"开始","fields":[{"label":"日期","type":"date"},{"label":"开场","type":"time"}]},{"title":"偏好","fields":[{"label":"场地","type":"single","options":["室内","户外"]},{"label":"用品","type":"multi","options":["伞","水"],"required":false}]}]"""))
        val (date, time, one, many) = questionnaire.fields
        assertTrue(date.valid("2028-02-29") && !date.valid("2026-02-29"))
        assertTrue(time.valid("09:15") && !time.valid("24:00"))
        assertTrue(one.valid("室内") && !one.valid("室内\n户外") && !one.valid(""))
        assertTrue(many.valid("") && many.valid("伞\n水") && !many.valid("火"))
        assertTrue(questionnaire.summary(listOf("2028-02-29", "09:15", "室内", "伞\n水")).contains("伞、水"))
    }

    @Test fun acceptsOnlyExplicitSafeReferencesAndCoordinates() {
        fun link(url: String) = card("sources", """"items":[{"title":"来源","url":"$url"}]""")
        assertTrue(link("https://example.org/path") is ReplyPart.Widget)
        for (url in listOf("file:///abc", "https://a@example.org", "javascript:void(0)", "http://example.org")) {
            assertTrue(link(url) is ReplyPart.Unrendered)
        }
        val points = """"items":[{"label":"甲","lat":33,"lon":122},{"label":"乙"}]"""
        assertTrue(card("route", points) is ReplyPart.Widget)
        assertTrue(card("map", points.replace("33", "93")) is ReplyPart.Unrendered)
        assertTrue(card("route", points.replace(",\"lon\":122", "")) is ReplyPart.Unrendered)
    }

    @Test fun noNetworkAudioOrSideEffectsAndDeferredCardsRemainReadable() {
        for (bad in listOf("\"path\":\"../outside.mp3\"", "\"url\":\"https://example.org\"", "\"tool\":\"test\"", "\"path\":\"/private\"")) {
            assertTrue(card("audio", bad) is ReplyPart.Unrendered)
        }
        val reply = (1..4).joinToString("\n") { "```sugardot-visual\n{\"type\":\"audio\",\"title\":\"录音$it\",\"path\":\"a$it.mp3\"}\n```" }
        assertTrue(replyParts(reply).last() is ReplyPart.Deferred)
        assertTrue(replyTextForCopy(reply).contains("a4.mp3"))
    }

    @Test fun resamplingPreservesConstantSignalAndDuration() {
        for (rate in listOf(8000, 16000, 44100, 48000)) {
            val stream = Mono16k(rate)
            var count = 0
            repeat(rate) { stream.push(-3456) { sample -> count++; assertEquals(-3456, sample.toInt()) } }
            assertEquals(16000, count)
        }
    }
}
