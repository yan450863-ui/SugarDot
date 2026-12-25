package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.ceil
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role


import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*

internal val LocalGraphBoard = staticCompositionLocalOf<((KnowledgeGraph) -> Unit)?> { null }

@Composable
internal fun KnowledgeCard(graph: KnowledgeGraph) {
    val c = Dsh.colors
    val context = LocalContext.current
    val editor = LocalGraphBoard.current
    var selected by rememberSaveable(graph.draftId) { mutableStateOf<String?>(null) }
    var full by rememberSaveable(graph.draftId) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.bgModule).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(graph.title, Modifier.weight(1f), style = DshType.base16m.copy(fontSize = 17.sp, lineHeight = 25.sp), color = c.labelPrimary)
            IconBtn(R.drawable.dsw_copy_outline, { copyText(context, graph.plainText()) }, contentDescription = "复制图形文字")
            IconBtn(R.drawable.dsw_fullscreen_outline, { full = true }, contentDescription = "放大图形")
        }
        Diagram(graph, false) { selected = it }
    }
    if (full) CapsulePreview(graph.title, { full = false }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Diagram(graph, true) { selected = it }
            Text(graph.plainText(), Modifier.padding(vertical = 16.dp), style = DshType.s14, color = c.labelPrimary)
            if (editor != null) DButton("编辑画布", { full = false; editor(graph) }, variant = BtnVariant.Outline)
        }
    }
    graph.nodes.firstOrNull { it.id == selected }?.let { node ->
        DDialog({ selected = null }, node.label, buttons = {
            DButton("关闭", { selected = null }, variant = BtnVariant.Outline)
        }) {
            if (node.date.isNotBlank()) Text(node.date, style = DshType.xs13m, color = c.selectionAccent)
            if (node.detail.isNotBlank()) Text(node.detail, style = DshType.s14, color = c.labelPrimary)
            val related = graph.edges.filter { it.from == node.id || it.to == node.id }
            if (related.isEmpty() && node.detail.isBlank()) Text(graph.fallback, style = DshType.s14)
            for (edge in related) {
                val target = graph.nodes.first { it.id == if (edge.from == node.id) edge.to else edge.from }
                val text = (if (edge.from == node.id) "→ " else "← ") + target.label + edge.label.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                Text(text, Modifier.fillMaxWidth().clickable { selected = target.id }.padding(vertical = 8.dp), style = DshType.s14m, color = c.selectionAccent)
            }
        }
    }
}

// Assign ranks only once. A cycle or a disconnected component starts a new run.
internal fun KnowledgeGraph.layers(): List<List<KnowledgeNode>> {
    val pending = nodes.associateBy { it.id }.toMutableMap()
    return buildList {
        while (pending.isNotEmpty()) {
            val blocked = edges.filter { it.from in pending }.map { it.to }.toSet()
            val layer = pending.values.filter { it.id !in blocked }.ifEmpty { listOf(pending.values.first()) }
            // Order siblings by their parents’ positions to reduce crossed edges.
            val positions = flatMap { group: List<KnowledgeNode> -> group }.mapIndexed { i, n -> n.id to i }.toMap()
            add(layer.sortedBy { n ->
                edges.filter { it.to == n.id }.mapNotNull { positions[it.from] }.average().takeIf { it.isFinite() } ?: Double.MAX_VALUE
            })
            layer.forEach { pending.remove(it.id) }
        }
    }
}

@Composable
private fun Diagram(graph: KnowledgeGraph, full: Boolean, select: (String) -> Unit) {
    val c = Dsh.colors
    val nodes = graph.nodes
    if (graph.type == "timeline" || graph.type == "gantt") {
        val gantt = graph.type == "gantt"
        val origin = nodes.minOf { it.start?.toEpochDay() ?: 0L }
        val span = (nodes.maxOf { it.end?.toEpochDay() ?: 0L } - origin + 1).toFloat()
        Column(if (full) Modifier else Modifier.heightIn(max = 208.dp).verticalScroll(rememberScrollState())) {
            nodes.forEachIndexed { index, node ->
                Row(Modifier.fillMaxWidth().clickable { select(node.id) }.height(IntrinsicSize.Min),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (gantt) {
                        Text(node.label, Modifier.weight(1f).padding(vertical = 10.dp), style = DshType.xs13m, color = c.labelPrimary)
                        Canvas(Modifier.weight(1.5f).height(12.dp).clip(Radius.sm).background(c.bgLayer2)) {
                            val left = size.width * (node.start!!.toEpochDay() - origin).toFloat() / span
                            val right = size.width * (node.end!!.toEpochDay() - origin + 1).toFloat() / span
                            drawRect(c.selectionAccent, Offset(left, 0f), androidx.compose.ui.geometry.Size((right-left).coerceAtLeast(2f), size.height))
                        }
                    } else {
                        Canvas(Modifier.width(14.dp).fillMaxHeight()) {
                            drawLine(c.borderL2, Offset(center.x, if (index == 0) center.y else 0f),
                                Offset(center.x, if (index == nodes.lastIndex) center.y else size.height), 2.dp.toPx())
                            drawCircle(c.selectionAccent, 4.dp.toPx())
                        }
                        Text(node.date, Modifier.weight(.8f).padding(vertical = 9.dp), style = DshType.xs13, color = c.labelSecondary)
                        Text(node.label, Modifier.weight(1.5f), style = DshType.s14m, color = c.labelPrimary)
                    }
                }
            }
        }
        if (gantt) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(nodes.minOf { it.start!! }, nodes.maxOf { it.end!! }).forEach { Text(it.toString(), style = DshType.xxs12, color = c.labelSecondary) }
        }
        return
    }
    val layers = remember(graph) { graph.layers() }
    val style = DshType.base16m.copy(fontSize = if (full) 16.sp else 15.sp, lineHeight = 22.sp)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val available = constraints.maxWidth
        val rail = with(density) { 22.dp.roundToPx() }
        val gap = with(density) { 24.dp.roundToPx() }
        val pad = with(density) { 10.dp.roundToPx() }
        val minimum = with(density) { 48.dp.roundToPx() }
        val labels = layers.flatten()
        val simple = layers.all { it.size == 1 } && graph.edges.size == labels.size - 1 &&
            labels.zipWithNext().all { (a,b) -> graph.edges.any { it.from == a.id && it.to == b.id } }
        val widths = labels.map { measurer.measure(it.label, style, softWrap = false).size.width + 2 * pad }
        val columns = if (simple) (available + gap).div(maxOf(widths.max(), minimum * 2) + gap).coerceIn(1, 3) else 1
        val w = ((available - if (simple) gap * (columns - 1) else 2 * rail) / columns).coerceAtLeast(1)
        val scene = LinkedHashMap<String, androidx.compose.ui.geometry.Rect>()
        var y = if (simple) 0 else gap / 2
        val groups = if (simple) labels.chunked(columns) else layers
        groups.forEachIndexed { row, group ->
            val heights = group.map { node ->
                val text = measurer.measure(node.label, style, constraints = Constraints(maxWidth = (w - 2 * pad).coerceAtLeast(1)))
                maxOf(minimum, text.size.height + 2 * pad)
            }
            group.forEachIndexed { i, node ->
                val col = if (row % 2 == 0) i else columns - 1 - i
                val x = if (simple) col * (w + gap) else rail
                val h = if (simple) heights.max() else heights[i]
                scene[node.id] = androidx.compose.ui.geometry.Rect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
                if (!simple) y += h + pad
            }
            y += if (simple) heights.max() + gap else gap - pad
        }
        val ranks = layers.flatMapIndexed { i, layer -> layer.map { it.id to i } }.toMap()
        Box(Modifier.fillMaxWidth().height(with(density) { (y - gap).toDp() })) {
            Canvas(Modifier.matchParentSize()) {
                val thickness = 1.6.dp.toPx()
                val tip = 5.dp.toPx()
                for (edge in graph.edges) {
                    val a = scene.getValue(edge.from)
                    val b = scene.getValue(edge.to)
                    val points = when {
                        simple && a.top == b.top -> if (a.left < b.left) listOf(a.centerRight, b.centerLeft) else listOf(a.centerLeft, b.centerRight)
                        simple -> listOf(a.bottomCenter, b.topCenter)
                        else -> {
                            val from = ranks.getValue(edge.from)
                            val to = ranks.getValue(edge.to)
                            val down = from + 1 == to
                            val start = if (down && layers[from].size == 1) a.bottomCenter else a.centerRight
                            val end = if (down && layers[to].size == 1) b.topCenter else b.centerLeft
                            val turn = if (from + 1 == to) scene.getValue(layers[from].last().id).bottom + gap / 2f
                                else scene.getValue(layers[to].first().id).top - gap / 2f
                            val right = size.width - rail * .4f
                            val left = rail * .4f
                            buildList {
                                add(start)
                                if (start == a.bottomCenter) add(Offset(start.x, turn))
                                else { add(Offset(right, start.y)); add(Offset(right, turn)) }
                                if (end == b.topCenter) add(Offset(end.x, turn))
                                else { add(Offset(left, turn)); add(Offset(left, end.y)) }
                                add(end)
                            }
                        }
                    }
                    points.zipWithNext().forEach { (u,v) -> drawLine(c.labelSecondary, u, v, thickness) }
                    val end = points.last()
                    val delta = end - points[points.lastIndex - 1]
                    val direction = delta / delta.getDistance().coerceAtLeast(1f)
                    for (side in listOf(-1,1)) drawLine(c.labelSecondary, end,
                        end - direction * tip + Offset(-direction.y,direction.x) * (tip * .7f * side), thickness)
                }
            }
            labels.forEach { node ->
                val rect = scene.getValue(node.id)
                val ink = if (node == labels.first()) c.selectedInk else c.labelPrimary
                Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(rect.left.toInt(),rect.top.toInt()) }
                    .size(with(density) { w.toDp() }, with(density) { rect.height.toDp() }).clip(Radius.md)
                    .background(if (node == labels.first()) c.selectedFill else c.bgBase)
                    .clickable(role = Role.Button, onClickLabel = "查看节点") { select(node.id) }
                    .padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                    Text(node.label, style = style, color = ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
    }
}
