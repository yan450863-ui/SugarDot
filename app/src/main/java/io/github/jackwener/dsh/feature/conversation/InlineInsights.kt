package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.core.designsystem.*
import java.math.BigDecimal
import java.math.RoundingMode

internal data class Change(val absolute: String, val relative: String?, val improved: Boolean?)

internal fun change(before: String, after: String, unit: String, better: String?): Change {
    val base = before.toBigDecimal()
    val diff = after.toBigDecimal() - base
    if (diff.signum() == 0) return Change("不变", null, null)
    fun signed(n: BigDecimal) = (if (n.signum() > 0) "+" else "") + n.stripTrailingZeros().toPlainString()
    val relative = if (base.signum() <= 0 || unit == "%") null else {
        val percent = diff.movePointRight(2).divide(base, 2, RoundingMode.HALF_UP)
        if (percent.signum() == 0) null else signed(percent) + "%"
    }
    val improved = when (better) {
        "lower" -> diff.signum() < 0
        "higher" -> diff.signum() > 0
        else -> null
    }
    return Change(signed(diff) + if (unit == "%") " 个百分点" else unitSuffix(unit), relative, improved)
}

private fun unitSuffix(unit: String) = if (unit.isEmpty() || unit == "%" || unit.startsWith("°")) unit else " $unit"

@Composable
private fun ChangeLabel(delta: Change, relative: Boolean) {
    val c = Dsh.colors
    val ink = when (delta.improved) {
        true -> if (c.isDark) Color(0xFF76E7BD) else Color(0xFF006749)
        false -> if (c.isDark) Color(0xFFFFAB9D) else Color(0xFFAE3223)
        null -> c.selectedInk
    }
    Text(if (relative) delta.relative ?: delta.absolute else delta.absolute,
        Modifier.clip(Radius.sm).background(ink.copy(alpha = .09f)).padding(horizontal = 6.dp, vertical = 2.dp),
        style = DshType.xs13m, color = ink)
}

@Composable
private fun Sparkline(values: List<Double>, modifier: Modifier) {
    val ink = Dsh.colors.selectionAccent
    val low = values.min()
    val range = values.max() - low
    Canvas(modifier.height(24.dp).padding(3.dp).semantics {
        contentDescription = "趋势 " + values.joinToString("、")
    }) {
        fun point(i: Int) = Offset(size.width * i / values.lastIndex,
            size.height * if (range == 0.0) .5f else 1f - ((values[i] - low) / range).toFloat())
        for (i in 1..values.lastIndex) drawLine(ink, point(i - 1), point(i), 1.6.dp.toPx(), StrokeCap.Round)
        drawCircle(ink, 2.5.dp.toPx(), point(values.lastIndex))
    }
}

@Composable
internal fun InlineInsights(data: ReplyPart.Data) {
    val c = Dsh.colors
    val changes = data.kind == "changes"
    val deltas = remember(data) { data.rows.map { row ->
        row.previous?.let { change(it, row.display, row.unit ?: data.unit, row.direction) }
    } }
    var relative by rememberSaveable(data) { mutableStateOf(true) }
    var detail by rememberSaveable(data) { mutableIntStateOf(-1) }
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.bgModule).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        val switchable = changes && deltas.any { it?.relative != null }
        if (data.title.isNotBlank() || switchable) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(data.title, Modifier.weight(1f), style = DshType.base16m, color = c.labelPrimary)
                if (switchable) {
                    Text(if (relative) "查看差值" else "查看变化率", Modifier.clip(Radius.sm).clickable { relative = !relative }
                        .padding(vertical = 7.dp, horizontal = 4.dp), style = DshType.xs13m, color = c.selectionAccent)
                }
            }
        }
        if (changes) {
            data.rows.forEachIndexed { i, row ->
                if (i > 0) HDivider()
                val suffix = unitSuffix(row.unit ?: data.unit)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(row.label, style = DshType.xs13, color = c.labelSecondary)
                        Text("${row.previous}$suffix  →  ${row.display}$suffix", style = DshType.base16m, color = c.labelPrimary)
                    }
                    Box(Modifier.widthIn(max = 120.dp)) { deltas[i]?.let { ChangeLabel(it, relative) } }
                }
            }
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val count = if (maxWidth >= 244.dp * LocalDensity.current.fontScale && data.rows.size > 1) 2 else 1
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    data.rows.indices.chunked(count).forEachIndexed { line, group ->
                        if (line > 0) HDivider()
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            group.forEach { i ->
                                val item = data.rows[i]
                                val suffix = unitSuffix(item.unit ?: data.unit)
                                val open = i == detail
                                Column(Modifier.weight(1f).clip(Radius.sm)
                                    .then(if (open) Modifier.background(c.selectedFill) else Modifier)
                                    .clickable(enabled = item.previous != null || item.history.isNotEmpty(), onClickLabel = "查看指标明细") {
                                        detail = if (open) -1 else i
                                    }.padding(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(item.label, style = DshType.xs13, color = c.labelSecondary)
                                    Text(item.display + suffix, style = DshType.l20.copy(fontSize = 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold), color = c.labelPrimary)
                                    if (item.previous != null || item.history.isNotEmpty()) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            deltas[i]?.let { ChangeLabel(it, true) }
                                            if (item.history.isNotEmpty()) Sparkline(item.history, Modifier.weight(1f))
                                        }
                                    }
                                    item.status?.let { Text(it, style = DshType.xxs12m, color = c.labelSecondary) }
                                }
                            }
                        }
                    }
                }
            }
            data.rows.getOrNull(detail)?.let { item ->
                HDivider()
                val previous = item.previous
                if (previous != null) Text("${item.label} · 上期 $previous${unitSuffix(item.unit ?: data.unit)}，变化 ${deltas[detail]?.absolute}",
                    style = DshType.xs13, color = c.labelPrimary)
                if (item.history.isNotEmpty()) Text(item.history.joinToString(" → ") { it.toBigDecimal().stripTrailingZeros().toPlainString() },
                    style = DshType.xs13, color = c.selectedInk)
            }
        }
    }
}

@Composable
internal fun InlineMatrix(matrix: ReplyPart.Matrix, showTitle: Boolean) {
    val c = Dsh.colors
    var onlyChanges by rememberSaveable(matrix) { mutableStateOf(false) }
    var selectedColumn by rememberSaveable(matrix) { mutableIntStateOf(-1) }
    var selectedRow by rememberSaveable(matrix) { mutableIntStateOf(-1) }
    val rows = if (onlyChanges) matrix.rows.filter { it.different } else matrix.rows
    val columns = matrix.columns
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (showTitle && matrix.title.isNotEmpty()) Text(matrix.title, Modifier.weight(1f), style = DshType.base16m, color = c.labelPrimary)
            else Spacer(Modifier.weight(1f))
            Text("仅看差异", Modifier.clip(CircleShape).background(if (onlyChanges) c.selectionAccent else c.bgModule)
                .toggleable(value = onlyChanges, role = Role.Switch) { onlyChanges = it; selectedRow = -1 }
                .padding(horizontal = 12.dp, vertical = 8.dp), style = DshType.xs13m,
                color = if (onlyChanges) c.onSelectionAccent else c.selectedInk)
        }
        if (rows.isEmpty()) Text("各项相同", Modifier.padding(vertical = 14.dp), style = DshType.s14, color = c.labelSecondary)
        else TableGrid(rows.size + 1, columns.size + 1) { r, col ->
            val row = rows.getOrNull(r - 1)
            val value = when {
                r == 0 -> columns.getOrNull(col - 1) ?: "指标"
                col == 0 -> row!!.label
                else -> row!!.values[col - 1]
            }
            val best = row != null && col - 1 in row.best
            val active = col == selectedColumn
            val focused = r == selectedRow
            val shade = when {
                active && r == 0 -> c.selectionAccent
                active || focused -> c.selectedFill
                else -> Color.Transparent
            }
            val ink = when {
                active && r == 0 -> c.onSelectionAccent
                best || active || focused -> c.selectedInk
                col == 0 && r != 0 -> c.labelSecondary
                else -> c.labelPrimary
            }
            Box(Modifier.fillMaxSize().background(shade).clickable {
                if (r == 0) selectedColumn = if (active || col == 0) -1 else col
                else selectedRow = if (focused) -1 else r
            }.padding(horizontal = 7.dp, vertical = 6.dp), contentAlignment = if (col == 0) Alignment.CenterStart else Alignment.CenterEnd) {
                Text(value, style = DshType.s14.copy(fontWeight = if (best || r == 0) FontWeight.SemiBold else FontWeight.Normal),
                    color = ink, textAlign = if (col == 0) TextAlign.Start else TextAlign.End,
                    modifier = if (best) Modifier.clip(Radius.sm).background(c.selectedFill).padding(horizontal = 5.dp)
                        .semantics { stateDescription = "较优" } else Modifier)
            }
        }
        if (rows.any { it.best.isNotEmpty() }) Text("蓝色粗体表示该项较优", style = DshType.xxs12, color = c.labelSecondary,
            modifier = Modifier.padding(top = 5.dp))
    }
}
