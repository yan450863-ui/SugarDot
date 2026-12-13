package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.CanvasElement
import io.github.jackwener.dsh.core.session.CanvasPoint
import io.github.jackwener.dsh.core.session.canvasIdPattern
import kotlinx.serialization.json.*
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

internal val knowledgeKinds = mapOf("flowchart" to "流程图", "mindmap" to "思维导图", "architecture" to "架构图",
    "tree" to "树状图", "gantt" to "甘特图", "timeline" to "时间轴")

internal data class KnowledgeNode(val id: String, val label: String, val detail: String, val date: String,
    val start: LocalDate? = null, val end: LocalDate? = null)
internal data class KnowledgeLink(val from: String, val to: String, val label: String = "")
internal data class KnowledgeGraph(val type: String, val title: String, val nodes: List<KnowledgeNode>, val edges: List<KnowledgeLink>,
    val fallback: String) {
    val draftId by lazy { "graph-${UUID.nameUUIDFromBytes(toString().toByteArray())}" }
    fun plainText() = buildString {
        appendLine(title)
        val labels = nodes.associate { it.id to it.label }
        for (node in nodes) appendLine(listOf(node.date, node.label, node.detail).filter { it.isNotBlank() }.joinToString(" · "))
        for (edge in edges) appendLine("${labels[edge.from]} → ${labels[edge.to]}" + edge.label.takeIf(String::isNotBlank)?.let { "（$it）" }.orEmpty())
    }
}

private fun JsonObject.field(name: String) = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
private fun date(value: String?): LocalDate? = try { value?.let(LocalDate::parse) } catch (_: DateTimeParseException) { null }

internal fun parseKnowledge(type: String, data: JsonObject, fallback: String?): KnowledgeGraph? {
    val title = (data.field("title") ?: knowledgeKinds[type])?.takeIf { it.length in 1..80 } ?: return null
    val rows = (data["nodes"] ?: data["items"]) as? JsonArray ?: return null
    if (rows.size !in 1..16) return null
    val edges = mutableListOf<KnowledgeLink>()
    val nodes = rows.mapIndexed { index, raw ->
        val obj = raw as? JsonObject ?: return null
        val id = obj.field("id") ?: "n${index + 1}"
        val name = (obj.field("label") ?: obj.field("title"))?.takeIf { it.length in 1..60 } ?: return null
        val text = (obj.field("detail") ?: obj.field("text")).orEmpty()
        if (!canvasIdPattern.matches(id) || text.length > 320) return null
        obj.field("parent")?.takeIf(String::isNotBlank)?.let { edges += KnowledgeLink(it, id) }
        val start = date(obj.field("start"))
        val end = date(obj.field("end"))
        val time = when (type) {
            "gantt" -> {
                if (start == null || end == null || end < start) return null
                "$start 至 $end"
            }
            "timeline" -> (obj.field("date") ?: obj.field("time"))?.takeIf { it.length in 1..40 } ?: return null
            else -> ""
        }
        KnowledgeNode(id, name, text, time, start, end)
    }
    val ids = nodes.map { it.id }.toSet()
    if (ids.size != nodes.size) return null
    if ("edges" in data) {
        val array = data["edges"] as? JsonArray ?: return null
        for (raw in array) {
            val edge = raw as? JsonObject ?: return null
            val link = KnowledgeLink(edge.field("from") ?: return null, edge.field("to") ?: return null, edge.field("label").orEmpty())
            if (link.label.length > 30) return null
            edges.remove(KnowledgeLink(link.from, link.to))
            edges += link
        }
    }
    if (edges.size > 32 || edges.any { it.from !in ids || it.to !in ids || it.from == it.to }) return null
    if (type == "gantt" && nodes.size * 2 + 1 + edges.size > 64) return null
    if (edges.isEmpty() && type in setOf("flowchart", "timeline")) nodes.zipWithNext().forEach { (a,b) -> edges += KnowledgeLink(a.id, b.id) }
    if (nodes.size > 1 && edges.isEmpty() && type != "gantt") return null
    if (type in setOf("tree", "mindmap")) {
        val parent = edges.associate { it.to to it.from }
        if (parent.size != edges.size || parent.size != nodes.size - 1) return null
        for (id in ids) {
            var at: String? = id
            val visited = mutableSetOf<String>()
            while (at != null) { if (!visited.add(at)) return null; at = parent[at] }
        }
    }
    return KnowledgeGraph(type, title, nodes, edges, fallback ?: title)
}

internal fun knowledgeScale(width: Float, available: Float, large: Boolean): Float {
    val fit = (available / width).coerceAtMost(1f)
    return if (large) fit.coerceAtLeast(.96f) else fit.coerceAtLeast(.48f)
}

internal fun KnowledgeGraph.toBoard(): List<CanvasElement> {
    val elements = mutableListOf<CanvasElement>()
    val ids = nodes.mapTo(mutableSetOf()) { it.id }
    fun extra(name: String): String {
        var id = "g$name"
        while (!ids.add(id)) id = "g$id"
        return id
    }
    val colors = listOf("accent", "success", "warning", "accent", "muted")
    val byId = nodes.associateBy { it.id }
    fun box(node: KnowledgeNode, x: Float, y: Float, width: Float, height: Float, level: Int, label: String = node.label) {
        val shape = when {
            type == "flowchart" && (node == nodes.first() || node == nodes.last()) -> "capsule"
            type == "architecture" && (node.label.contains("数据库") || node.label.contains("存储")) -> "cylinder"
            else -> "rounded"
        }
        elements += CanvasElement(node.id, "shape", shape, x, y, width, height, label, colors[level % colors.size],
            font = if (type == "gantt") "label" else "body", stroke = if (level == 0) 2 else 1,
            group = if (type == "gantt" || type == "timeline") node.id else null)
    }
    when (type) {
        "timeline" -> nodes.forEachIndexed { i, node ->
            box(node, 170f, 24 + i * 100f, 262f, 62f, i)
            elements += CanvasElement(extra("time$i"), "text", x = 10f, y = 24 + i * 100f, width = 148f, height = 62f,
                text = node.date, color = "muted", font = "label", group = node.id)
        }
        "gantt" -> {
            val first = nodes.minOf { requireNotNull(it.start) }
            val last = nodes.maxOf { requireNotNull(it.end) }
            val span = 324f
            val unit = span / (last.toEpochDay() - first.toEpochDay() + 1)
            elements += CanvasElement(extra("range"), "text", x = 128f, y = 8f, width = span, height = 38f,
                text = "$first    →    $last", font = "label", color = "muted")
            nodes.forEachIndexed { i, node ->
                val start = requireNotNull(node.start).toEpochDay()
                val days = requireNotNull(node.end).toEpochDay() - start + 1
                val width = (unit * days).coerceAtLeast(16f)
                box(node, 128f + minOf(span - width, (start - first.toEpochDay()) * unit), 55f + 71 * i, width, 42f, i,
                    if (width >= 36f) "${days}天" else "")
                elements += CanvasElement(extra("task$i"), "text", x = 8f, y = 48f + i * 71, width = 112f, height = 56f,
                    text = node.label, font = "body", group = node.id)
            }
        }
        "mindmap", "tree" -> {
            val children = edges.groupBy { it.from }
            val root = nodes.first { n -> edges.none { it.to == n.id } }
            var slot = 0
            fun place(node: KnowledgeNode, depth: Int): Float {
                val positions = children[node.id].orEmpty().map { place(byId.getValue(it.to), depth + 1) }
                val center = if (positions.isEmpty()) (slot++).toFloat() else (positions.first() + positions.last()) / 2
                if (type == "mindmap") box(node, 16f + depth * 164, 16f + center * 86f, 124f, 64f, depth)
                else box(node, 16f + center * 158f, 16f + depth * 104, 134f, 62f, depth)
                return center
            }
            place(root, 0)
        }
        else -> {
            val layers = mutableMapOf<String, Int>()
            val remaining = nodes.toMutableList()
            while (remaining.isNotEmpty()) {
                val next = remaining.firstOrNull { node -> edges.filter { it.to == node.id }.all { it.from in layers } } ?: remaining.first()
                layers[next.id] = edges.filter { it.to == next.id }.mapNotNull { layers[it.from] }.maxOrNull()?.plus(1) ?: 0
                remaining.remove(next)
            }
            val levels = nodes.groupBy { layers.getValue(it.id) }
            val columns = levels.values.maxOf { it.size }
            for ((level, members) in levels) members.forEachIndexed { i, node ->
                val x = 28f + (i + (columns - members.size) / 2f) * 211f
                box(node, x, 16f + level * 122, 186f, 66f, level)
            }
        }
    }
    val boxes = elements.associateBy { it.id }
    val right = elements.maxOf { it.x + it.width }
    for ((i, edge) in edges.withIndex()) {
        val a = boxes.getValue(edge.from)
        val b = boxes.getValue(edge.to)
        val points = if (a.y > b.y && type in setOf("architecture", "flowchart")) {
            val lane = right + 18f + (i % 6) * 13
            listOf(CanvasPoint(lane, a.y + a.height / 2), CanvasPoint(lane, b.y + b.height / 2))
        } else emptyList()
        elements += CanvasElement(extra("edge$i"), if (type in setOf("mindmap", "tree", "timeline")) "line" else "arrow",
            from = edge.from, to = edge.to, points = points, text = edge.label, color = "muted", font = "label")
    }
    return elements
}
