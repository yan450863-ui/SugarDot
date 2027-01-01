package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.session.CanvasElement
import io.github.jackwener.dsh.core.session.CanvasPoint
import io.github.jackwener.dsh.core.session.CanvasRegion
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

@Composable
internal fun BoardMessageCard(id: String, caption: String, region: CanvasRegion? = null, onLongPress: (() -> Unit)? = null) {
    val open = LocalBoard.current
    var full by rememberSaveable(id) { mutableStateOf(false) }
    var expanded by rememberSaveable(id) { mutableStateOf(true) }
    val edit = { if (open != null) open(id) else full = true }
    val action = stringResource(if (open != null) R.string.board_edit else R.string.board_preview)
    WorkCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).pressable(edit, Radius.md, onLongClick = onLongPress, onClickLabel = action).height(40.dp),
                verticalAlignment = Alignment.CenterVertically) {
                DIcon(R.drawable.sugar_board, size = 18.dp, tint = Dsh.colors.link)
                Text(stringResource(R.string.software_skill_canvas), Modifier.padding(start = 8.dp),
                    color = Dsh.colors.labelPrimary, style = DshType.s14m)
            }
            if (expanded && open != null && region != null) IconBtn(R.drawable.dsw_fullscreen_outline, { full = true },
                contentDescription = stringResource(R.string.board_preview))
            if (region != null || caption.isNotBlank()) {
                IconBtn(if (expanded) R.drawable.dsw_close_outline else R.drawable.dsw_chevron_right_outline,
                    { expanded = !expanded }, contentDescription = stringResource(if (expanded) R.string.board_collapse else R.string.board_expand))
            }
        }
        androidx.compose.animation.AnimatedVisibility(visible = expanded) {
            Column {
                if (region != null) CanvasPicture(region, false, edit)
                if (caption.isNotBlank()) Text(caption, Modifier.fillMaxWidth()
                    .pressable(edit, Radius.md, onLongClick = onLongPress, onClickLabel = action)
                    .padding(vertical = 6.dp), color = if (region == null) Dsh.colors.labelPrimary else Dsh.colors.labelSecondary,
                    style = if (region == null) DshType.s14 else DshType.xs13,
                    maxLines = if (region == null) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (full && region != null) io.github.jackwener.dsh.core.designsystem.CapsulePreview(region.fallback, { full = false }) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CanvasPicture(region, true) { full = false }
        }
    }
}

@Composable
private fun CanvasPicture(region: CanvasRegion, full: Boolean, onTap: () -> Unit) {
    val colors = Dsh.colors
    val palette = remember(colors) {
        mapOf("default" to colors.labelSecondary, "muted" to colors.labelSecondary, "accent" to colors.info,
            "success" to colors.success, "warning" to colors.warnLabel, "error" to colors.error)
    }
    val drawing = remember(region.elements) { CanvasDrawing(region.elements) }
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val density = LocalDensity.current
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(colors.bgModule)
        .border(Hairline, colors.borderL2, Radius.lg)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val height = if (full) (maxWidth * drawing.bounds.height / drawing.bounds.width)
                .coerceIn(200.dp, 440.dp) else (maxWidth * drawing.bounds.height / drawing.bounds.width).coerceIn(88.dp, 220.dp)
            Canvas(Modifier.fillMaxWidth().height(height).pressable(onTap, Radius.md)
                .semantics { contentDescription = region.fallback }) {
                val margin = 10.dp.toPx()
                val fit = min((size.width - margin * 2) / drawing.bounds.width, (size.height - margin * 2) / drawing.bounds.height)
                    .coerceAtLeast(0.01f)
                clipRect {
                    withTransform({
                        translate(size.width / 2 - drawing.bounds.center.x * fit, size.height / 2 - drawing.bounds.center.y * fit)
                        scale(fit, fit, Offset.Zero)
                    }) {
                        val unit = with(density) { 1.sp.toPx() }.coerceAtLeast(1f) / fit
                        drawing.draw(this, palette, colors.labelPrimary, colors.bgBase, measurer, unit)
                    }
                }
            }
        }
    }
}

internal class CanvasDrawing(elements: List<CanvasElement>) {
    val boxes = elements.filter { it.hasBox }.sortedBy { it.layer }
    private val byId = boxes.associateBy { it.id }
    val outlines by lazy { boxes.filter { it.type == "shape" }.associate { it.id to outline(it) } }
    val connectors = elements.filterNot { it.hasBox }.sortedBy { it.layer }.mapNotNull { edge ->
        val via = edge.points.map(CanvasPoint::offset)
        val points = if (edge.from == null) via else {
            val from = byId[edge.from] ?: return@mapNotNull null
            val to = byId[edge.to] ?: return@mapNotNull null
            listOf(anchor(from, via.firstOrNull() ?: to.box.center)) + via +
                anchor(to, via.lastOrNull() ?: from.box.center)
        }
        if (points.size >= 2) edge to points else null
    }

    val bounds: Rect = buildList {
        boxes.forEach { add(it.box.topLeft); add(it.box.bottomRight) }
        connectors.forEach { addAll(it.second) }
    }.let { corners ->
        if (corners.isEmpty()) Rect(0f, 0f, 64f, 64f)
        else Rect(corners.minOf { it.x } - 12, corners.minOf { it.y } - 18,
            corners.maxOf { it.x } + 12, corners.maxOf { it.y } + 18)
    }

    fun draw(
        scope: DrawScope, palette: Map<String, Color>, ink: Color, paper: Color, measurer: TextMeasurer, screenUnit: Float,
    ) = with(scope) {
        val targetDensity = this
        fun label(item: CanvasElement, area: Rect, centered: Boolean) {
            if (item.text.isBlank() || area.width < 2 || area.height < 2) return
            val fontSize = when (item.font) { "title" -> 24; "label" -> 14; "art" -> 23; else -> 18 }
            val weight = if (item.font == "title" || item.font == "art") FontWeight.Bold else FontWeight.Normal
            val family = when (item.font) { "mono" -> FontFamily.Monospace; "art" -> FontFamily.Serif; else -> FontFamily.SansSerif }
            val align = if (centered) TextAlign.Center else TextAlign.Start
            val preferredSize = maxOf(fontSize.toFloat(), 10 * screenUnit)
            val constraints = Constraints(minWidth = if (centered) area.width.toInt() else 0,
                maxWidth = area.width.toInt(), maxHeight = area.height.toInt())
            val style = TextStyle(color = (if (item.type == "text") palette[item.color] ?: ink else ink).copy(alpha = item.opacity / 100f), fontFamily = family, fontWeight = weight,
                fontStyle = if (item.font == "art") FontStyle.Italic else FontStyle.Normal, textAlign = align)
            fun measure(size: Float) = measurer.measure(item.text, style.copy(fontSize = size.toSp()),
                overflow = TextOverflow.Ellipsis, softWrap = true, maxLines = 4, constraints = constraints, density = targetDensity)
            var layout = measure(preferredSize)
            // Keep padding and the preferred font when possible. For small boxes, reflow before dropping text.
            val minimumSize = min(preferredSize, maxOf(fontSize * .70f, 8 * screenUnit))
            if (layout.hasVisualOverflow && minimumSize < preferredSize) {
                layout = measure((minimumSize + preferredSize) / 2)
                if (layout.hasVisualOverflow) layout = measure(minimumSize)
            }
            drawText(layout, topLeft = Offset(area.left, area.top + ((area.height - layout.size.height) / 2).coerceAtLeast(0f)))
        }
        for ((edge, points) in connectors) {
            val color = (palette[edge.color] ?: ink).copy(alpha = edge.opacity / 100f)
            val width = maxOf(1.4f, screenUnit) * edge.stroke
            val path = polygon(points, closed = false)
            drawPath(path, color, style = Stroke(width, pathEffect = if (edge.dashed) PathEffect.dashPathEffect(floatArrayOf(6f, 5f)) else null))
            if (edge.type == "arrow") {
                val tip = points.last()
                val before = points.dropLast(1).lastOrNull { (tip - it).getDistance() > 0.1f }
                if (before != null) {
                    val delta = tip - before
                    val direction = delta / delta.getDistance()
                    val cross = Offset(-direction.y, direction.x)
                    val base = tip - direction * 8f
                    drawPath(polygon(listOf(tip, base + cross * 3.8f, base - cross * 3.8f)), color)
                }
            }
            if (edge.text.isNotBlank()) {
                val middleIndex = (points.size - 1) / 2
                val middle = (points[middleIndex] + points[middleIndex + 1]) / 2f
                val width = min(140f, bounds.width - 8f)
                val centerX = middle.x.coerceIn(bounds.left + width / 2, bounds.right - width / 2)
                val area = Rect(centerX - width / 2, middle.y - 25, centerX + width / 2, middle.y - 3)
                drawRoundRect(paper.copy(alpha = 0.94f), area.topLeft, area.size, CornerRadius(4f))
                label(edge, area, true)
            }
        }
        for (item in boxes) {
            val color = (palette[item.color] ?: ink).copy(alpha = item.opacity / 100f)
            val box = item.box
            outlines[item.id]?.let { shape ->
                if (item.fill != "none") {
                    drawPath(shape, paper.copy(alpha = color.alpha))
                    val strength = if (item.fill == "solid") .36f else if (item.color == "default") .05f else .13f
                    drawPath(shape, color.copy(alpha = color.alpha * strength))
                }
                drawPath(shape, color, style = Stroke(maxOf(1.3f, screenUnit) * item.stroke,
                    pathEffect = if (item.dashed) PathEffect.dashPathEffect(floatArrayOf(8f, 6f)) else null))
            }
            val padding = if (item.type == "text" || item.font == "label" && box.width <= 48f) min(3f, min(box.width, box.height) / 8)
                else min(9f, min(box.width, box.height) / 5)
            label(item, box.deflate(padding), item.type == "shape")
        }
    }
}

private fun CanvasPoint.offset() = Offset(x, y)
private val CanvasElement.box: Rect get() = Rect(x, y, x + width, y + height)

private fun anchor(item: CanvasElement, toward: Offset): Offset {
    val rect = item.box
    val delta = toward - rect.center
    if (delta.getDistance() < 0.001f) return rect.center
    val halfWidth = (if (item.shape == "circle") min(rect.width, rect.height) else rect.width) / 2
    val halfHeight = (if (item.shape == "circle") min(rect.width, rect.height) else rect.height) / 2
    val horizontal = abs(delta.x) / halfWidth
    val vertical = abs(delta.y) / halfHeight
    val distance = when (item.shape) {
        "ellipse", "circle", "ring" -> sqrt(horizontal * horizontal + vertical * vertical)
        "diamond" -> horizontal + vertical
        else -> maxOf(horizontal, vertical)
    }
    return rect.center + delta / distance
}

private fun polygon(points: List<Offset>, closed: Boolean = true) = Path().apply {
    val first = points.firstOrNull() ?: return@apply
    moveTo(first.x, first.y)
    points.drop(1).forEach { lineTo(it.x, it.y) }
    if (closed) close()
}

private fun outline(item: CanvasElement): Path {
    val box = item.box
    val corner = min(10f, box.height / 2)
    fun position(horizontal: Float, vertical: Float) = Offset(box.left + box.width * horizontal, box.top + box.height * vertical)
    fun vertices(vararg ratios: Pair<Float, Float>) = polygon(ratios.map { position(it.first, it.second) })
    fun radial(count: Int, radius: (Int) -> Float) = List(count) { index ->
        val angle = (2 * PI * index / count - PI / 2).toFloat()
        position(0.5f + cos(angle) * radius(index) / 2, 0.5f + sin(angle) * radius(index) / 2)
    }
    return when (item.shape) {
        "rounded", "capsule" -> Path().apply {
            addRoundRect(RoundRect(box, CornerRadius(if (item.shape == "capsule") min(box.width, box.height) / 2 else corner)))
        }
        "circle", "ellipse", "ring" -> Path().apply {
            val ellipse = if (item.shape == "circle") Rect(center = box.center, radius = min(box.width, box.height) / 2) else box
            addOval(ellipse)
            if (item.shape == "ring") {
                fillType = PathFillType.EvenOdd
                addOval(Rect(position(.23f, .23f), position(.77f, .77f)))
            }
        }
        "triangle" -> vertices(.5f to 0f, 1f to 1f, 0f to 1f)
        "diamond" -> vertices(.5f to 0f, 1f to .5f, .5f to 1f, 0f to .5f)
        "hexagon" -> vertices(.22f to 0f, .78f to 0f, 1f to .5f, .78f to 1f, .22f to 1f, 0f to .5f)
        "funnel" -> vertices(0f to 0f, 1f to 0f, .65f to .62f, .65f to .9f, .35f to 1f, .35f to .62f)
        "bubble" -> vertices(0f to 0f, 1f to 0f, 1f to .78f, .38f to .78f, .20f to 1f, .20f to .78f, 0f to .78f)
        "star" -> polygon(radial(10) { if (it % 2 == 0) 1f else .54f })
        "gear" -> polygon(radial(32) { if (it % 4 in 1..2) 1f else .79f })
        "svg" -> Path().apply {
            for ((op, args) in io.github.jackwener.dsh.core.session.canvasPath(item.path).orEmpty()) {
                fun x(i: Int) = box.left + box.width * args[i] / 100f
                fun y(i: Int) = box.top + box.height * args[i] / 100f
                when (op) {
                    'M' -> moveTo(x(0), y(1))
                    'L' -> lineTo(x(0), y(1))
                    'C' -> cubicTo(x(0), y(1), x(2), y(3), x(4), y(5))
                    'Q' -> quadraticTo(x(0), y(1), x(2), y(3))
                    'Z' -> close()
                }
            }
        }
        "polygon" -> polygon(item.points.map { box.topLeft + it.offset() })
        "curve" -> smoothOutline(item.points.map { box.topLeft + it.offset() })
        "cloud" -> smoothOutline(listOf(.04f to .59f, .14f to .38f, .29f to .37f, .37f to .13f,
            .53f to .08f, .69f to .28f, .83f to .22f, .96f to .42f, .99f to .68f, .84f to .90f,
            .25f to .93f, .04f to .84f).map { position(it.first, it.second) })
        "cylinder" -> Path().apply {
            val top = Rect(position(0f, 0f), position(1f, .32f))
            val bottom = Rect(position(0f, .68f), position(1f, 1f))
            arcTo(top, 180f, 180f, true)
            arcTo(bottom, 0f, 180f, false)
            close()
            arcTo(top, 0f, 180f, true)
        }
        else -> Path().apply { addRect(box) }
    }
}

private fun smoothOutline(points: List<Offset>) = Path().apply {
    if (points.size < 3) return@apply
    val start = (points.last() + points.first()) / 2f
    moveTo(start.x, start.y)
    points.forEachIndexed { index, point ->
        val before = (points[(index + points.size - 1) % points.size] + point) / 2f
        val after = (point + points[(index + 1) % points.size]) / 2f
        val controlFrom = before + (point - before) * (2f / 3f)
        val controlTo = after + (point - after) * (2f / 3f)
        cubicTo(controlFrom.x, controlFrom.y, controlTo.x, controlTo.y, after.x, after.y)
    }
    close()
}
