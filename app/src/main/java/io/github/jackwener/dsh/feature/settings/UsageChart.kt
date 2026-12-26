package io.github.jackwener.dsh.feature.settings

import android.graphics.Paint
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import io.github.jackwener.dsh.core.designsystem.Dsh
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.core.designsystem.DshType
import kotlin.math.*

internal fun usageCeiling(high: Double): Double {
    if (high <= 0) return 1.0
    val scale = 10.0.pow(floor(log10(high / 4)))
    return listOf(1.0,1.5,2.0,2.5,3.0,4.0,5.0,6.0,8.0,10.0).firstOrNull { it * scale * 4 >= high }
        ?.times(4 * scale) ?: high
}

@Composable
internal fun UsageChart(buckets: List<UsageBucket>, series: List<UsageSeries>, metric: UsageMetric,
                        lines: Boolean, selected: Int, last: Int, select: (Int) -> Unit) {
    if (buckets.isEmpty() || series.isEmpty()) return
    val colors = Dsh.colors
    val motion = io.github.jackwener.dsh.feature.conversation.rememberHomeMotion()
    val reveal = remember { Animatable(1f) }
    LaunchedEffect(series, metric, lines, motion) {
        if (motion) { reveal.snapTo(.42f); reveal.animateTo(1f, tween(380)) } else reveal.snapTo(1f)
    }
    val values = remember(series, metric, last) { series.map { s -> s.points.mapIndexed { i, point -> if (i <= last) point?.value(metric) else null } } }
    val available = remember(values) { buckets.indices.filter { i -> values.any { it[i] != null } } }
    val current by rememberUpdatedState(selected)
    val stacked = !lines && !metric.average
    val top = remember(values, stacked) {
        usageCeiling(buckets.indices.maxOf { i ->
            if (stacked) values.sumOf { it[i] ?: 0.0 } else values.maxOf { it[i] ?: 0.0 }
        })
    }
    val density = LocalDensity.current
    fun axis(value: Double) = when {
        value == 0.0 -> "0"
        metric == UsageMetric.Traffic -> usageAmount(metric, value).replace(" ", "")
        value < .01 -> decimal(value, 6)
        else -> compactUsage(value)
    }
    val paint = remember(density, colors) { Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colors.labelTertiary.toArgb()
        textSize = with(density) { 11.sp.toPx() }
    } }
    val ticks = (0..4).map { axis(top * it / 4) }
    val left = ticks.maxOf { paint.measureText(it) } + with(density) { 8.dp.toPx() }
    val dx = buckets.maxOf { paint.measureText(it.tick) } + with(density) { 12.dp.toPx() }
    val missing = values.none { row -> row.any { it != null } }
    if (missing) {
        Box(Modifier.fillMaxWidth().height(188.dp), contentAlignment = Alignment.Center) {
            Text(when (metric) {
                UsageMetric.Cost -> "此周期没有可计价的记录"
                UsageMetric.Speed, UsageMetric.Latency -> "此周期没有有效计时"
                else -> "此周期未上报${metric.title}数据"
            }, style = DshType.s14, color = colors.labelSecondary)
        }
        return
    }
    val count = buckets.size
    val focus = series.mapNotNull { s -> s.points.getOrNull(selected)?.value(metric)?.let { s to it } }
        .sortedByDescending { it.second }
    val tip = if (selected < 0) "全部时段" else buckets[selected].label + " " + focus.joinToString { it.first.name + " " + usageAmount(metric,it.second) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minStep = if (metric.average && !lines) max(6, series.size * 2) else 6
        val minWidth = with(density) { left.toDp() } + (count * minStep + 8).dp
        val scroll = rememberScrollState()
        LaunchedEffect(minWidth, metric, lines) { if (minWidth > maxWidth) scroll.scrollTo(scroll.maxValue) }
        val canvas = if (minWidth > maxWidth) Modifier.horizontalScroll(scroll).width(minWidth) else Modifier.fillMaxWidth()
        val gestures = if (minWidth > maxWidth) Modifier else Modifier.pointerInput(left, count, available) {
            detectHorizontalDragGestures { change, _ ->
                val at = (change.position.x - left) * count / (size.width - left - 6.dp.toPx()) - .5f
                available.minByOrNull { abs(at - it) }?.let { if (it != current) select(it) }
                change.consume()
            }
        }
        Canvas(canvas.height(188.dp).then(gestures).graphicsLayer { alpha = reveal.value }.semantics {
            contentDescription = metric.heading + if (lines) "折线图" else "柱状图"
            stateDescription = tip
            customActions = listOf(
                CustomAccessibilityAction("上一时段") { select(available.lastOrNull { it < selected } ?: available.last()); true },
                CustomAccessibilityAction("下一时段") { select(available.firstOrNull { it > selected } ?: available.first()); true },
                CustomAccessibilityAction("全部时段") { select(-1); true })
        }.pointerInput(left, count, available) {
            detectTapGestures { pos ->
                val at = (pos.x - left) * count / (size.width - left - 6.dp.toPx()) - .5f
                val i = available.minByOrNull { abs(at - it) }
                select(if (pos.x >= left && i != null && i != current) i else -1)
            }
        }) {
            val base = size.height - paint.textSize - 14.dp.toPx()
            val height = base - paint.textSize
            val step = (size.width - left - 6.dp.toPx()) / count
            fun x(i: Int) = left + (i + .5f) * step
            fun y(value: Double) = base - (value / top * height).toFloat()
            val grid = colors.labelTertiary.copy(.23f)
            val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
            paint.alpha = 255
            paint.textAlign = Paint.Align.RIGHT
            ticks.forEachIndexed { i, tick ->
                val y = base - height * i / 4
                drawLine(grid, Offset(left,y), Offset(size.width,y), .85.dp.toPx(), pathEffect = if (i == 0) null else dash)
                drawContext.canvas.nativeCanvas.drawText(tick, left - 7.dp.toPx(), y + paint.textSize * .35f, paint)
            }
            paint.textAlign = Paint.Align.CENTER
            val stride = ceil(dx / step).toInt().coerceAtLeast(1)
            for (i in buckets.indices step stride) {
                paint.alpha = if (i > last) 110 else 255
                val tick = buckets[i].tick
                val half = paint.measureText(tick)/2
                drawContext.canvas.nativeCanvas.drawText(tick, x(i).coerceIn(half, size.width-half), size.height - 3.dp.toPx(), paint)
            }
            if (lines) {
                values.forEachIndexed { j, points ->
                    val color = usageColor(series[j].index)
                    var i = 0
                    while (i < count) {
                        if (points[i] == null) { i++; continue }
                        val start = i
                        val path = Path().apply { moveTo(x(start), y(points[start]!!)) }
                        while (i + 1 < count && points[i + 1] != null) {
                            val a = y(points[i]!!)
                            val b = y(points[i + 1]!!)
                            // Zero slope at extrema. The two control heights stay inside the sampled interval.
                            val before = points.getOrNull(i - 1)?.let { y(it) }
                            val after = points.getOrNull(i + 2)?.let { y(it) }
                            val m0 = usageSlope(before, a, b)
                            val m1 = usageSlope(a, b, after)
                            path.cubicTo(x(i)+step/3, a+m0/3, x(i+1)-step/3, b-m1/3, x(i+1), b)
                            i++
                        }
                        if (values.size == 1 && i > start) {
                            val fill = Path().apply { addPath(path); lineTo(x(i), base); lineTo(x(start), base); close() }
                            drawPath(fill, Brush.verticalGradient(listOf(color.copy(.17f),color.copy(.01f)), endY = base))
                        }
                        drawPath(path, color, style = Stroke(2.45.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                        for (k in start..i) {
                            val p = Offset(x(k),y(points[k]!!))
                            if (k == selected) drawCircle(color.copy(.14f), 10.dp.toPx(), p)
                            val radius = if (k == selected) 5.dp.toPx() else 3.dp.toPx()
                            drawCircle(color, radius, p)
                            drawCircle(colors.bgLayer1, radius * .55f, p)
                        }
                        i++
                    }
                }
            } else for (i in buckets.indices) {
                val full = if (stacked) min(20.dp.toPx(),step*.62f) else step*.84f
                val width = if (stacked) full else full / series.size
                var total = 0.0
                values.forEachIndexed { j, row ->
                    val a = row[i] ?: return@forEachIndexed
                    val color = usageColor(series[j].index).copy(alpha = if (selected < 0 || i == selected) 1f else .35f)
                    val start = x(i) - full/2 + if (stacked) 0f else j*width
                    val high = y(total + a)
                    val low = y(total)
                    if (low > high) drawRoundRect(Brush.verticalGradient(listOf(color, color.copy(alpha = color.alpha * .72f)), high, low),
                        Offset(start,high), Size(width, low-high), androidx.compose.ui.geometry.CornerRadius(min(4.dp.toPx(),width/3)))
                    else if (a == 0.0 && total == 0.0) drawCircle(color, 1.5.dp.toPx(), Offset(start + width/2, low))
                    if (stacked) total += a
                }
            }
            if (selected >= 0) drawLine(colors.labelSecondary.copy(.6f), Offset(x(selected), 0f), Offset(x(selected), base), 1.dp.toPx(), pathEffect = dash)
        }
        if (selected >= 0) {
            val anchor = if (selected < count / 2) Alignment.TopEnd else Alignment.TopStart
            Column(Modifier.align(anchor).widthIn(max = maxWidth * .7f).background(Color(0xf518243b), RoundedCornerShape(12.dp)).padding(10.dp)) {
                Text(buckets[selected].label + if (metric.average) " · 平均" else "", color = Color.White, style = DshType.xs13m)
                if (focus.isEmpty()) Text("暂无请求", style = DshType.xxs12, color = Color.White)
                focus.take(4).forEach { (s, amount) ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(8.dp).background(usageColor(s.index), RoundedCornerShape(2.dp)))
                        Text(s.name, Modifier.weight(1f), style = DshType.xxs12, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(usageAmount(metric, amount), style = DshType.xxs12, color = Color.White)
                    }
                }
                if (focus.size > 4) Text("另有 ${focus.size-4} 项", style = DshType.xxs12, color = Color.White)
            }
        }
    }
}

internal fun usageSlope(left: Float?, center: Float, right: Float?): Float {
    if (left == null) return (right ?: center) - center
    if (right == null) return center - left
    val a = center - left
    val b = right - center
    return if (a * b <= 0f) 0f else 2f * a * b / (a + b)
}
