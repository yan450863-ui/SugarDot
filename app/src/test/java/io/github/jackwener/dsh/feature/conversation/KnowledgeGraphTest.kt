package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.CanvasElement
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class KnowledgeGraphTest {
    private fun parse(type: String, nodes: String, extra: String = "") =
        resolveVisual("""{"type":"$type","title":"计划","nodes":[$nodes],"fallback":"原文"$extra}""")

    @Test fun sixKindsRetainIdsAndTextAcrossBoardExport() {
        for (type in knowledgeKinds.keys) {
            val nodes = """{"id":"a","label":"起点","date":"上周","start":"2026-05-10","end":"2026-05-11"},{"id":"b","label":"入库","parent":"a","detail":"填写数量","date":"本周","start":"2026-05-11","end":"2026-05-14"}"""
            val part = parse(type, nodes) as ReplyPart.Graph
            assertTrue(part.readableText().contains("填写数量"))
            val board = part.graph.toBoard()
            assertTrue(board.boardValid())
            assertTrue(board.any { it.from == "a" && it.to == "b" })
            assertTrue(board.any { it.text == "入库" })
            val json = Json.encodeToString(BoardFile(elements = board))
            assertEquals(board, parseBoardFile(json).elements)
            if (type == "gantt") assertEquals(2f * board.first { it.id == "a" }.width, board.first { it.id == "b" }.width, .001f)
        }
    }

    @Test fun treeRequiresUniqueConnectedNodesAndValidReferences() {
        val a = """{"id":"a","label":"根"}"""
        val b = """{"id":"b","label":"子"}"""
        val loop = ""","edges":[{"from":"a","to":"b"},{"from":"b","to":"a"}]"""
        assertTrue(parse("flowchart", "$a,$b", loop) is ReplyPart.Graph)
        assertTrue(parse("tree", "$a,$b", loop) is ReplyPart.Unrendered)
        assertTrue(parse("tree", "$a,$b") is ReplyPart.Unrendered)
        assertTrue(parse("mindmap", "$a,$a") is ReplyPart.Unrendered)
        assertTrue(parse("architecture", "$a,$b", ""","edges":[{"from":"a","to":"c"}]""") is ReplyPart.Unrendered)
        assertTrue(parse("timeline", a) is ReplyPart.Unrendered)
        assertTrue(parse("gantt", """{"label":"测试","start":"2026-04-31","end":"2026-04-01"}""") is ReplyPart.Unrendered)
    }

    @Test fun wideAndDeepTreesRemainEditable() {
        for (deep in listOf(false, true)) {
            val nodes = (0..15).joinToString(",") { i ->
                val parent = if (i == 0) "" else ""","parent":"n${if (deep) i - 1 else 0}""""
                """{"id":"n$i","label":"节点$i"$parent}"""
            }
            for (type in listOf("tree", "mindmap")) {
                val result = (parse(type,nodes) as ReplyPart.Graph).graph
                assertTrue(result.toBoard().boardValid())
                assertEquals(31, result.toBoard().size)
            }
        }
    }

    @Test fun invalidImportsDoNotReplaceDraft() {
        val dangling = CanvasElement("edge", "line", from = "missing", to = "unknown")
        assertThrows(IllegalArgumentException::class.java) { parseBoardFile(Json.encodeToString(BoardFile(elements = listOf(dangling)))) }
        assertThrows(IllegalArgumentException::class.java) { parseBoardFile("""{"version":2,"elements":[]}""") }
    }

    @Test fun narrowScreenFitsThreeColumnsAndLastDay() {
        val tree = """{"id":"a","label":"水果店"},{"id":"b","parent":"a","label":"销售"},{"id":"c","parent":"b","label":"网店"}"""
        val gantt = """{"id":"a","label":"装修","start":"2026-12-01","end":"2026-12-08"},{"id":"b","label":"开业","start":"2026-12-09","end":"2026-12-09"}"""
        for (part in listOf(parse("mindmap", tree),parse("gantt", gantt))) {
            val items = (part as ReplyPart.Graph).graph.toBoard()
            val bounds = CanvasDrawing(items).bounds
            for (width in listOf(246f, 290f, 330f)) {
                assertTrue(bounds.width * knowledgeScale(bounds.width, width, false) <= width + .01f)
            }
            if (part.graph.type == "gantt") {
                assertEquals(setOf("b", items.first { it.text == "开业" }.id), items.withGroups(setOf("b")))
            }
        }
    }

    @Test fun ganttRejectsAnUneditableSixtyFifthObject() {
        val nodes = (0..15).joinToString(",") { """{"id":"n$it","label":"阶段$it","start":"2026-12-01","end":"2026-12-02"}""" }
        fun links(n: Int) = (0 until n).joinToString(",", ""","edges":[""", "]") {
            """{"from":"n${it%16}","to":"n${(it%16 + it/16 + 1)%16}"}"""
        }
        assertEquals(64, (parse("gantt",nodes,links(31)) as ReplyPart.Graph).graph.toBoard().size)
        assertTrue(parse("gantt",nodes,links(32)) is ReplyPart.Unrendered)
    }
}
