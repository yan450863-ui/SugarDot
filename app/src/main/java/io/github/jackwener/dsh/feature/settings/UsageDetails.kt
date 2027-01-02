package io.github.jackwener.dsh.feature.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*

private val ink: Color @Composable get() = Dsh.colors.labelPrimary
private val muted: Color @Composable get() = Dsh.colors.labelSecondary
internal fun percent(ratio: Double?) = ratio?.let { decimal(it * 100, 1) + "%" } ?: "—"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UsageDetails(series: List<UsageSeries>, metric: UsageMetric, group: UsageGroup, stamp: String?, index: Int) {
    var ascending by rememberSaveable(metric) { mutableStateOf(metric == UsageMetric.Latency) }
    var limit by remember(series, index, metric) { mutableIntStateOf(15) }
    var byHit by rememberSaveable(metric, group) { mutableStateOf(false) }
    val rows = remember(series, index, metric, ascending, byHit) {
        series.mapNotNull { s -> (if (index < 0) s.total else s.points[index])?.let { s to it } }
            .sortedWith(compareBy<Pair<UsageSeries, UsageNumbers>> { (if (byHit) it.second.hit else it.second.value(metric)) == null }
                .thenBy { ((if (byHit) it.second.hit else it.second.value(metric)) ?: 0.0) * if (ascending) 1 else -1 })
    }
    val base = when {
        byHit -> 1.0
        metric.average -> rows.maxOfOrNull { it.second.value(metric) ?: 0.0 } ?: 0.0
        else -> rows.sumOf { it.second.value(metric) ?: 0.0 }
    }
    val overall = group == UsageGroup.All
    FlowRow(Modifier.fillMaxWidth().padding(start = 4.dp, top = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
        Text("用量明细", Modifier.padding(vertical = 12.dp), color = ink, style = DshType.base16m)
        if (!overall) ServiceChip(if (byHit) stringResource(R.string.usage_cache_hit) else metric.title, compact = true) {
            byHit = !byHit
            ascending = !byHit && metric == UsageMetric.Latency
        }
        if (!overall) Row(Modifier.pressable({ ascending = !ascending }, onClickLabel = "切换排序方式")
            .heightIn(min = 48.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val sortColor = muted
            Canvas(Modifier.size(15.dp)) {
                repeat(3) { i ->
                    val y = size.height * (.25f + .25f * i)
                    drawLine(sortColor, Offset(0f,y), Offset(size.width * (.9f - .26f * if (ascending) 2-i else i), y), 1.5.dp.toPx(), StrokeCap.Round)
                }
            }
            Text(if (ascending) "从低到高" else "从高到低", Modifier.padding(start = 5.dp), color = muted, style = DshType.xs13)
        }
    }
    SettingsCard {
        if (stamp != null) Text(stamp, Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
            color = ink, style = DshType.s14)
        if (rows.isEmpty()) Text("此时段没有请求", Modifier.padding(16.dp), style = DshType.s14, color = muted)
        if (overall) {
            rows.singleOrNull()?.let { UsageFields(it.second, Modifier.padding(14.dp)) }
            return@SettingsCard
        }
        rows.take(limit).forEachIndexed { position, (seriesItem, data) ->
            if (position != 0 || stamp != null) HDivider(Modifier.padding(horizontal = 16.dp))
            key(seriesItem.name, index, group) { UsageEntry(seriesItem, data, metric, base, byHit) }
        }
        if (rows.size > limit) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            ServiceChip("显示更多（剩余 ${rows.size - limit}）") { limit += 15 }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UsageEntry(series: UsageSeries, data: UsageNumbers, metric: UsageMetric, base: Double, byHit: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val value = if (byHit) data.hit else data.value(metric)
    val fraction = if (value != null && base > 0) value / base else null
    Column(Modifier.fillMaxWidth().pressable({ expanded = !expanded },
        onClickLabel = if (expanded) "收起明细" else "展开明细")
        .padding(horizontal = 15.dp, vertical = 14.dp)) {
        UsageEntryHeading(series, if (byHit) percent(data.hit) else data.amount(metric),
            fraction?.toFloat() ?: 0f, expanded, DshType.s14m)
        Column(Modifier.padding(start = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (metric != UsageMetric.Calls) Text("${data.calls} 次请求", style = DshType.xxs12, color = muted)
                    if (metric != UsageMetric.Tokens) Text("${data.amount(UsageMetric.Tokens)} Token", style = DshType.xxs12, color = muted)
                    if (metric != UsageMetric.Cost && data.cost != null) Text(data.amount(UsageMetric.Cost), style = DshType.xxs12, color = muted)
                    if (byHit) Text(data.amount(metric), style = DshType.xxs12, color = muted)
                    else if (metric.average) Text("${if (metric == UsageMetric.Speed) data.decodeN else data.timed} 次计时", style = DshType.xxs12, color = muted)
                    else if (fraction != null) Text(percent(fraction), style = DshType.xxs12, color = muted)
                    if (data.failed > 0) Text("${data.failed} 次失败", style = DshType.xxs12, color = Dsh.colors.error)
                    if (data.unpriced > 0 && metric == UsageMetric.Cost) Text("${data.unpriced} 条未计价", style = DshType.xxs12, color = muted)
                }
                val angle by animateFloatAsState(if (expanded) 90f else 0f, tween(200), label = "明细展开")
                DIcon(R.drawable.dsw_chevron_right_outline, Modifier.rotate(angle), size = 16.dp, tint = muted)
            }
        }
        AnimatedVisibility(expanded) {
            Column {
                HDivider(Modifier.padding(vertical = 12.dp))
                UsageFields(data, Modifier)
            }
        }
    }
}

@Composable
internal fun UsageFields(data: UsageNumbers, modifier: Modifier) {
    val fields = listOf("输入 Token" to compactUsage(data.input), "输出 Token" to compactUsage(data.output), "缓存读取" to compactUsage(data.read),
        "缓存写入" to compactUsage(data.write), "缓存命中率" to percent(data.hit), "预估费用" to data.amount(UsageMetric.Cost),
        "请求" to usageNumber(data.calls), "生成速度" to data.amount(UsageMetric.Speed), "首字耗时" to data.amount(UsageMetric.Latency),
        "流量" to data.amount(UsageMetric.Traffic), "失败 / 取消" to "${data.failed} / ${data.canceled}",
        "成功率" to percent(if (data.calls > 0) 1.0 - (data.failed + data.canceled).toDouble()/data.calls else null))
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = if (maxWidth < (240 * LocalDensity.current.fontScale).dp) 1 else 2
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            fields.chunked(columns).forEachIndexed { index, row ->
                if (index > 0) HDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(15.dp)) {
                row.forEach { (title, text) -> Column(Modifier.weight(1f)) {
                    Text(title, color = muted, style = DshType.xxs12)
                    val ratio = when (title) {
                        "缓存命中率" -> data.hit
                        "成功率" -> if (data.calls > 0) 1.0 - (data.failed + data.canceled).toDouble()/data.calls else null
                        else -> null
                    }
                    val tone = if (title == "成功率") Dsh.colors.positiveInk else Dsh.colors.actionInk
                    Text(text, color = if (ratio != null) tone else ink, style = DshType.base16m)
                    if (ratio != null) ShareBar(ratio.toFloat(), tone, Modifier.fillMaxWidth(2f / 3f).padding(top = 5.dp))
                } }
            } }
            if (data.unpriced > 0) Text("${data.unpriced} 条记录未计入预估费用", style = DshType.xxs12, color = muted)
            if (data.partial) Text(stringResource(R.string.magpie_usage_partial), style = DshType.xxs12, color = muted)
        }
    }
}
