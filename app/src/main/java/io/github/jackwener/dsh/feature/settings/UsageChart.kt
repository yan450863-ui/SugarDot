package io.github.jackwener.dsh.feature.settings

import android.graphics.Paint
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import io.github.jackwener.dsh.core.designsystem.LocalDshColors
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.isSpecified
import kotlin.math.*

internal fun usageCeiling(high: Double): Double {
    if (high <= 0) return 1.0
    val scale = 10.0.pow(floor(log10(high / 4)))
    return listOf(1.0,1.25,1.5,2.0,2.5,3.0,3.5,4.0,5.0,6.0,7.0,8.0,9.0,10.0).firstOrNull { it * scale * 4 >= high }
        ?.times(4 * scale) ?: high
}

internal fun usageBucketAt(position: Float, left: Float, width: Float, count: Int, last: Int): Int? {
    if (count <= 0 || last < 0 || width <= 0f || position < left || position >= left + width) return null
    return ((position - left) / width * count).toInt().coerceIn(0, count - 1).coerceAtMost(last)
}

@Composable
internal fun UsagePlot(buckets: List<UsageBucket>, series: List<UsageSeries>, metric: UsageMetric,
                        lines: Boolean, selected: Int, last: Int, motion: Boolean, spacing: Dp = Dp.Unspecified,
                        annotation: (@Composable () -> Unit)? = null, select: (Int) -> Unit) {
    if (buckets.isEmpty() || series.isEmpty()) return
    val colors = LocalDshColors.current
    val reveal = remember { Animatable(1f) }
    LaunchedEffect(series, metric, lines, motion) {
        if (motion) { reveal.snapTo(.42f); reveal.animateTo(1f, tween(380)) } else reveal.snapTo(1f)
    }
    val values = remember(series, metric, last) { series.map { s -> s.points.mapIndexed { i, point -> if (i <= last) point?.value(metric) else null } } }
    val current by rememberUpdatedState(selected)
    val onSelect by rememberUpdatedState(select)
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
        color = colors.labelSecondary.toArgb()
        textSize = with(density) { 11.sp.toPx() }
    } }
    val ticks = (0..4).map { axis(top * it / 4) }
    val axisWidth = ticks.maxOf { paint.measureText(it) } + with(density) { 8.dp.toPx() }
    val rightAxis = spacing.isSpecified
    val faded by animateFloatAsState(if (selected < 0) 1f else .3f,
        tween(if (motion) 210 else 0), label = "弱化未选时段")
    val left = if (rightAxis) 0f else axisWidth
    val endGap = if (rightAxis) 0f else with(density) { 6.dp.toPx() }
    val dx = buckets.maxOf { paint.measureText(it.tick) } + with(density) { (if (rightAxis) 4.dp else 12.dp).toPx() }
    val missing = values.none { row -> row.any { it != null } }
    if (missing) {
        Box(Modifier.fillMaxWidth().height(188.dp), contentAlignment = Alignment.Center) {
            Text(when (metric) {
                UsageMetric.Cost -> "此周期没有可计价的记录"
                UsageMetric.Speed, UsageMetric.Latency -> "此周期没有有效计时"
                else -> "此周期未上报${metric.title}数据"
            }, fontSize = 14.sp, lineHeight = 22.sp, color = colors.labelSecondary)
        }
        return
    }
    val count = buckets.size
    val tip = if (selected < 0) "全部时段" else buckets[selected].label + " " + series.mapNotNull { s -> s.points[selected]?.value(metric)?.let { s.name + " " + usageAmount(metric, it) } }.joinToString()
    val scale = if (!rightAxis) Modifier else Modifier.drawBehind {
        paint.alpha = 255
        paint.textAlign = Paint.Align.LEFT
        val base = size.height - paint.textSize - 14.dp.toPx()
        ticks.forEachIndexed { i, tick ->
            val y = base - (base - paint.textSize) * i / 4
            drawContext.canvas.nativeCanvas.drawText(tick, size.width - axisWidth + 6.dp.toPx(), y + paint.textSize * .35f, paint)
        }
    }.padding(end = with(density) { axisWidth.toDp() })
    BoxWithConstraints(Modifier.fillMaxWidth().then(scale)) {
        val grouped = !lines && metric.average
        val minStep = if (grouped) (series.size * 13 + 12).dp else 0.dp
        val stepWidth = if (rightAxis) maxOf(spacing, minStep) else maxOf(6.dp, minStep)
        val minWidth = stepWidth * count + if (rightAxis) 0.dp else with(density) { (left + endGap).toDp() }
        val initial = if (rightAxis) stepWidth * (last + 1) - maxWidth else minWidth - maxWidth
        val scroll = rememberScrollState(with(density) { initial.roundToPx().coerceAtLeast(0) })
        var previousStep by remember { mutableStateOf(stepWidth) }
        LaunchedEffect(stepWidth) {
            if (stepWidth == previousStep) return@LaunchedEffect
            val offset = with(density) {
                if (previousStep * count <= maxWidth) initial.roundToPx()
                else ((scroll.value + maxWidth.toPx()) * (stepWidth / previousStep) - maxWidth.toPx()).roundToInt()
            }
            previousStep = stepWidth
            scroll.scrollTo(offset.coerceAtLeast(0))
        }
        if (rightAxis && minWidth > maxWidth && selected >= 0) {
            LaunchedEffect(selected, minWidth, maxWidth) {
                val x = with(density) { stepWidth.toPx() * (selected + .5f) }
                val width = with(density) { maxWidth.toPx() }
                snapshotFlow { scroll.value }.collect { if (x - it !in 0f..width) onSelect(-1) }
            }
        }
        val canvas = if (minWidth > maxWidth) Modifier.horizontalScroll(scroll).width(minWidth) else Modifier.fillMaxWidth()
        val gestures = if (minWidth > maxWidth) Modifier else Modifier.pointerInput(left, count, last) {
            detectHorizontalDragGestures { change, _ ->
                usageBucketAt(change.position.x, left, size.width - left - endGap, count, last)?.let {
                    if (it != current) onSelect(it)
                }
                change.consume()
            }
        }
        Canvas(canvas.height(if (rightAxis) 210.dp else 188.dp).then(gestures).graphicsLayer { alpha = reveal.value }.semantics {
            contentDescription = metric.heading + if (lines) "折线图" else "柱状图"
            stateDescription = tip
            customActions = listOf(
                CustomAccessibilityAction("上一时段") { select(if (selected <= 0) last else selected - 1); true },
                CustomAccessibilityAction("下一时段") { select(if (selected < 0) 0 else (selected + 1).coerceAtMost(last)); true },
                CustomAccessibilityAction("全部时段") { select(-1); true })
        }.pointerInput(left, count, last) {
            detectTapGestures { pos ->
                val i = usageBucketAt(pos.x, left, size.width - left - endGap, count, if (rightAxis) count - 1 else last)
                if (i != null && i > last) return@detectTapGestures
                onSelect(if (i != null && i != current) i else -1)
            }
        }) {
            val base = size.height - paint.textSize - 14.dp.toPx()
            val height = base - paint.textSize
            val step = (size.width - left - endGap) / count
            fun x(i: Int) = left + (i + .5f) * step
            fun y(value: Double) = base - (value / top * height).toFloat()
            val grid = colors.labelTertiary.copy(.23f)
            val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
            paint.alpha = 255
            paint.textAlign = Paint.Align.RIGHT
            ticks.forEachIndexed { i, tick ->
                val y = base - height * i / 4
                drawLine(grid, Offset(left,y), Offset(size.width,y), .85.dp.toPx(), pathEffect = if (i == 0) null else dash)
                if (!rightAxis) drawContext.canvas.nativeCanvas.drawText(tick, left - 7.dp.toPx(), y + paint.textSize * .35f, paint)
            }
            paint.textAlign = Paint.Align.CENTER
            val stride = if (rightAxis && count == 24 && minWidth <= maxWidth) {
                if (size.width < 260.dp.toPx()) 8 else 4
            } else ceil(dx / step).toInt().coerceAtLeast(1)
            for (i in buckets.indices step stride) {
                paint.alpha = if (i > last) 110 else 255
                val tick = buckets[i].tick
                val half = paint.measureText(tick)/2
                drawContext.canvas.nativeCanvas.drawText(tick, x(i).coerceIn(half, size.width-half), size.height - 3.dp.toPx(), paint)
            }
            if (lines) {
                values.forEachIndexed { j, points ->
                    val color = usageColor(series[j].index)
                    // Use zero for elapsed gaps only. Future buckets are outside the path.
                    fun heightAt(i: Int) = y(points[i] ?: 0.0)
                    val path = Path().apply { moveTo(x(0), heightAt(0)) }
                    for (i in 0 until last) {
                        val a = heightAt(i)
                        val b = heightAt(i + 1)
                        val m0 = usageSlope(if (i > 0) heightAt(i - 1) else null, a, b)
                        val m1 = usageSlope(a, b, if (i + 2 <= last) heightAt(i + 2) else null)
                        path.cubicTo(x(i) + step/3, a + m0/3, x(i+1) - step/3, b - m1/3, x(i+1), b)
                    }
                    val alpha = if (rightAxis) faded else 1f
                    if (rightAxis) {
                        val area = Path().apply {
                            addPath(path)
                            lineTo(x(last), base)
                            lineTo(x(0), base)
                            close()
                        }
                        drawPath(area, Brush.verticalGradient(listOf(color.copy(.19f * alpha), Color.Transparent)))
                    }
                    drawPath(path, color.copy(alpha = alpha), style = Stroke(2.3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    if (last == 0) drawCircle(color, 2.3.dp.toPx(), Offset(x(0), heightAt(0)))
                }
            } else for (i in buckets.indices) {
                val full = when {
                    !stacked -> min(step * .84f, (series.size * 16).dp.toPx())
                    rightAxis -> min(38.dp.toPx(), step * .67f)
                    else -> min(20.dp.toPx(), step * .62f)
                }
                val slot = full / series.size
                val width = if (stacked) full else slot * .82f
                var total = 0.0
                val topSegment = if (rightAxis && stacked) values.indexOfLast { (it[i] ?: 0.0) > 0 } else -1
                values.forEachIndexed { j, row ->
                    val a = row[i] ?: return@forEachIndexed
                    val color = usageColor(series[j].index).copy(alpha = when {
                        i == selected -> 1f
                        rightAxis -> faded
                        selected < 0 -> 1f
                        else -> .35f
                    })
                    val start = x(i) - full/2 + if (stacked) 0f else j * slot + (slot - width) / 2
                    val high = y(total + a)
                    val low = y(total)
                    if (low > high) {
                        if (rightAxis && stacked) {
                            if (j == topSegment) {
                                val radius = CornerRadius(minOf(5.dp.toPx(), width/2, low - high))
                                val topCap = RoundRect(start, high, start + width, low + .5f,
                                    topLeftCornerRadius = radius, topRightCornerRadius = radius)
                                drawPath(Path().apply { addRoundRect(topCap) }, color)
                            } else drawRect(color, Offset(start, high), Size(width, low-high+.5f))
                        } else drawRoundRect(color, Offset(start,high), Size(width, low-high), CornerRadius(min(4.dp.toPx(),width/3)))
                    }
                    if (stacked) total += a
                }
            }
            if (selected >= 0) {
                val end = if (rightAxis && stacked) y(values.sumOf { it[selected] ?: 0.0 }) else base
                drawLine(colors.labelSecondary.copy(.5f), Offset(x(selected), if (rightAxis) -9.dp.toPx() else 0f),
                    Offset(x(selected), end), 1.dp.toPx(), pathEffect = if (rightAxis) null else dash)
            }
        }
        if (selected >= 0 && annotation != null) {
            val width = maxOf(minWidth, maxWidth)
            val anchor by animateFloatAsState(selected + .5f, tween(130), label = "排名跟随")
            Box(Modifier.layout { child, limits ->
                val available = limits.maxWidth + axisWidth.roundToInt()
                val note = child.measure(limits.copy(maxWidth = available))
                layout(0, 0) {
                    val center = width.toPx() * anchor / count - scroll.value
                    val x = (center - note.width / 2f).roundToInt().coerceIn(0, available - note.width)
                    note.place(x, -note.height - 5.dp.roundToPx())
                }
            }) { annotation() }
        }
        if (rightAxis && minWidth > maxWidth) {
            Canvas(Modifier.align(Alignment.BottomStart).fillMaxWidth().offset(y = 7.dp).height(3.dp)) {
                val ratio = size.width / (size.width + scroll.maxValue)
                drawRect(colors.labelSecondary.copy(.10f))
                drawRoundRect(colors.labelSecondary.copy(.42f), Offset(scroll.value * ratio, 0f),
                    Size(size.width * ratio, size.height), androidx.compose.ui.geometry.CornerRadius(size.height / 2))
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

@Composable
internal fun UsageChartIcon(index: Int, color: Color) {
    Canvas(Modifier.size(16.dp)) {
        fun point(x: Float, y: Float) = Offset(size.width * x, size.height * y)
        if (index == 1) listOf(point(.05f,.84f),point(.4f,.39f),point(.62f,.58f),point(.95f,.11f)).zipWithNext { a,b ->
            drawLine(color, a, b, 1.8.dp.toPx(), StrokeCap.Round)
        } else listOf(.54f,.10f,.32f).forEachIndexed { i, y ->
            drawLine(color, point(.18f + i*.32f, y), point(.18f + i*.32f,.9f), 2.1.dp.toPx(), StrokeCap.Round)
        }
    }
}
