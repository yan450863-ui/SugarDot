package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ShareBar(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(3.dp)
    Box(modifier.fillMaxWidth().height(6.dp).clip(shape).background(Dsh.colors.bgLayer3)) {
        Spacer(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(color, shape))
    }
}

private val ink: Color @Composable get() = Dsh.colors.labelPrimary
private val muted: Color @Composable get() = Dsh.colors.labelSecondary
private val palette = listOf(Color(0xff3869eb),Color(0xff009d96),Color(0xff8758df),Color(0xffed9032),Color(0xffdf517c),Color(0xff4986a9))
internal fun usageColor(index: Int) = palette.getOrNull(index) ?: Color.hsl((index * 137.5f) % 360f, .62f, .46f)
private fun number(value: Long?) = value?.let { String.format(Locale.US, "%,d", it) } ?: "—"
internal fun decimal(value: Double, places: Int = 2): String = String.format(Locale.US, "%.${places}f", value).trimEnd('0').trimEnd('.')
internal fun compactUsage(value: Double) = when {
    value >= 1e9 -> decimal(value / 1e9) + "B"
    value >= 1e6 -> decimal(value / 1e6) + "M"
    value >= 1e3 -> decimal(value / 1e3, 1) + "K"
    else -> decimal(value, 3)
}
private fun percent(ratio: Double?) = ratio?.let { decimal(it * 100, 1) + "%" } ?: "—"
internal fun usageAmount(metric: UsageMetric, value: Double?): String {
    if (value == null) return "—"
    return when (metric) {
        UsageMetric.Tokens -> compactUsage(value)
        UsageMetric.Cost -> if (value > 0 && value < .001) "<¥0.001" else "¥" + String.format(Locale.US, if (value < 1) "%.3f" else "%.2f", value)
        UsageMetric.Calls -> number(value.toLong()) + " 次"
        UsageMetric.Speed -> decimal(value, 1) + " t/s"
        UsageMetric.Latency -> decimal(value, 3) + " 秒"
        UsageMetric.Traffic -> when {
            value >= 1e9 -> decimal(value / 1e9) + " GB"
            value >= 1e6 -> decimal(value / 1e6) + " MB"
            value >= 1e3 -> decimal(value / 1e3) + " KB"
            else -> "${value.toLong()} B"
        }
    }
}
private fun UsageNumbers.amount(metric: UsageMetric) = usageAmount(metric, value(metric))

@Composable
internal fun UsageHelp(vm: MagpieSettingsViewModel = hiltViewModel()) {
    SettingsHelp("统计说明") {
        val state by vm.usageState.collectAsStateWithLifecycle()
        val report = state.report
        Text("按手机本地时间汇总本机网关记录，周一为每周首日。点击图表查看时段，再次点击恢复整个周期。", style = DshType.s14)
        Text("Token 包含输入和输出，缓存读取与写入计入输入。命中率仅统计有缓存数据的请求。失败和取消分开统计，转交重试不重复计数。", style = DshType.s14)
        Text("生成速度按可计时的输出量与生成时长计算。首字耗时取有计时的成功请求平均值。流量包含上传和下载。缺失的指标显示为 —。", style = DshType.s14)
        val rate = report?.let { "${if (it.fallback) "参考" else "缓存"}汇率为 1 美元兑 ${decimal(it.rate, 4)} 元。" }.orEmpty()
        Text("费用仅汇总有价格的用量，按模型价格折算成人民币。$rate 实际扣费以供应商账单为准。", style = DshType.s14)
    }
}

@Composable
internal fun MagpieUsageSection(vm: MagpieSettingsViewModel = hiltViewModel()) {
    val state by vm.usageState.collectAsStateWithLifecycle()
    var period by rememberSaveable { mutableStateOf(UsagePeriod.Day) }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    var metric by rememberSaveable { mutableStateOf(UsageMetric.Tokens) }
    var group by rememberSaveable { mutableStateOf(UsageGroup.All) }
    var lines by rememberSaveable { mutableStateOf(false) }
    val feedback = rememberFeedback()
    var resumed by remember { mutableIntStateOf(0) }
    val range = remember(period, offset, resumed) {
        val zone = ZoneId.systemDefault()
        UsageRange(period, offset, LocalDate.now(zone), zone)
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(vm) { resumed++; onPauseOrDispose { } }
    LaunchedEffect(range, resumed) { if (resumed > 0) vm.refreshUsage(range) }
    val refreshFailed = stringResource(R.string.settings_usage_failed)
    fun refresh() = vm.refreshUsage(range) { feedback.show(refreshFailed, error = true) }
    val report = state.report?.takeIf { state.range == range }
    UsageTabs(UsagePeriod.entries.map { it.title }, period.ordinal) { period = UsagePeriod.entries[it]; offset = 0 }
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            if (period != UsagePeriod.All) IconBtn(R.drawable.dsw_chevron_left_outline, { offset-- },
                contentDescription = "上一周期", enabled = (range.since ?: 0) > 2678400)
            Text(range.label, Modifier.weight(1f, fill = false), style = DshType.xs13m, color = ink,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (period != UsagePeriod.All) IconBtn(R.drawable.dsw_chevron_right_outline, { offset++ },
                contentDescription = "下一周期", enabled = offset < 0)
        }
        IconBtn(R.drawable.dsw_refresh_outline, ::refresh, contentDescription = stringResource(R.string.w_refresh), iconSize = 17.dp, size = 48.dp,
            enabled = report != null)
    }
    if (period == UsagePeriod.Month && offset == 0) {
        val context = androidx.compose.ui.platform.LocalContext.current
        val prefs = remember(context) { context.getSharedPreferences("usage_budget", 0) }
        var limit by remember { mutableStateOf(prefs.getString("monthly", "").orEmpty()) }
        var editing by rememberSaveable { mutableStateOf(false) }
        val amount = limit.toDoubleOrNull()
        val spent = report?.total?.cost
        val remaining = if (amount != null && spent != null) amount - spent else null
        val saved = stringResource(R.string.saved)
        val scope = rememberCoroutineScope()
        val exceeded = remaining != null && remaining <= 0
        SettingsRow(
            title = when {
                exceeded -> "已达预算 · 已计价费用 ${usageAmount(UsageMetric.Cost, spent)}"
                remaining != null -> "预算剩余 ${usageAmount(UsageMetric.Cost, remaining)}"
                amount != null -> "月预算 ¥$limit"
                else -> "设置月预算提醒"
            },
            description = when {
                remaining != null -> "月预算 ¥$limit · 仅统计已计价费用"
                amount != null && report != null -> "暂无已计价费用"
                else -> null
            },
            onClick = { editing = true }, divider = false,
            titleColor = if (exceeded) Dsh.colors.error else ink,
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, tint = muted) },
        )
        if (editing) {
            var draft by rememberSaveable { mutableStateOf(limit) }
            var saving by remember { mutableStateOf(false) }
            var failed by remember { mutableStateOf(false) }
            val valid = draft.isBlank() || draft.toDoubleOrNull()?.let { it.isFinite() && it > 0 } == true
            DDialog({ if (!saving) editing = false }, "月预算提醒", buttons = {
                val dialogFeedback = rememberFeedback()
                DButton(stringResource(R.string.cancel), { editing = false }, variant = BtnVariant.Ghost, enabled = !saving)
                DButton(stringResource(R.string.save), {
                    val value = draft.trim()
                    val request = feedback.begin()
                    saving = true
                    failed = false
                    scope.launch {
                        if (withContext(Dispatchers.IO) { prefs.edit().putString("monthly", value).commit() }) {
                            limit = value
                            editing = false
                            feedback.show(saved, request = request)
                        } else {
                            failed = true
                            dialogFeedback.show(context.getString(R.string.sugar_settings_save_failed), error = true)
                        }
                        saving = false
                    }
                }, enabled = valid && !saving && draft.trim() != limit)
            }) {
                androidx.compose.material3.OutlinedTextField(draft, { draft = it.take(14); failed = false },
                    Modifier.fillMaxWidth(), enabled = !saving, singleLine = true, isError = !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), label = { Text("金额（元）") })
                when {
                    failed -> Text(stringResource(R.string.sugar_settings_save_failed), color = Dsh.colors.error, style = DshType.xs13)
                    !valid -> Text("请输入大于零的金额", color = Dsh.colors.error, style = DshType.xs13)
                    else -> Text("留空关闭提醒。达到预算不会中断对话。", style = DshType.xs13)
                }
            }
        }
    }
    when {
        state.range == range && state.error != null -> SettingsCard {
            SettingsRow(stringResource(checkNotNull(state.error)), divider = false, titleColor = Dsh.colors.error,
                trailing = { DButton(stringResource(R.string.retry), ::refresh, size = BtnSize.Sm) })
        }
        report == null -> Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(24.dp), color = Dsh.colors.selectionAccent, strokeWidth = 2.dp)
        }
        report.points.isEmpty() -> SettingsCard { SettingsRow(stringResource(R.string.usage_none), divider = false) }
        else -> {
            val series by key(report, group) {
                produceState<List<UsageSeries>?>(null) {
                    value = withContext(Dispatchers.Default) { report.split(group) }
                }
            }
            var selected by rememberSaveable(range, group, metric) { mutableIntStateOf(-1) }
            val last = range.lastSelectable(java.time.LocalTime.now(range.zone).hour, report.buckets.size)
            val index = selected.takeIf { it in 0..last } ?: -1
            val stamp = report.buckets.getOrNull(index)?.label?.takeIf { series != null }
            val summary = remember(series, index, report) {
                if (stamp == null) report.total else series?.fold(UsageNumbers()) { sum, item ->
                    item.points[index]?.let { sum + it } ?: sum
                } ?: report.total
            }
            SettingsCard {
                Column(Modifier.padding(14.dp)) {
                    UsageOverview(summary, metric, lines, stamp = stamp) { lines = it }
                    Spacer(Modifier.height(13.dp))
                    UsageTabs(UsageMetric.entries.map { it.title }, metric.ordinal,
                        weights = listOf(1.24f, 1f, 1f, 1f, 1.65f, 1f)) { metric = UsageMetric.entries[it] }
                    Spacer(Modifier.height(10.dp))
                    val active = series
                    if (active != null) UsageChart(report.buckets, active, metric, lines, index, last) { selected = it }
                    else Spacer(Modifier.height(188.dp))
                    HDivider(Modifier.padding(vertical = 10.dp))
                    UsageTabs(UsageGroup.entries.map { it.title }, group.ordinal,
                        weights = listOf(1f, 1f, 2.1f, 1.3f, 1f)) { group = UsageGroup.entries[it] }
                }
            }
            series?.let { UsageDetails(it, metric, group, stamp, index) { selected = -1 } }
        }
    }
}

@Composable
internal fun UsageTabs(labels: List<String>, selected: Int, weights: List<Float> = List(labels.size) { 1f }, choose: (Int) -> Unit) {
    val minWidth = (weights.sum() * maxOf(48f, 38f * LocalDensity.current.fontScale)).dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val strip = if (minWidth > maxWidth) Modifier.horizontalScroll(rememberScrollState()).width(minWidth) else Modifier.fillMaxWidth()
        ChoiceStrip(labels, selected, strip, compact = true, weights = weights,
            motion = io.github.jackwener.dsh.feature.conversation.rememberHomeMotion(), onSelect = choose)
    }
}

@Composable
internal fun UsageOverview(total: UsageNumbers, metric: UsageMetric, lines: Boolean, stamp: String? = null, onLines: (Boolean) -> Unit) {
    val main = if (metric == UsageMetric.Tokens) number(total.tokens) else total.amount(metric)
    val heading = listOfNotNull(stamp, metric.heading).joinToString(" · ")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 96.dp + ((main.length * 16).coerceAtLeast(140) * LocalDensity.current.fontScale).dp
        val amount: @Composable () -> Unit = {
            Text(main, fontSize = (if (main.length > 10) 24 else 31).sp, lineHeight = 39.sp, color = ink,
                fontWeight = FontWeight.SemiBold, letterSpacing = (-.8).sp)
        }
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(heading, style = DshType.xs13, color = muted)
                    if (!stacked) amount()
                }
                ChartChoice(lines, onLines)
            }
            if (stacked) amount()
        }
    }
    val summary = when (metric) {
        UsageMetric.Tokens -> "输入 ${total.input?.let { compactUsage(it.toDouble()) } ?: "—"} · 输出 ${total.output?.let { compactUsage(it.toDouble()) } ?: "—"} · 命中率 ${percent(total.hit)}"
        UsageMetric.Cost -> "${total.amount(UsageMetric.Calls)}请求" + if (total.unpriced > 0) " · ${total.unpriced} 条未计价" else ""
        UsageMetric.Calls -> "成功 ${total.calls - total.failed - total.canceled} · 失败 ${total.failed} · 取消 ${total.canceled}"
        UsageMetric.Speed -> "${total.decodeN} 次测速 · 首字 ${total.amount(UsageMetric.Latency)}"
        UsageMetric.Latency -> "${total.timed} 次计时 · 速度 ${total.amount(UsageMetric.Speed)}"
        UsageMetric.Traffic -> "${total.amount(UsageMetric.Calls)}请求 · 包含上传和下载"
    }
    Text(summary, color = muted, style = DshType.xs13)
    if (total.partial && metric == UsageMetric.Tokens) Text(stringResource(R.string.magpie_usage_partial), style = DshType.xxs12, color = muted)
}
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UsageDetails(series: List<UsageSeries>, metric: UsageMetric, group: UsageGroup, stamp: String?, index: Int, clear: () -> Unit) {
    var ascending by rememberSaveable(metric) { mutableStateOf(metric == UsageMetric.Latency) }
    var limit by remember(series, index, metric) { mutableIntStateOf(15) }
    var byHit by rememberSaveable(metric, group) { mutableStateOf(false) }
    val rows = remember(series, index, metric, ascending, byHit) {
        series.mapNotNull { s -> (if (index < 0) s.total else s.points[index])?.let { s to it } }
            .sortedWith(compareBy<Pair<UsageSeries, UsageNumbers>> { (if (byHit) it.second.hit else it.second.value(metric)) == null }
                .thenBy { ((if (byHit) it.second.hit else it.second.value(metric)) ?: 0.0) * if (ascending) 1 else -1 })
    }
    val max = if (byHit) 1.0 else rows.maxOfOrNull { it.second.value(metric) ?: 0.0 } ?: 0.0
    val sum = rows.sumOf { it.second.value(metric) ?: 0.0 }
    val overall = group == UsageGroup.All
    FlowRow(Modifier.fillMaxWidth().padding(start = 4.dp, top = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(if (overall) "用量明细" else group.title + "明细", Modifier.padding(vertical = 12.dp), color = ink, style = DshType.base16m)
        if (!overall) ServiceChip(if (byHit) stringResource(R.string.usage_cache_hit) else metric.title) { byHit = !byHit; ascending = !byHit && metric == UsageMetric.Latency }
        if (!overall) Row(Modifier.pressable({ ascending = !ascending }, onClickLabel = "切换排序方式")
            .heightIn(min = 46.dp).padding(horizontal = 6.dp),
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
        if (stamp != null) SettingsRow(stamp, divider = false, trailing = {
            DButton("全部时段", clear, variant = BtnVariant.Ghost, size = BtnSize.Sm)
        })
        if (rows.isEmpty()) SettingsRow("此时段没有请求", divider = false)
        if (overall) {
            rows.singleOrNull()?.let { UsageFields(it.second, Modifier.padding(14.dp)) }
            return@SettingsCard
        }
        rows.take(limit).forEachIndexed { position, (seriesItem, data) ->
            if (position != 0 || stamp != null) HDivider(Modifier.padding(horizontal = 16.dp))
            key(seriesItem.name, index, group) { UsageEntry(seriesItem, data, metric, max, sum, byHit) }
        }
        if (rows.size > limit) DButton("显示更多（剩余 ${rows.size - limit}）", { limit += 15 },
            Modifier.fillMaxWidth(), variant = BtnVariant.Ghost)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UsageEntry(series: UsageSeries, data: UsageNumbers, metric: UsageMetric, max: Double, sum: Double, byHit: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val paint = usageColor(series.index)
    val value = if (byHit) data.hit else data.value(metric)
    Column(Modifier.fillMaxWidth().pressable({ expanded = !expanded },
        onClickLabel = if (expanded) "收起明细" else "展开明细")
        .padding(horizontal = 15.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(paint, RoundedCornerShape(3.dp)))
            Text(series.name, Modifier.weight(1f).padding(horizontal = 8.dp), color = ink, style = DshType.s14m,
                maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
            Text(if (byHit) percent(data.hit) else data.amount(metric), color = ink, style = DshType.s14m)
        }
        Column(Modifier.padding(start = 18.dp)) {
            ShareBar(if (value != null && max > 0.0) (value / max).toFloat() else 0f,
                paint, Modifier.padding(vertical = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (metric != UsageMetric.Calls) Text("${data.calls} 次请求", style = DshType.xxs12, color = muted)
                    if (metric != UsageMetric.Tokens) Text("${data.amount(UsageMetric.Tokens)} Token", style = DshType.xxs12, color = muted)
                    if (metric != UsageMetric.Cost && data.cost != null) Text(data.amount(UsageMetric.Cost), style = DshType.xxs12, color = muted)
                    if (byHit) Text(data.amount(metric), style = DshType.xxs12, color = muted)
                    else if (metric.average) Text("${if (metric == UsageMetric.Speed) data.decodeN else data.timed} 次计时", style = DshType.xxs12, color = muted)
                    else if (sum > 0 && value != null) Text(percent(value / sum), style = DshType.xxs12, color = muted)
                    if (data.failed > 0) Text("${data.failed} 次失败", style = DshType.xxs12, color = Dsh.colors.error)
                    if (data.unpriced > 0 && metric == UsageMetric.Cost) Text("${data.unpriced} 条未计价", style = DshType.xxs12, color = muted)
                }
                Chevron(open = expanded, tint = muted)
            }
        }
        if (expanded) {
            HDivider(Modifier.padding(vertical = 12.dp))
            UsageFields(data, Modifier)
        }
    }
}

@Composable
internal fun UsageFields(data: UsageNumbers, modifier: Modifier) {
    val fields = listOf("输入 Token" to number(data.input), "输出 Token" to number(data.output), "缓存读取" to number(data.read),
        "缓存写入" to number(data.write), "缓存命中率" to percent(data.hit), "预估费用" to data.amount(UsageMetric.Cost),
        "请求" to number(data.calls), "生成速度" to data.amount(UsageMetric.Speed), "首字耗时" to data.amount(UsageMetric.Latency),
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
                    if (ratio != null) ShareBar(ratio.toFloat(), tone, Modifier.padding(top = 5.dp))
                } }
            } }
            if (data.unpriced > 0) Text("${data.unpriced} 条记录未计入预估费用", style = DshType.xxs12, color = muted)
            if (data.partial) Text(stringResource(R.string.magpie_usage_partial), style = DshType.xxs12, color = muted)
        }
    }
}

@Composable
internal fun ChartChoice(lines: Boolean, onLines: (Boolean) -> Unit) {
    ChoiceStrip(listOf("柱状图", "折线图"), if (lines) 1 else 0, Modifier.width(96.dp), icon = { index, color ->
        Canvas(Modifier.size(18.dp)) {
            fun point(x: Float, y: Float) = Offset(size.width * x, size.height * y)
            if (index == 1) listOf(point(.05f,.84f),point(.4f,.39f),point(.62f,.58f),point(.95f,.11f)).zipWithNext { a,b ->
                drawLine(color, a, b, 2.dp.toPx(), StrokeCap.Round)
            } else listOf(.54f,.10f,.32f).forEachIndexed { i, y ->
                drawLine(color, point(.18f + i*.32f, y), point(.18f + i*.32f,.9f), 2.4.dp.toPx(), StrokeCap.Round)
            }
        }
    }) { onLines(it == 1) }
}
