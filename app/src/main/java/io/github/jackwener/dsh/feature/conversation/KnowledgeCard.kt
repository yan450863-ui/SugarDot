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
            Text(graph.title, Modifier.weight(1f), style = DshType.base16m, color = c.labelPrimary)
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
    val rows = layers.maxOf { it.size }
    val font = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val short = nodes.all { it.label.length <= 6 && !it.label.contains('\n') }
    val previewHeight = LocalConfiguration.current.screenHeightDp.dp / 3
    val narrow = layers.size >= 4
    val oneLine = short && !narrow
    val h = (if (full) 68.dp else if (oneLine) 26.dp else 44.dp) * font
    val gap = if (full) 22.dp else if (narrow) 16.dp else 24.dp
    val inset = if (full) 5.dp else 3.dp
    val pitch = h + inset * 2
    val scroll = rememberScrollState()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val w = when {
            full -> 148.dp
            narrow -> 58.dp
            oneLine -> 104.dp
            else -> 108.dp
        } * font
        // Measure the complete diagram, then scale its layer and its layout footprint together.
        val viewport = if (full) Modifier.horizontalScroll(scroll) else Modifier.layout { measurable, limits ->
            val scene = measurable.measure(Constraints())
            val scale = minOf(1f, limits.maxWidth.toFloat() / scene.width,
                previewHeight.toPx() / scene.height)
            layout(limits.maxWidth, ceil(scene.height * scale).toInt()) {
                scene.placeWithLayer(((limits.maxWidth - scene.width * scale) / 2).toInt(), 0) {
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = scale
                    scaleY = scale
                }
            }
        }
        val positions = remember(layers) { buildMap {
            layers.forEachIndexed { x, layer -> layer.forEachIndexed { y, node -> put(node.id, x to (y + (rows - layer.size) / 2f)) } }
        } }
        Box(Modifier.fillMaxWidth().then(viewport)) {
            Box(Modifier.width((w + gap) * layers.size - gap).height(pitch * rows)) {
                Canvas(Modifier.matchParentSize()) {
                    for (edge in graph.edges) {
                        val (a,b) = positions.getValue(edge.from)
                        val (x,y) = positions.getValue(edge.to)
                        val dir = if (x > a) 1f else -1f
                        val start = Offset((w + gap).toPx() * a + if (dir > 0) w.toPx() else 0f, pitch.toPx() * (b + .5f))
                        val end = Offset((w + gap).toPx() * x + if (dir > 0) 0f else w.toPx(), pitch.toPx() * (y + .5f))
                        val mid = (start.x + end.x) / 2
                        val path = Path().apply {
                            moveTo(start.x, start.y)
                            if (x == a + 1) cubicTo(mid, start.y, mid, end.y, end.x, end.y)
                            else {
                                val lane = 2.dp.toPx()
                                lineTo(start.x + 9.dp.toPx() * dir, start.y)
                                lineTo(start.x + 9.dp.toPx() * dir, lane)
                                lineTo(end.x - 9.dp.toPx() * dir, lane)
                                lineTo(end.x - 9.dp.toPx() * dir, end.y)
                                lineTo(end.x, end.y)
                            }
                        }
                        drawPath(path, c.labelTertiary, style = Stroke(1.3.dp.toPx()))
                        for (v in listOf(-1,1)) drawLine(c.labelTertiary, end, end + Offset(-4.dp.toPx()*dir, 3.dp.toPx()*v), 1.5.dp.toPx())
                    }
                }
                nodes.forEach { node ->
                    val (x,y) = positions.getValue(node.id)
                    val ink = if (x == 0) c.selectionAccent else if (x == layers.lastIndex) c.success else c.labelPrimary
                    Box(Modifier.offset((w + gap) * x, pitch * y + inset).size(w,h).clip(Radius.md)
                        .background(ink.copy(alpha = .085f)).clickable(role = Role.Button, onClickLabel = "查看节点") { select(node.id) }.padding(horizontal = if (full) 6.dp else 4.dp), contentAlignment = Alignment.Center) {
                        Text(node.label, style = if (full) DshType.base16m else DshType.base16m.copy(fontSize = 15.sp, lineHeight = 20.sp), color = ink,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    if (full && (scroll.canScrollForward || scroll.canScrollBackward)) Text("左右滑动查看更多", style = DshType.xxs12, color = c.labelSecondary)
}
