package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.engine.GitVersion

// Topological log order gives each parent its longest distance from any tip.
// Repeat a hash as a routing slot until all its children have reached it.
internal fun gitLevels(rows: List<GitVersion>): List<List<String>> {
    val commits = rows.associateBy { it.hash }
    val depth = mutableMapOf<String, Int>()
    for (row in rows) for (parent in row.parents) if (parent in commits) {
        depth[parent] = maxOf(depth[parent] ?: 0, (depth[row.hash] ?: 0) + 1)
    }
    var level = commits.keys.filterNot(depth::containsKey)
    return List(if (rows.isEmpty()) 0 else 1 + (depth.values.maxOrNull() ?: 0)) { index ->
        val slots = level
        level = slots.flatMap { id ->
            if ((depth[id] ?: 0) > index) listOf(id) else commits.getValue(id).parents.filter(commits::containsKey)
        }.distinct()
        slots
    }
}

@Composable
internal fun GitTree(rows: List<GitVersion>, modifier: Modifier, select: (String) -> Unit) {
    val levels = remember(rows) { gitLevels(rows) }
    val commits = remember(rows) { rows.associateBy { it.hash } }
    val palette = listOf(workBlue, Color(0xFF159781), Color(0xFF9571D8), Color(0xFFC98234))
    val surface = Dsh.colors.floating
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Column(modifier.fillMaxWidth()) {
        var zoom by remember { mutableFloatStateOf(1f) }
        var shift by remember { mutableStateOf(Offset.Zero) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("拖动 · 双指缩放 · 点提交", Modifier.weight(1f), color = workMuted,
                style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("复位", Modifier.pressable({ zoom = 1f; shift = Offset.Zero }).padding(12.dp),
                color = workBlue, style = DshType.xs13m)
        }
        BoxWithConstraints(Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp)).background(surface.copy(.48f))) {
            val columns = levels.maxOf { it.size }
            val dx = (maxWidth / columns.coerceAtMost(2)).coerceIn(144.dp, 224.dp)
            val dy = 100.dp * fontScale + 34.dp
            val width = dx * columns
            val height = dy * levels.size
            val viewport = Offset(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
            val content = with(LocalDensity.current) { Offset(width.toPx(), height.toPx()) }
            fun limit(pos: Offset, scale: Float): Offset {
                val gap = viewport - content * scale
                return Offset(if (gap.x >= 0) gap.x / 2 else pos.x.coerceIn(gap.x, 0f),
                    pos.y.coerceIn(minOf(gap.y, 0f), 0f))
            }
            Box(Modifier.fillMaxSize().pointerInput(viewport, content) {
                // Capture a second finger before two different clickable nodes can claim it.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var moving = false
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val first = event.changes.first()
                        if (event.changes.size > 1 || (first.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                            moving = true
                        }
                        if (moving) {
                            val focus = event.calculateCentroid(useCurrent = false)
                            if (focus != Offset.Unspecified) {
                                val next = (zoom * event.calculateZoom()).coerceIn(.45f, 2.5f)
                                val pivot = (limit(shift, zoom) - focus) * (next / zoom)
                                shift = limit(focus + event.calculatePan() + pivot, next)
                                zoom = next
                            }
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }.wrapContentSize(Alignment.TopStart, unbounded = true).size(width, height).graphicsLayer {
                val pos = limit(shift, zoom)
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = pos.x
                translationY = pos.y
                scaleX = zoom
                scaleY = zoom
            }) {
                fun center(level: Int, lane: Int) = width / 2 + dx * (lane - (levels[level].size - 1) / 2f)
                Canvas(Modifier.matchParentSize()) {
                    levels.forEachIndexed { i, slots ->
                        val next = levels.getOrNull(i + 1).orEmpty()
                        slots.forEachIndexed { lane, id ->
                            val x = center(i, lane).toPx()
                            val y = dy.toPx() * (i + .5f)
                            val bend = y + dy.toPx() / 2
                            val routing = id in next
                            val targets = if (routing) listOf(id) else commits.getValue(id).parents
                            for (target in targets) {
                                val j = next.indexOf(target)
                                val end = if (j < 0) x else center(i + 1, j).toPx()
                                val tint = palette[maxOf(lane, j) % palette.size]
                                val path = Path().apply {
                                    moveTo(x, y)
                                    lineTo(x, bend - 17.dp.toPx())
                                    if (j < 0) lineTo(x, bend - 4.dp.toPx()) else {
                                        cubicTo(x, bend + 5.dp.toPx(), end, bend - 5.dp.toPx(), end, bend + 17.dp.toPx())
                                        lineTo(end, y + dy.toPx())
                                    }
                                }
                                drawPath(path, tint.copy(.74f), style = Stroke(2.dp.toPx()))
                                if (j < 0) drawCircle(tint, 2.dp.toPx(), Offset(x, bend - 4.dp.toPx()))
                            }
                        }
                    }
                }
                levels.forEachIndexed { i, slots ->
                    slots.forEachIndexed node@{ lane, id ->
                        if (id in levels.getOrNull(i + 1).orEmpty()) return@node
                        val row = commits.getValue(id)
                        val tint = if (row.current) workBlue else palette[lane % palette.size]
                        val shape = RoundedCornerShape(15.dp)
                        Column(Modifier.offset(center(i, lane) - dx / 2 + 6.dp, dy * i + 17.dp)
                            .size(dx - 12.dp, dy - 34.dp).clip(shape).background(surface)
                            .background(tint.copy(if (row.current) .10f else .025f))
                            .border(if (row.current) 1.5.dp else 1.dp, tint.copy(if (row.current) .75f else .30f), shape)
                            .pressable({ select(id) }).padding(horizontal = 10.dp), verticalArrangement = Arrangement.Center) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Box(Modifier.size(8.dp).background(tint, CircleShape))
                                Text(id.take(7), color = workInk, style = DshType.xxs12m.copy(fontFamily = FontFamily.Monospace), maxLines = 1)
                                if (row.current) Text("当前", color = workBlue, style = DshType.xxxs11, maxLines = 1)
                            }
                            Text(row.subject, Modifier.padding(vertical = 4.dp), color = workInk, style = DshType.s14m,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val label = listOfNotNull(if (row.parents.size > 1) "合并" else if (row.parents.isEmpty()) "初始" else null,
                                row.labels.ifBlank { null }).joinToString(" · ")
                            Text(label.ifBlank { row.date }, color = workMuted, style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
