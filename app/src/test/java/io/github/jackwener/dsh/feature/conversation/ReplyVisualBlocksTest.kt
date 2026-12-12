package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyVisualBlocksTest {
    private val payload = """{"type":"steps","items":[{"title":"选文件","text":"在对话里打开。"},{"title":"导出","text":"保存副本到手机。"}]}"""
    private val visual = "```sugardot-visual\n$payload\n```"

    @Test fun completedTemplateKeepsItsPlaceInTheReplyAndCopiesAsText() {
        val reply = "文件先留在对话里。\n\n$visual\n\n原件保留。"
        val parts = replyParts(reply, streaming = true)
        assertEquals(ReplyPart.Markdown("文件先留在对话里。\n\n"), parts.first())
        assertEquals(VisualKind.Steps, (parts[1] as ReplyPart.Visual).kind)
        assertEquals(ReplyPart.Markdown("\n原件保留。"), parts.last())
        val copied = replyTextForCopy(reply)
        assertTrue(copied.contains("2. 导出：保存副本到手机。"))
        assertFalse(copied.contains("sugardot-visual"))
    }

    @Test fun partialTemplateKeepsTheConclusionVisibleAndShowsSafeState() {
        val partial = "先选文件。\n\n```sugardot-visual\n{"
        val conclusion = ReplyPart.Markdown("先选文件。\n\n")
        assertEquals(listOf(conclusion, ReplyPart.Loading), replyParts(partial, streaming = true))
        assertEquals(listOf(conclusion, ReplyPart.Unrendered("{", null)), replyParts(partial))
    }

    @Test fun nestedCodeStaysMarkdown() {
        val text = "````markdown\n$visual\n````"
        assertEquals(listOf(ReplyPart.Markdown(text)), replyParts(text))
    }

    @Test fun invalidBlockNeverLeaksMarkupOrHidesFollowingText() {
        val text = "```sugardot-visual\n{invalid}\n```\n后一句。"
        assertEquals(listOf(ReplyPart.Unrendered("{invalid}", null), ReplyPart.Markdown("后一句。")), replyParts(text))
        val future = "```sugardot-visual\n{\"version\":2,\"type\":\"svg\",\"fallback\":\"走直连。\"}\n```"
        assertEquals("走直连。", (replyParts(future).single() as ReplyPart.Unrendered).description)
    }

    @Test fun drawingCopiesItsFallbackAndBlocksAreBounded() {
        val svg = "<svg><circle r='4'/></svg>"
        val drawing = "```sugardot-visual\n{\"version\":1,\"type\":\"svg\",\"svg\":\"$svg\",\"fallback\":\"一个圆。\"}\n```"
        assertEquals(listOf(ReplyPart.Drawing(svg, "一个圆。")), replyParts(drawing))
        assertEquals("一个圆。", (replyParts(drawing.substringBeforeLast("\n```")).single() as ReplyPart.Unrendered).description)
        assertEquals("一个圆。", replyTextForCopy(drawing).trim())
        val many = List(7) { drawing }.joinToString("\n")
        assertEquals(3, replyParts(many).filterIsInstance<ReplyPart.Drawing>().size)
        val last = replyParts(many).last() as ReplyPart.Deferred
        assertEquals(7, last.number)
        assertEquals(ReplyPart.Drawing(svg, "一个圆。"), resolveVisual(last.payload))
        assertEquals(7, Regex("一个圆").findAll(replyTextForCopy(many)).count())
    }

    @Test fun oversizedAndBrokenFencesNeverEraseTheSourceOrFollowingProse() {
        val raw = "中文😀".repeat(3000)
        val reply = "```sugardot-visual\n$raw\n```\n最后一段。"
        assertEquals(ReplyPart.Unrendered(raw, null), replyParts(reply).first())
        assertTrue(replyTextForCopy(reply).contains(raw))
        assertTrue(replyTextForCopy(reply).endsWith("最后一段。"))
        assertTrue(replyTextForCopy("```sugardot-visual\n未完").contains("未完"))
    }

    @Test fun alignedSeriesKeepTheirValuesAndRejectMissingOrRepeatedGroups() {
        val payload = """{"type":"trends","labels":["周一","周二"],"series":[{"label":"甲","values":[1,3]},{"label":"乙","values":[-1,2.0]}],"fallback":"两组上升"}"""
        val chart = resolveVisual(payload) as ReplyPart.Trends
        assertTrue(chart.readableText().contains("周二\t3\t2.0"))
        for (bad in listOf(payload.replace("-1,", ""), payload.replace("乙", "甲"), payload.replace("-1", "null"))) {
            assertEquals(ReplyPart.Unrendered(bad, "两组上升"), resolveVisual(bad))
        }
    }

    @Test fun relationshipKeepsDirectionAndCopiesOptionalEdgeLabels() {
        val payload = """{"version":1,"type":"relationship","root":"糖点","items":[{"title":"简应用","text":"下载"},{"title":"简浏览器"}],"fallback":"糖点连接两个配套应用。"}"""
        val reply = "```sugardot-visual\n$payload\n```"
        val graph = ReplyPart.Relationship("糖点", listOf(VisualItem("简应用", "下载"), VisualItem("简浏览器", "")))
        assertEquals(listOf(graph), replyParts(reply))
        assertEquals("糖点 → 简应用（下载）\n糖点 → 简浏览器", replyTextForCopy(reply).trim())
        assertEquals("糖点连接两个配套应用。", (replyParts(reply.replace("\"root\"", "\"unknown\"")).single() as ReplyPart.Unrendered).description)
    }

    @Test fun supportsSixStepsWithoutRequiringBoilerplateDescriptions() {
        val rows = (1..6).joinToString(",") { """{"title":"步骤 $it"}""" }
        val reply = "```sugardot-visual\n{\"version\":1,\"type\":\"steps\",\"items\":[$rows]}\n```"
        assertEquals(6, (replyParts(reply).single() as ReplyPart.Visual).items.size)
        assertTrue(replyTextForCopy(reply).trim().endsWith("6. 步骤 6"))
    }

    @Test fun canvasReferenceKeepsItsLocationAndCopiesTheTextEquivalent() {
        val fence = "```sugardot-visual\n{\"version\":1,\"type\":\"canvas\",\"region\":\"board_a\",\"fallback\":\"两条路径。\"}\n```"
        val reply = "先看路径。\n\n$fence\n\n选择直连。"
        assertEquals(ReplyPart.Canvas("board_a", "两条路径。"), replyParts(reply)[1])
        assertTrue(replyTextForCopy(reply).contains("两条路径。"))
        assertFalse(replyTextForCopy(reply).contains("board_a"))
    }
}
