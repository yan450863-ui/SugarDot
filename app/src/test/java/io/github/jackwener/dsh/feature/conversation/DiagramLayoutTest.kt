package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.*
import org.junit.Test

class DiagramLayoutTest {
    private fun graph(type: String, labels: List<String>, edges: List<KnowledgeLink>) = KnowledgeGraph(type, "test",
        labels.mapIndexed { i, s -> KnowledgeNode("n$i", s, "", "") }, edges, "")

    private fun KnowledgeGraph.checked(width: Float): DiagramScene {
        val layout = layoutDiagram(width, nodes.associate { it.id to 16f + it.label.length * 14f }) { node, w ->
            maxOf(44f, 12f + 20f * kotlin.math.ceil(node.label.length * 14f / (w - 14f)))
        }
        assertEquals(nodes.map { it.id }.toSet(), layout.tiles.keys)
        assertEquals(edges, layout.routes.map { it.edge })
        val rects = layout.tiles.values.map { it.bounds }
        rects.forEachIndexed { i, r ->
            assertTrue(r.left >= -.01f && r.right <= layout.width + .01f && r.top >= 0f && r.bottom <= layout.height + .01f)
            assertTrue(rects.drop(i + 1).none { it.overlaps(r) })
        }
        for ((_, points) in layout.routes) for ((a, b) in points.zipWithNext()) {
            for (i in 1..19) {
                val p = a + (b - a) * (i / 20f)
                assertFalse(rects.any { it.contains(p) })
            }
        }
        return layout
    }

    @Test fun fivePairsStayTogetherOnPhoneEvenWhenNodesAreInRankOrder() {
        val labels = listOf("图片需求", "产品介绍", "旅游攻略", "百科知识", "设计制作", "网页资料整理",
            "品牌官网优先", "景区官网与实景照片", "百科与开放图库", "许可匹配的素材库", "原网页图片优先")
        val links = (1..5).flatMap { listOf(KnowledgeLink("n0", "n$it"), KnowledgeLink("n$it", "n${it+5}")) }
        for (type in listOf("mindmap", "flowchart")) for (width in listOf(256f, 288f, 320f, 380f, 640f)) {
            val scene = graph(type, labels, links).checked(width)
            assertTrue(scene.horizontal)
            assertEquals(width, scene.width, .01f)
            for (i in 1..5) {
                val a = scene.tiles.getValue("n$i")
                val b = scene.tiles.getValue("n${i+5}")
                assertEquals(a.branch, b.branch)
                assertEquals(a.bounds.center.y, b.bounds.center.y, .01f)
                assertTrue(a.bounds.right < b.bounds.left)
            }
        }
    }

    @Test fun preserveAllDescendantsWithUnequalHeightsAndExtremeDepth() {
        val labels = (0..15).map { if (it == 1) "多行标签".repeat(10) else "节点$it" }
        for (mode in 0..2) {
            val links = (1..15).map { KnowledgeLink("n${when(mode) { 0 -> 0; 1 -> it-1; else -> (it-1)/2 }}", "n$it") }
            graph("mindmap", labels, links).checked(260f)
        }
    }

    @Test fun branchConditionsMergeAndLoopRemainDirected() {
        val links = listOf(KnowledgeLink("n0","n1"), KnowledgeLink("n1","n2","是"), KnowledgeLink("n1","n3","否"),
            KnowledgeLink("n2","n4"), KnowledgeLink("n3","n4"), KnowledgeLink("n4","n1","重试"))
        val scene = graph("flowchart", listOf("开始", "通过？", "保存", "修正", "复核"), links).checked(280f)
        assertFalse(scene.horizontal)
        assertEquals(scene.tiles.getValue("n2").bounds.top, scene.tiles.getValue("n3").bounds.top, .01f)
        assertTrue(scene.routes.last().points.size > 2)
    }
    @Test fun retryDestinationPrecedesDecisionEvenWithShuffledNodes() {
        val retry = KnowledgeLink("n0", "n2", "Not allowed")
        val graph = graph("flowchart", listOf("Check rights", "Start", "Search", "Use"), listOf(
            KnowledgeLink("n1", "n2"), KnowledgeLink("n2", "n0"), retry, KnowledgeLink("n0", "n3", "Allowed")))
        val scene = graph.checked(288f)
        assertEquals(setOf(retry), graph.returnEdges())
        val path = scene.routes.single { it.edge == retry }.points
        assertTrue(path.size > 2 && path.last().y < path.first().y)
    }

    @Test fun sequentialFlowFoldsAtRowEndsWithoutReversingArrows() {
        val scene = graph("flowchart", List(8) { "检索步骤$it" },
            (0..6).map { KnowledgeLink("n$it", "n${it+1}") }).checked(290f)
        assertEquals(4, scene.tiles.values.map { it.bounds.top }.distinct().size)
        assertEquals(290f, scene.width, .01f)
        scene.routes.forEachIndexed { i, route ->
            val (a,b) = route.points
            if (i % 2 == 1) assertTrue(a.y < b.y && a.x == b.x)
            else assertTrue(a.y == b.y && (b.x > a.x) == (i % 4 == 0))
        }
    }

    @Test fun preserveEveryArrowOfFourRankImageArchitecture() {
        val links = (1..4).flatMap { listOf(KnowledgeLink("n0", "n$it"), KnowledgeLink("n$it", "n5")) } +
            (6..8).map { KnowledgeLink("n5", "n$it") }
        val scene = graph("architecture", List(9) { "网页图片" }, links).checked(320f)
        assertEquals(4, scene.tiles.values.map { it.bounds.top }.distinct().size)
        assertEquals(11, scene.routes.size)
    }
}
