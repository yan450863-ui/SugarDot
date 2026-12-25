package io.github.jackwener.dsh.feature.conversation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect

// Traverse from entry nodes before disconnected components. A return edge must not
// force its destination below the decision, even if nodes arrive in a different order.
internal fun KnowledgeGraph.returnEdges(): Set<KnowledgeLink> {
    val seen = mutableSetOf<String>()
    val path = mutableSetOf<String>()
    val outgoing = edges.groupBy { it.from }
    val returns = mutableSetOf<KnowledgeLink>()
    fun visit(id: String) {
        if (!seen.add(id)) return
        path.add(id)
        for (edge in outgoing[id].orEmpty()) {
            if (edge.to in path) returns.add(edge) else visit(edge.to)
        }
        path.remove(id)
    }
    val incoming = edges.mapTo(mutableSetOf()) { it.to }
    nodes.filter { it.id !in incoming }.forEach { visit(it.id) }
    nodes.forEach { visit(it.id) }
    return returns
}

internal fun KnowledgeGraph.layers(): List<List<KnowledgeNode>> {
    val forward = edges - returnEdges()
    val pending = nodes.associateBy { it.id }.toMutableMap()
    return buildList {
        while (pending.isNotEmpty()) {
            val blocked = forward.filter { it.from in pending }.map { it.to }.toSet()
            val layer = pending.values.filter { it.id !in blocked }.ifEmpty { listOf(pending.values.first()) }
            // Order siblings by their parents’ positions to reduce crossed edges.
            val positions = flatMap { group: List<KnowledgeNode> -> group }.mapIndexed { i, n -> n.id to i }.toMap()
            add(layer.sortedBy { n ->
                forward.filter { it.to == n.id }.mapNotNull { positions[it.from] }.average().takeIf { it.isFinite() } ?: Double.MAX_VALUE
            })
            layer.forEach { pending.remove(it.id) }
        }
    }
}

internal data class DiagramTile(val bounds: Rect, val branch: Int, val root: Boolean, val end: Boolean)
internal data class DiagramRoute(val edge: KnowledgeLink, val points: List<Offset>, val branch: Int)
internal data class DiagramScene(val tiles: Map<String, DiagramTile>, val routes: List<DiagramRoute>,
    val width: Float, val height: Float, val horizontal: Boolean)

// Work in dp. The caller measures real, wrapping text, with conditions shown separately.
internal fun KnowledgeGraph.layoutDiagram(available: Float, preferred: Map<String, Float>,
    height: (KnowledgeNode, Float) -> Float): DiagramScene {
    val ranks = layers()
    val incoming = edges.groupBy { it.to }
    val outgoing = edges.groupBy { it.from }
    val rank = ranks.flatMapIndexed { i, row -> row.map { it.id to i } }.toMap()
    val tiles = linkedMapOf<String, DiagramTile>()
    val root = ranks.first().singleOrNull()
    val tree = root != null && root.id !in incoming && incoming.size == nodes.size - 1 &&
        edges.size == incoming.size && edges.all { rank.getValue(it.from) < rank.getValue(it.to) }
    // Fan out true subtrees only. Merges and cycles need explicit directed ranks.
    val horizontal = tree && ranks.size in 2..6 && (type == "mindmap" || ranks.any { it.size >= 3 })
    val width: Float
    val total: Float
    val routes: List<DiagramRoute>
    val sequence = tree && type == "flowchart" && ranks.size >= 4 && ranks.all { it.size == 1 } && available >= 224f
    if (sequence) {
        val gap = 24f
        width = available
        val w = minOf(190f, (width - gap) / 2f)
        val margin = (width - 2f * w - gap) / 2f
        var top = 0f
        ranks.flatten().chunked(2).forEachIndexed { row, pair ->
            val h = pair.maxOf { height(it, w) }
            pair.forEachIndexed { i, node ->
                val x = margin + (if (row % 2 == 0) i else 1 - i) * (w + gap)
                tiles[node.id] = DiagramTile(Rect(x, top, x + w, top + h), 0, node.id !in incoming, node.id !in outgoing)
            }
            top += h + gap
        }
        total = top - gap
        routes = edges.map { link ->
            val a = tiles.getValue(link.from).bounds
            val b = tiles.getValue(link.to).bounds
            val path = when {
                a.top < b.top -> listOf(a.bottomCenter, b.topCenter)
                a.left < b.left -> listOf(a.centerRight, b.centerLeft)
                else -> listOf(a.centerLeft, b.centerRight)
            }
            DiagramRoute(link, path, 0)
        }
    } else if (horizontal) {
        val gap = if (available < 280f) 16f else 22f
        val minima = ranks.indices.map { if (it == 0) minOf(80f, preferred.getValue(requireNotNull(root).id).coerceAtLeast(60f)) else 76f }
        val wants = ranks.mapIndexed { i, row ->
            row.maxOf { preferred.getValue(it.id) }.coerceIn(minima[i], if (i == 0) 112f else 180f)
        }
        val budget = (available - gap * ranks.lastIndex).coerceAtLeast(minima.sum())
        val extra = (budget - minima.sum()).coerceAtLeast(0f)
        val demand = (wants.sum() - minima.sum()).coerceAtLeast(1f)
        val widths = wants.mapIndexed { i, want -> minima[i] + (want - minima[i]) * (extra / demand).coerceAtMost(1f) }
        val span = widths.sum() + gap * ranks.lastIndex
        width = maxOf(available, span)
        val positions = widths.runningFold((width - span) / 2) { x, w -> x + w + gap }
        val byId = nodes.associateBy { it.id }
        fun place(node: KnowledgeNode, top: Float, branch: Int): Float {
            val depth = rank.getValue(node.id)
            val w = widths[depth]
            val h = height(node, w)
            val children = outgoing[node.id].orEmpty()
            var bottom = top
            val before = tiles.size
            children.forEachIndexed { i, link ->
                if (i > 0) bottom += if (depth == 0) 14f else 7f
                bottom = place(byId.getValue(link.to), bottom, if (depth == 0) i else branch)
            }
            val y = top + ((bottom - top - h) / 2).coerceAtLeast(0f)
            // Move the entire child block if the parent has a longer, wrapped label.
            if (children.isNotEmpty() && bottom < top + h) {
                val dy = (top + h - bottom) / 2
                for (id in tiles.keys.drop(before)) {
                    val tile = tiles.getValue(id)
                    tiles[id] = tile.copy(bounds = tile.bounds.translate(0f, dy))
                }
            }
            val x = positions[depth]
            tiles[node.id] = DiagramTile(Rect(x, y, x + w, y + h), branch, depth == 0, children.isEmpty())
            return maxOf(bottom, y + h)
        }
        total = place(requireNotNull(root), 0f, -1)
        routes = edges.map { link ->
            val target = tiles.getValue(link.to)
            DiagramRoute(link, listOf(tiles.getValue(link.from).bounds.centerRight, target.bounds.centerLeft), target.branch)
        }
    } else {
        val detours = edges.filter { rank.getValue(it.to) != rank.getValue(it.from) + 1 }
        val rail = if (detours.isEmpty()) 0f else 12f + 7f * detours.size
        val gap = 14f
        val across = ranks.maxOf { it.size }
        width = maxOf(available, across * 88f + (across - 1) * gap + rail)
        val space = width - rail
        var y = if (detours.isEmpty()) 0f else 16f
        val rowTops = mutableListOf<Float>()
        val rowBottoms = mutableListOf<Float>()
        for ((level, row) in ranks.withIndex()) {
            rowTops.add(y)
            val cell = (space - (row.size - 1) * gap) / row.size
            val w = if (row.size == 1) preferred.getValue(row.first().id).coerceIn(minOf(122f, cell), minOf(240f, cell)) else minOf(cell, 192f)
            val h = row.maxOf { height(it, w) }
            val left = (space - row.size * w - (row.size - 1) * gap) / 2
            row.forEachIndexed { i, node ->
                val x = left + i * (w + gap)
                val start = node.id !in incoming || (level == 0 && row.size == 1)
                val branch = if (row.size > 1) i else if (start) -1 else 0
                tiles[node.id] = DiagramTile(Rect(x, y, x + w, y + h), branch, start, node.id !in outgoing)
            }
            rowBottoms.add(y + h)
            y += h + if (detours.isEmpty()) 24f else 36f
        }
        total = rowBottoms.last() + if (detours.isEmpty()) 0f else 16f
        routes = edges.map { link ->
            val a = tiles.getValue(link.from)
            val b = tiles.getValue(link.to)
            val lane = detours.indexOf(link)
            val from = a.bounds.bottomCenter
            val to = b.bounds.topCenter
            if (lane < 0) DiagramRoute(link, listOf(from, to), if (ranks[rank.getValue(link.to)].size > 1) b.branch else a.branch)
            else {
                val x = space + 9f + lane * 7f
                val out = rowBottoms[rank.getValue(link.from)] + 10f
                val into = rowTops[rank.getValue(link.to)] - 10f
                DiagramRoute(link, listOf(from, Offset(from.x, out), Offset(x, out), Offset(x, into), Offset(to.x, into), to), lane + 1)
            }
        }
    }
    return DiagramScene(tiles, routes, width, total, horizontal)
}
