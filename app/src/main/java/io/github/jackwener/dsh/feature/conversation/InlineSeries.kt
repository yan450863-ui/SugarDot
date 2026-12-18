package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.*
import kotlin.math.roundToInt

internal fun seriesScale(rows: List<Datum>, kind: String): List<Float> {
    val low = if (kind == "trend") rows.minOf { it.number } else 0.0
    val high = if (kind == "progress") 100.0 else rows.maxOf { it.number }
    return rows.map { if (high == low) { if (kind == "trend") .5f else 0f } else ((it.number - low) / (high - low)).toFloat() }
}

internal fun trendTicks(rows: List<Datum>): List<String> {
    val high = rows.maxOf { it.number }.toBigDecimal()
    val low = rows.minOf { it.number }.toBigDecimal()
    val range = (high - low).stripTrailingZeros()
    val count = if (high.compareTo(low) == 0) 0 else if (range.unscaledValue().mod(3.toBigInteger()).signum() == 0) 3 else 2
    val step = range.divide(count.coerceAtLeast(1).toBigDecimal())
    return (0..count).map { i ->
        val tick = (high - step * i.toBigDecimal()).stripTrailingZeros()
        tick.toPlainString().takeIf { it.length <= 9 } ?: tick.round(java.math.MathContext(4)).toString()
    }
}

@Composable
internal fun InlineSeries(data: ReplyPart.Data, full: Boolean = false, initialFocus: Int? = null) {
    val c = Dsh.colors
    val accent = when (data.options.accent) {
        "green" -> c.success
        "purple" -> androidx.compose.ui.graphics.Color(if (c.isDark) 0xffc7a6ff else 0xff7850bd)
        "orange" -> androidx.compose.ui.graphics.Color(if (c.isDark) 0xffffb36a else 0xffb95610)
        "blue" -> c.info
        else -> c.selectionAccent
    }
    val trend = data.kind == "trend"
    val rows = data.rows
    val scale = remember(data) { seriesScale(rows, data.kind) }
    var focus by rememberSaveable(data) { mutableIntStateOf(initialFocus ?: if (trend) rows.lastIndex else -1) }
    var expanded by rememberSaveable(data) { mutableStateOf(full) }
    val unit = if (data.unit.isBlank() || data.unit == "%" || data.unit.startsWith("°")) data.unit else " ${data.unit}"
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(if (trend) 6.dp else 2.dp)) {
        if (!full && (!trend || data.title.isNotBlank())) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(data.title, Modifier.weight(1f), style = DshType.body.copy(fontWeight = FontWeight.SemiBold), color = c.labelPrimary)
            if (!trend && data.options.fullscreen) ChartDetail(data.title, data::readableText) { InlineSeries(data, full = true, initialFocus = focus) }
        }
        if (trend) {
            val point = rows[focus.coerceIn(rows.indices)]
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(point.label, style = DshType.xs13m, color = c.labelSecondary)
                    Text(point.display + unit, style = DshType.xl24.copy(fontSize = 20.sp, lineHeight = 27.sp), color = c.labelPrimary)
                }
                TextButton({ expanded = !expanded }) { Text(if (expanded) "收起数据" else "查看数据") }
                if (!full && data.options.fullscreen) ChartDetail(data.title, data::readableText) { InlineSeries(data, full = true, initialFocus = focus) }
            }
            val ticks = remember(rows) { trendTicks(rows) }
            val inset = with(LocalDensity.current) { 7.sp.toDp() }
            Row(Modifier.fillMaxWidth().height((if (full) 200.dp else 96.dp) + inset * 2), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.fillMaxHeight().widthIn(max = 88.dp), horizontalAlignment = Alignment.End,
                    verticalArrangement = if (ticks.size == 1) Arrangement.Center else Arrangement.SpaceBetween) {
                    ticks.forEach { Text(it, style = DshType.xxs12, lineHeight = 20.sp, maxLines = 1, color = c.labelSecondary) }
                }
                Canvas(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 6.dp, vertical = inset).semantics {
                    contentDescription = "趋势，${point.label} ${point.display}$unit"
                    progressBarRangeInfo = ProgressBarRangeInfo(focus.toFloat(), 0f..rows.lastIndex.toFloat(), rows.size - 2)
                    setProgress { focus = it.roundToInt().coerceIn(rows.indices); true }
                }.pointerInput(data) { detectTapGestures { focus = (it.x / size.width * rows.lastIndex).roundToInt().coerceIn(rows.indices) } }) {
                    fun pos(i: Int) = Offset(size.width * i / rows.lastIndex, size.height * (1f - scale[i]))
                    for (j in ticks.indices) {
                        val y = size.height * (if (ticks.size == 1) .5f else j.toFloat() / ticks.lastIndex)
                        drawLine(c.borderL2, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                    }
                    val area = Path().apply {
                        moveTo(0f, size.height)
                        for (i in rows.indices) lineTo(pos(i).x, pos(i).y)
                        lineTo(size.width, size.height)
                        close()
                    }
                    drawPath(area, Brush.verticalGradient(listOf(c.info.copy(alpha = .16f), c.info.copy(alpha = .01f))))
                    val marker = pos(focus.coerceIn(rows.indices))
                    drawLine(accent.copy(alpha = .4f), marker, Offset(marker.x, size.height), 1.dp.toPx())
                    drawCircle(accent.copy(alpha = .16f), 10.dp.toPx(), marker)
                    for (i in 1..rows.lastIndex) drawLine(accent, pos(i-1), pos(i), 2.5.dp.toPx(), StrokeCap.Round)
                    for (i in rows.indices) drawCircle(accent, if (i == focus) 5.dp.toPx() else 2.dp.toPx(), pos(i))
                    drawCircle(c.bgBase, 2.dp.toPx(), marker)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(rows.first().label, Modifier.weight(1f, false), style = DshType.xxs12, color = c.labelSecondary)
                Text(rows.last().label, Modifier.weight(1f, false), style = DshType.xxs12, color = c.labelSecondary)
            }
        }
        if (!trend || expanded) rows.forEachIndexed { i, row ->
            val active = i == focus
            Column(Modifier.fillMaxWidth().clip(Radius.md).background(if (active) c.selectedFill else androidx.compose.ui.graphics.Color.Transparent)
                .semantics { selected = active }.clickable { focus = if (active && !trend) -1 else i }
                .heightIn(min = 40.dp).padding(vertical = 3.dp, horizontal = 5.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(row.label, Modifier.weight(1f), style = DshType.s14m, color = if (active) c.selectedInk else c.labelPrimary)
                    Text(row.display + unit, Modifier.widthIn(max = 150.dp), style = DshType.s14m, color = if (active) c.selectedInk else c.labelPrimary)
                }
                if (!trend) Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(c.labelSecondary.copy(alpha = .11f))) {
                    val color = if (data.kind == "progress" && row.number == 100.0) c.success else if (active) accent else accent.copy(alpha = .72f + .28f * scale[i])
                    if (scale[i] > 0) Box(Modifier.fillMaxWidth(scale[i]).fillMaxHeight().background(color, CircleShape))
                }
            }
        }
    }
}
