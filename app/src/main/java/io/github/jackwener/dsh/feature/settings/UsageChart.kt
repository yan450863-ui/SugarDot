package io.github.jackwener.dsh.feature.settings

import android.graphics.Paint
import androidx.compose.foundation.Canvas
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
    val values = remember(series, metric) { series.map { s -> s.points.map { it?.value(metric) } } }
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
    val paint = remember(density) { Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color(0xff718096).toArgb()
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
            }, style = DshType.s14, color = Color(0xff65738a))
        }
        return
    }
    val count = buckets.size
    val focus = series.mapNotNull { s -> s.points.getOrNull(selected)?.let { s to it.value(metric) } }
        .sortedByDescending { it.second }
    val tip = if (selected < 0) "全部时段" else buckets[selected].label + " " + focus.joinToString { it.first.name + " " + usageAmount(metric,it.second) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minStep = if (metric.average && !lines) max(6, series.size * 2) else 6
        val minWidth = with(density) { left.toDp() } + (count * minStep + 8).dp
        val scroll = rememberScrollState()
        LaunchedEffect(minWidth, metric, lines) { if (minWidth > maxWidth) scroll.scrollTo(scroll.maxValue) }
        val canvas = if (minWidth > maxWidth) Modifier.horizontalScroll(scroll).width(minWidth) else Modifier.fillMaxWidth()
        Canvas(canvas.height(188.dp).semantics {
            contentDescription = metric.heading + if (lines) "折线图" else "柱状图"
            stateDescription = tip
            customActions = listOf(
                CustomAccessibilityAction("上一时段") { select(if (selected <= 0) last else selected - 1); true },
                CustomAccessibilityAction("下一时段") { select((selected + 1) % (last + 1)); true },
                CustomAccessibilityAction("全部时段") { select(-1); true })
        }.pointerInput(left, count, selected, last) {
            detectTapGestures { pos ->
                val i = floor((pos.x - left) * count / (size.width - left - 6.dp.toPx())).toInt()
                select(if (i in 0..last && i != selected) i else -1)
            }
        }) {
            val base = size.height - paint.textSize - 14.dp.toPx()
            val height = base - paint.textSize
            val step = (size.width - left - 6.dp.toPx()) / count
            fun x(i: Int) = left + (i + .5f) * step
            fun y(value: Double) = base - (value / top * height).toFloat()
            val grid = Color(0xffdce3ef)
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
                    var prev: Offset? = null
                    points.forEachIndexed { i, a ->
                        val point = a?.let { Offset(x(i), y(it)) }
                        if (point != null) {
                            prev?.let { drawLine(color, it, point, 2.dp.toPx(), StrokeCap.Round) }
                            drawCircle(color, if (i == selected) 4.dp.toPx() else 2.5.dp.toPx(), point)
                        }
                        prev = point
                    }
                }
            } else for (i in buckets.indices) {
                val full = if (stacked) min(29.dp.toPx(),step*.7f) else step*.84f
                val width = if (stacked) full else full / series.size
                var total = 0.0
                values.forEachIndexed { j, row ->
                    val a = row[i] ?: return@forEachIndexed
                    val color = usageColor(series[j].index).copy(alpha = if (selected < 0 || i == selected) 1f else .35f)
                    val start = x(i) - full/2 + if (stacked) 0f else j*width
                    drawRect(color, Offset(start,y(total + a)), Size(width, y(total) - y(total + a)))
                    if (stacked) total += a
                }
            }
            if (selected >= 0) drawLine(Color(0xff273952), Offset(x(selected), 0f), Offset(x(selected), base), 1.dp.toPx(), pathEffect = dash)
        }
        if (selected >= 0) {
            val anchor = if (selected < count / 2) Alignment.TopEnd else Alignment.TopStart
            Column(Modifier.align(anchor).widthIn(max = maxWidth * .7f).background(Color(0xf518243b), RoundedCornerShape(12.dp)).padding(10.dp)) {
                Text(buckets[selected].label, color = Color.White, style = DshType.xs13m)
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
