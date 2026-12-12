package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class InlineFiguresTest {
    private fun block(type: String, value: String) = "```sugardot-visual\n" +
        """{"type":"$type","title":"总量","items":[{"label":"A","value":$value}],"fallback":"不可用"}""" + "\n```"

    @Test fun adjacentHeadingOnlyHidesMatchingTitle() {
        val chart = ReplyPart.Data("bars", "仓库体积排名", "MB", emptyList())
        assertEquals("", chart.afterHeading(ReplyPart.Markdown("## 仓库体积排名（MB）\n")).title)
        val trend = chart.copy(kind = "trend", title = "每日下载量", unit = "次")
        assertEquals("", trend.afterHeading(ReplyPart.Markdown("**每日下载量趋势**")).title)
        assertEquals(chart, chart.afterHeading(ReplyPart.Markdown("仓库体积排名（GB）")))
        assertEquals(trend, trend.afterHeading(ReplyPart.Markdown("每日下载量趋势\n另一个指标")))
    }
    @Test fun ticksRespectRangeAndConstantValues() {
        fun ticks(vararg values: Double) = trendTicks(values.map { Datum("", it, "") })
        assertEquals(listOf("24", "19", "14", "9"), ticks(12.0,18.0,9.0,24.0,16.0))
        assertEquals(listOf("-5"), ticks(-5.0,-5.0))
        assertEquals(listOf("0.3", "0.05", "-0.2"), ticks(-0.2,0.3))
    }
    @Test fun numbersAreBoundedAndCopied() {
        for (type in listOf("metrics","donut","bars","progress","estimate")) {
            val text = block(type,"12.5")
            assertTrue(replyParts(text).single() is ReplyPart.Data)
            assertTrue(replyTextForCopy(text).contains("12.5"))
            assertEquals(ReplyPart.Loading,replyParts(text.dropLast(3),true).single())
        }
        for ((type, n) in listOf("progress" to "101", "bars" to "-1", "donut" to "0", "metrics" to "1e999", "estimate" to "\"12\"")) {
            assertEquals("不可用", (replyParts(block(type,n)).single() as ReplyPart.Unrendered).description)
        }
    }
    @Test fun proseKeepsStructuredMarkdownTogether() {
        val prefix = "第一段\n\n第二段\n\n"
        for (suffix in listOf("```kt\nval x", "```kt\nval x=1\n\n```", "|列|\n|---|\n|值|", "- one\n\n  two")) {
            assertEquals(listOf("第一段", "第二段", suffix), proseBlocks(prefix + suffix))
        }
        assertEquals(1, proseBlocks("[来源][a]\n\n[a]: https://example.org").size)
        assertEquals(listOf("段落","## 标题"),proseBlocks("段落\n\n## 标题"))
        assertEquals(1,proseBlocks("```kt\n\nval a=1\n```").size)
        assertEquals(1,proseBlocks("- one\n\n  two").size)
    }
    @Test fun editsIncludeOriginCoordinatesAndRespectRevision() {
        val box = CanvasElement("box","shape",width=30f,height=30f)
        val region = CanvasRegion(2,"图",listOf(box,box.copy(id="old")),0)
        val patch = Json.parseToJsonElement(boardPatch("a",region,listOf(box.copy(text="新")))).jsonObject
        assertEquals(2,patch["revision"]!!.jsonPrimitive.int)
        assertEquals("old",patch["remove"]!!.jsonArray.single().jsonPrimitive.content)
        val changed = patch["elements"]!!.jsonArray.single().jsonObject
        assertTrue(changed.keys.containsAll(listOf("shape","x","y","text")))
    }
    @Test fun rankingAndTrendKeepOriginalValues() {
        val ranking = listOf(415.3, 247.4, 132.4, 113.7, 70.4, 41.9).map { Datum("项目", it, it.toString()) }
        val widths = seriesScale(ranking, "bars")
        assertEquals(1f, widths.first())
        assertEquals(.10089f, widths.last(), .001f)
        assertEquals(0f, seriesScale(listOf(Datum("空", 0.0, "0")), "bars").single())
        val trend = block("trend", "-2").replace("]", ",{\"label\":\"B\",\"value\":3}]")
        val parsed = replyParts(trend).single() as ReplyPart.Data
        assertEquals(listOf(0f, 1f), seriesScale(parsed.rows, parsed.kind))
        assertEquals(listOf(.5f, .5f), seriesScale(List(2) { parsed.rows.first() }, parsed.kind))
        assertTrue(replyTextForCopy(trend).contains("-2"))
        assertTrue(replyParts(block("trend", "1")).single() is ReplyPart.Unrendered)
    }
    @Test fun styleEditsSurviveBoardPatch() {
        val shape = CanvasElement("box", "shape", width=40f, height=40f, stroke=3, fill="none", opacity=60, layer=2, dashed=true)
        val change = Json.parseToJsonElement(boardPatch("a", null, listOf(shape))).jsonObject["elements"]!!.jsonArray.single()
        assertEquals(shape, Json.decodeFromJsonElement(CanvasElement.serializer(), change))
        assertFalse(shape.copy(opacity=0).valid())
        assertFalse(shape.copy(stroke=4).valid())
    }
}
