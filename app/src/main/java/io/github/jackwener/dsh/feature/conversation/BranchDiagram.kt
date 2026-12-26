package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.pressable

@Composable
internal fun BranchDiagram(graph: KnowledgeGraph, full: Boolean, selected: String?, select: (String) -> Unit) {
    val c = Dsh.colors
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val style = DshType.base16m.copy(fontSize = if (full) 16.sp else 14.sp, lineHeight = if (full) 22.sp else 20.sp,
        textAlign = TextAlign.Center, lineBreak = androidx.compose.ui.text.style.LineBreak.Heading)
    val detail = DshType.xxs12.copy(lineHeight = 17.sp, textAlign = TextAlign.Center, lineBreak = androidx.compose.ui.text.style.LineBreak.Heading)
    val arrows = graph.type == "flowchart" || graph.type == "architecture"
    val tones = if (c.isDark) listOf(c.selectionAccent, Color(0xFF69D7BA), Color(0xFFC3A9FF), Color(0xFFFFBF80), Color(0xFFFFA6BF))
        else listOf(c.selectionAccent, Color(0xFF087B6B), Color(0xFF7652BB), Color(0xFFAA590E), Color(0xFFB63B61))
    fun tone(index: Int) = if (index < 0) c.selectionAccent else tones[index % tones.size]
    val returns = remember(graph) { graph.returnEdges() }
    val labels = remember(graph) { graph.nodes.associate { it.id to it.label } }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        val viewport = maxWidth.value
        val scene = remember(graph, viewport, density, style, detail, measurer) {
            with(density) {
                val preferred = graph.nodes.associate { n -> n.id to
                    (measurer.measure(n.label, style, softWrap = false).size.width.toDp().value + 16f) }
                graph.layoutDiagram(viewport, preferred) { node, w ->
                    val limits = Constraints(maxWidth = ((w - 14f) * density.density).toInt().coerceAtLeast(1))
                    val title = measurer.measure(node.label, style, constraints = limits).size.height
                    maxOf(48f, title.toDp().value + 12f)
                }
            }
        }
        val scroll = key(graph.draftId) { rememberScrollState() }
        Column {
            Box(Modifier.fillMaxWidth().horizontalScroll(scroll)) {
                Box(Modifier.size(scene.width.dp, scene.height.dp)) {
                    Canvas(Modifier.matchParentSize()) {
                        val stroke = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        for (route in scene.routes) {
                            val color = tone(route.branch).copy(alpha = .82f)
                            val points = route.points.map { it * density.density }
                            val start = points.first()
                            val end = points.last()
                            val path = Path().apply {
                                moveTo(start.x, start.y)
                                if (points.size > 2) points.drop(1).forEach { lineTo(it.x, it.y) }
                                else if (scene.horizontal) {
                                    val mid = (start.x + end.x) / 2
                                    cubicTo(mid, start.y, mid, end.y, end.x, end.y)
                                } else {
                                    val mid = (start.y + end.y) / 2
                                    cubicTo(start.x, mid, end.x, mid, end.x, end.y)
                                }
                            }
                            val line = if (route.edge in returns) Stroke(stroke.width, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect =
                                androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))) else stroke
                            drawPath(path, color, style = line)
                            if (arrows) {
                                val axis = when {
                                    points.size > 2 || (!scene.horizontal && start.y != end.y) -> Offset(0f, 1f)
                                    start.x > end.x -> Offset(-1f, 0f)
                                    else -> Offset(1f, 0f)
                                }
                                val base = end - axis * 6.dp.toPx()
                                val side = Offset(-axis.y, axis.x) * 3.6.dp.toPx()
                                drawPath(Path().apply {
                                    moveTo(end.x, end.y)
                                    lineTo((base + side).x, (base + side).y)
                                    lineTo((base - side).x, (base - side).y)
                                    close()
                                }, color)
                            }
                        }
                    }
                    graph.nodes.forEach { node ->
                        val tile = scene.tiles.getValue(node.id)
                        val rect = tile.bounds
                        val accent = tone(tile.branch)
                        val ink = if (tile.root) c.onSelectionAccent else if (tile.end) c.labelPrimary else accent
                        val shape = RoundedCornerShape(if (arrows && (tile.root || tile.end)) 20.dp else 11.dp)
                        val fill = when {
                            selected == node.id -> accent.copy(alpha = if (c.isDark) .32f else .20f)
                            tile.root -> c.selectionAccent
                            tile.end -> c.bgBase
                            else -> accent.copy(alpha = if (c.isDark) .16f else .10f)
                        }
                        Column(Modifier.absoluteOffset(rect.left.dp, rect.top.dp).size(rect.width.dp, rect.height.dp)
                            .clip(shape).background(fill).border((if (selected == node.id) 2 else 1).dp, accent.copy(alpha = if (tile.end) .58f else .72f), shape)
                            .pressable({ select(node.id) }, Radius.md, onClickLabel = "查看节点")
                            .padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center) {
                            Text(node.label, style = style, color = ink)
                        }
                    }
                }
            }
            for (route in scene.routes) {
                val edge = route.edge
                val back = edge in returns
                if (!back && edge.label.isBlank()) continue
                val condition = if (back) listOf("↩ 回退", edge.label).filter(String::isNotBlank).joinToString(" · ") else edge.label
                Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text(condition, style = DshType.xs13m, color = tone(route.branch))
                    Text(labels.getValue(edge.from) + " → " + labels.getValue(edge.to),
                        style = DshType.s14, color = c.labelPrimary)
                }
            }
            if (scene.width > viewport + 1f) Text("左右滑动查看完整图形", Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp),
                color = c.labelSecondary, style = detail)
        }
    }
}
