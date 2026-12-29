package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import kotlin.math.roundToInt

@Composable
internal fun TapChart(title: String, text: () -> String, content: @Composable () -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().clickable { open = true }) { content() }
    if (open) ChartDetail(title, text, { open = false }, content)
}

@Composable
internal fun ChartDetail(title: String, text: () -> String, dismiss: () -> Unit, content: @Composable () -> Unit) {
    val context = LocalContext.current
    var raw by rememberSaveable(title) { mutableStateOf(false) }
    var exportError by remember { mutableStateOf(false) }
    val save = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) exportError = runCatching {
            requireNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(text()) }
        }.isFailure
    }
    Dialog(dismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Dsh.colors.bgBase).safeDrawingPadding().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title.ifBlank { "图表详情" }, Modifier.weight(1f), color = Dsh.colors.labelPrimary, style = DshType.base16m,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                TextButton({ raw = !raw }) { Text(if (raw) "图表" else "数据") }
                TextButton({ save.launch("SugarDot.txt") }) { Text("导出") }
                IconBtn(R.drawable.dsw_copy_outline, { copyText(context, text()) }, contentDescription = "复制图表数据")
                IconBtn(R.drawable.dsw_close_outline, dismiss, contentDescription = "关闭图表")
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                if (exportError) Text("导出失败，请重新选择保存位置", color = Dsh.colors.labelSecondary)
                if (raw) androidx.compose.foundation.text.selection.SelectionContainer { Text(text(), color = Dsh.colors.labelPrimary) }
                else content()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TrendComparison(data: ReplyPart.Trends) {
    val c = Dsh.colors
    val colors = listOf(c.selectionAccent, if (c.isDark) Color(0xff65deb1) else Color(0xff008568),
        if (c.isDark) Color(0xffffb26b) else Color(0xffc25710), Color(0xffaa69d4), Color(0xffda5074))
    var mask by rememberSaveable(data) { mutableIntStateOf((1 shl data.series.size) - 1) }
    var index by rememberSaveable(data) { mutableIntStateOf(data.labels.lastIndex) }
    var enlarged by rememberSaveable(data) { mutableStateOf(false) }
    val visible = data.series.indices.filter { mask and (1 shl it) != 0 }
    val values = remember(data) { data.series.map { line -> line.values.map(String::toDouble) } }
    val low = visible.minOf { values[it].min() }
    val high = visible.maxOf { values[it].max() }
    val ticks = remember(low, high) { trendTicks(listOf(Datum("", low, ""), Datum("", high, ""))) }
    @Composable fun plot(full: Boolean) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(data.labels[index], Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                data.series.forEachIndexed { i, line ->
                    val enabled = i in visible
                    val color = if (enabled) colors[i] else c.labelTertiary
                    Row(Modifier.heightIn(min = 48.dp).choiceTile(enabled, Radius.md,
                        enabled = !enabled || visible.size > 1, idle = color.copy(alpha = if (enabled) .08f else .04f), role = Role.Checkbox) {
                        mask = mask xor (1 shl i)
                    }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                        Text(line.label + if (enabled) "  ${line.values[index]}${data.unit}" else "", style = DshType.xs13m,
                            color = if (enabled) c.labelPrimary else c.labelTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(if (full) 200.dp else 112.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.fillMaxHeight().widthIn(max = 85.dp), verticalArrangement = if (ticks.size == 1) Arrangement.Center else Arrangement.SpaceBetween) {
                    ticks.forEach { Text(it, style = DshType.xxs12, color = c.labelSecondary, maxLines = 1) }
                }
                Canvas(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 5.dp, vertical = 10.dp)
                    .semantics {
                        contentDescription = data.labels[index] + visible.joinToString { " ${data.series[it].label} ${data.series[it].values[index]}${data.unit}" }
                        progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..data.labels.lastIndex.toFloat(), data.labels.size - 2)
                        setProgress { index = it.roundToInt().coerceIn(data.labels.indices); true }
                    }.pointerInput(data, full) { detectTapGestures {
                        index = (it.x / size.width.coerceAtLeast(1) * data.labels.lastIndex).roundToInt().coerceIn(data.labels.indices)
                        if (!full) enlarged = true
                    } }) {
                    fun x(i: Int) = size.width * i / data.labels.lastIndex
                    fun point(i: Int, value: Double) = Offset(x(i), if (low == high) size.height / 2 else size.height * ((high - value) / (high - low)).toFloat())
                    for (j in ticks.indices) {
                        val y = if (ticks.size == 1) size.height / 2 else size.height * j / ticks.lastIndex
                        drawLine(c.borderL2, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                    }
                    drawLine(c.labelTertiary, Offset(x(index), 0f), Offset(x(index), size.height), 1.dp.toPx())
                    for (i in visible) {
                        val points = values[i].mapIndexed(::point)
                        points.zipWithNext { a, b -> drawLine(colors[i], a, b, 2.5.dp.toPx(), StrokeCap.Round) }
                        drawCircle(c.bgBase, 4.dp.toPx(), points[index])
                        drawCircle(colors[i], 4.dp.toPx(), points[index], style = Stroke(2.dp.toPx()))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (label in listOf(data.labels.first(), data.labels.last())) Text(label, Modifier.weight(1f, false),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = DshType.xxs12, color = c.labelSecondary)
            }
            if (full) {
                val records = remember(data, mask) { TableData(listOf("时间") + visible.map { data.series[it].label },
                    data.labels.mapIndexed { i, label -> listOf(label) + visible.map { data.series[it].values[i] } }) }
                InteractiveTable(records) { row, col, _ ->
                    Text(if (row == 0) records.headings[col] else records.rows[row - 1][col], style = DshType.s14, color = c.labelPrimary)
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(data.title.ifBlank { "趋势对比" }, Modifier.weight(1f), style = DshType.base16m, color = c.labelPrimary)
            if (enlarged) ChartDetail(data.title, data::readableText, { enlarged = false }) { plot(true) }
        }
        plot(false)
    }
}
