package io.github.jackwener.dsh.feature.settings

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.feature.conversation.rememberHomeMotion

private typealias UsageRow = Pair<UsageSeries, UsageNumbers>

@Composable
internal fun UsageRankPage(
    report: UsageReport?, range: UsageRange, hour: Int, scroll: ScrollState,
    changePeriod: (UsagePeriod) -> Unit, uploadBytes: (UsageNumbers) -> Double? = { null },
    beforeChart: @Composable () -> Unit = {},
) {
    var metric by rememberSaveable { mutableStateOf(UsageMetric.Tokens) }
    var group by rememberSaveable { mutableStateOf(UsageGroup.All) }
    var lines by rememberSaveable { mutableStateOf(false) }
    var selected by remember(report, metric) { mutableIntStateOf(-1) }
    LaunchedEffect(report, metric) { scroll.scrollTo(0) }
    Column(Modifier.fillMaxSize().pointerInput(report, metric) {
        awaitEachGesture {
            awaitFirstDown()
            if (waitForUpOrCancellation() != null) selected = -1
        }
    }) {
        UsageTabs(UsagePeriod.entries.map { it.title }, range.period.ordinal) { changePeriod(UsagePeriod.entries[it]) }
        UsageTabs(UsageMetric.entries.map { it.title }, metric.ordinal,
            weights = listOf(1.24f, 1f, 1f, 1f, 1.65f, 1f), tabs = true) { metric = UsageMetric.entries[it] }
        Column(Modifier.verticalScroll(scroll).padding(top = 12.dp, bottom = 28.dp)) {
            beforeChart()
            if (report != null) key(range) {
                val last = range.lastSelectable(hour, report.buckets.size)
                val stamp = when (range.period) {
                    UsagePeriod.Week -> range.label.substringAfter("年")
                    UsagePeriod.All -> {
                        val first = report.buckets.first().label
                        val end = report.buckets.last().label
                        if (first == end) first else "$first – $end"
                    }
                    else -> range.label
                }
                UsageRankCard(report, range.period, stamp, last, metric, group, lines, selected, { selected = it },
                    uploadBytes, { group = it }, { lines = it })
            }
        }
    }
}

@Composable
private fun UsageRankCard(
    report: UsageReport, period: UsagePeriod, stamp: String, last: Int,
    metric: UsageMetric, group: UsageGroup, lines: Boolean,
    selected: Int, select: (Int) -> Unit, uploadBytes: (UsageNumbers) -> Double?,
    changeGroup: (UsageGroup) -> Unit, changeLines: (Boolean) -> Unit,
) {
    val colors = LocalDshColors.current
    val series = remember(report, group) { report.split(group) }
    val rows = remember(series, selected, metric) {
        if (selected < 0) emptyList() else series.mapNotNull { s -> s.points[selected]?.let { s to it } }
            .sortedBy { (_, d) -> d.value(metric)?.let { if (metric == UsageMetric.Latency) it else -it } ?: Double.MAX_VALUE }
    }
    val data = if (selected < 0) report.total else rows.fold(UsageNumbers()) { sum, row -> sum + row.second }
    val spacing = when (period) {
        UsagePeriod.Month -> 38.dp
        UsagePeriod.All -> 44.dp
        else -> 0.dp
    }
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val headerHeight = (104 * scale + 14).dp
            Box(Modifier.fillMaxWidth().height(headerHeight).padding(top = 10.dp)) {
                androidx.compose.animation.AnimatedVisibility(selected < 0, enter = fadeIn(tween(160)), exit = fadeOut(tween(120))) {
                    Box(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(end = 100.dp)) {
                            Text(metric.heading, style = DshType.xxs12, color = colors.labelSecondary)
                            Text(report.total.amount(metric), fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-1).sp, lineHeight = 42.sp, maxLines = 1,
                                autoSize = TextAutoSize.StepBased(18.sp, 32.sp))
                            Text(stamp, fontSize = 13.sp, lineHeight = 21.sp, color = colors.labelSecondary,
                                autoSize = TextAutoSize.StepBased(9.sp, 13.sp), maxLines = 1)
                        }
                        Box(Modifier.align(Alignment.TopEnd)) { ChartChoice(lines, changeLines) }
                    }
                }
            }
            if (series.isEmpty()) Box(Modifier.fillMaxWidth().height(210.dp), contentAlignment = Alignment.Center) {
                Text("暂无请求", color = colors.labelSecondary, fontSize = 14.sp)
            } else UsagePlot(report.buckets, series, metric, lines, selected, last, motion = rememberHomeMotion(),
                spacing = spacing, annotation = {
                    Box(Modifier.heightIn(min = headerHeight - 14.dp), contentAlignment = Alignment.Center) {
                        UsageRanking(report.buckets[selected].label, rows, data, metric, group)
                    }
                }, select = select)
            if (series.isNotEmpty()) {
                val axis = when (metric) {
                    UsageMetric.Tokens -> "Token 用量"
                    UsageMetric.Cost -> "费用（元）"
                    UsageMetric.Calls -> "请求次数"
                    UsageMetric.Speed -> "速度（t/s）"
                    UsageMetric.Latency -> "首字耗时（秒）"
                    UsageMetric.Traffic -> "流量"
                }
                Text("时间 / $axis", Modifier.align(Alignment.End).padding(top = 10.dp, bottom = 5.dp),
                    style = DshType.xxxs11, color = colors.labelSecondary)
            }
            HDivider()
            UsageStats(data, metric, uploadBytes(data))
            UsageGroups(group, changeGroup)
            Spacer(Modifier.height(8.dp))
        }
    }
    UsageDetails(series, metric, group, report.buckets.getOrNull(selected)?.label, selected)
}

@Composable
private fun UsageStats(data: UsageNumbers, metric: UsageMetric, upload: Double?) {
    val calls = usageNumber(data.calls)
    val success = data.calls - data.failed - data.canceled
    val fields = when (metric) {
        UsageMetric.Tokens -> listOf("输入" to compactUsage(data.input),
            "输出" to compactUsage(data.output),
            "命中率" to percent(data.hit))
        UsageMetric.Cost -> listOf("请求" to calls,
            "每千次" to usageAmount(metric, data.cost?.takeIf { data.calls > 0 }?.let { it * 1000 / data.calls }),
            "Token" to data.amount(UsageMetric.Tokens))
        UsageMetric.Calls -> listOf("成功" to usageNumber(success), "失败" to usageNumber(data.failed),
            "成功率" to percent(if (data.calls > 0) success.toDouble() / data.calls else null))
        UsageMetric.Speed, UsageMetric.Latency -> {
            val other = if (metric == UsageMetric.Speed) UsageMetric.Latency else UsageMetric.Speed
            listOf("请求" to calls, "输出" to compactUsage(data.output), other.title to data.amount(other))
        }
        UsageMetric.Traffic -> listOf("请求" to calls, "上传" to usageAmount(metric, upload),
            "下载" to usageAmount(metric, upload?.let { data.bytes - it }))
    }

    val colors = LocalDshColors.current
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        fields.forEachIndexed { i, (name, amount) ->
            if (i > 0) VerticalDivider(Modifier.height(29.dp), color = colors.labelSecondary.copy(.12f))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(name, fontSize = 13.sp, lineHeight = 20.sp, color = colors.labelSecondary, maxLines = 1)
                Text(amount, fontWeight = FontWeight.SemiBold,
                    lineHeight = 23.sp, maxLines = 1, autoSize = TextAutoSize.StepBased(10.sp, 16.sp))
            }
        }
    }
}

@Composable
private fun UsageRanking(label: String, rows: List<UsageRow>, data: UsageNumbers, metric: UsageMetric, group: UsageGroup) {
    val colors = LocalDshColors.current
    val ranked = rows.mapNotNull { (item, numbers) -> numbers.value(metric)?.let { item to it } }.take(3)
    val wide = group != UsageGroup.All && ranked.isNotEmpty()
    val width = if (wide) 298.dp else 172.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    Surface(Modifier.width(width).semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(12.dp), color = colors.selectionAccent.copy(alpha = if (colors.isDark) .16f else .09f),
        contentColor = colors.labelPrimary) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, Modifier.weight(1f), lineHeight = 18.sp, color = colors.labelSecondary,
                    autoSize = TextAutoSize.StepBased(10.sp, 12.sp), maxLines = 1)
                Text(if (rows.isEmpty()) "暂无请求" else data.amount(metric),
                    fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp)
            }
            if (wide) {
                HorizontalDivider(Modifier.padding(vertical = 4.dp), color = colors.labelSecondary.copy(.14f))
                ranked.forEachIndexed { rank, (item, value) ->
                    Row(Modifier.heightIn(min = 20.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text((rank + 1).toString(), color = colors.labelSecondary, fontSize = 12.sp, lineHeight = 18.sp)
                        Box(Modifier.size(8.dp).background(usageColor(item.index), RoundedCornerShape(3.dp)))
                        val paired = group == UsageGroup.Pairing
                        Text(if (paired) item.name.substringBeforeLast(" · ") else item.name,
                            Modifier.weight(1f), fontSize = 12.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (paired) Text(item.name.substringAfterLast(" · "), Modifier.widthIn(max = 72.dp),
                            color = colors.labelSecondary, fontSize = 11.sp, lineHeight = 18.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(usageAmount(metric, value), fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}
