package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun UsageHelp(report: UsageReport?) {
    SettingsHelp("统计说明") {
        Text("按手机本地时间汇总本机网关记录，周一为每周首日。点击图表查看时段，再次点击恢复整个周期。", style = DshType.s14)
        Text("Token 包含输入和输出，缓存读取与写入计入输入。命中率仅统计有缓存数据的请求。失败和取消分开统计，转交重试不重复计数。", style = DshType.s14)
        Text("生成速度按可计时的输出量与生成时长计算。首字耗时取有计时的成功请求平均值。流量包含上传和下载。缺失的指标显示为 —。", style = DshType.s14)
        val rate = report?.let { "${if (it.fallback) "参考" else "缓存"}汇率为 1 美元兑 ${decimal(it.rate, 4)} 元。" }.orEmpty()
        Text("费用仅汇总有价格的用量，按模型价格折算成人民币。$rate 实际扣费以供应商账单为准。", style = DshType.s14)
    }
}

@Composable
internal fun MagpieUsageSection(onBack: () -> Unit, vm: MagpieSettingsViewModel = hiltViewModel()) {
    val state by vm.usageState.collectAsStateWithLifecycle()
    var period by rememberSaveable { mutableStateOf(UsagePeriod.Week) }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    var resumed by remember { mutableIntStateOf(0) }
    val range = remember(period, offset, resumed) {
        val zone = ZoneId.systemDefault()
        UsageRange(period, offset, LocalDate.now(zone), zone)
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(vm) { resumed++; onPauseOrDispose { } }
    LaunchedEffect(range, resumed) { if (resumed > 0) vm.refreshUsage(range) }
    UsageDashboard(range, state.takeIf { it.range == range }, onBack,
        changeRange = { next, shift -> period = next; offset = shift },
        refresh = { vm.refreshUsage(range, it) })
}

@Composable
internal fun UsageDashboard(
    range: UsageRange, current: UsageState?, onBack: () -> Unit,
    changeRange: (UsagePeriod, Int) -> Unit, refresh: (() -> Unit) -> Unit,
) {
    val scroll = rememberScrollState()
    val (period, offset) = range
    val report = current?.report
    SettingsPage(stringResource(R.string.set_usage), onBack, scroll = scroll, scrollContent = false, actions = {
        if (period != UsagePeriod.All) {
            IconBtn(R.drawable.dsw_chevron_left_outline, { changeRange(period, offset - 1) },
                contentDescription = "上一周期", enabled = (range.since ?: 0) > 2678400)
            IconBtn(R.drawable.dsw_chevron_right_outline, { changeRange(period, offset + 1) },
                contentDescription = "下一周期", enabled = offset < 0)
        }
        val feedback = rememberFeedback()
        val failed = stringResource(R.string.settings_usage_failed)
        IconBtn(R.drawable.dsw_refresh_outline, { refresh { feedback.show(failed, error = true) } },
            contentDescription = stringResource(R.string.w_refresh), iconSize = 17.dp, enabled = report != null)
        UsageHelp(report)
    }) {
        UsageRankPage(report, range, LocalTime.now(range.zone).hour, scroll, changePeriod = { changeRange(it, 0) }) {
            if (period == UsagePeriod.Month && offset == 0) UsageBudget(report)
            val error = current?.error
            when {
                error != null -> SettingsCard {
                    SettingsRow(stringResource(error), divider = false, titleColor = Dsh.colors.error,
                        trailing = { DButton(stringResource(R.string.retry), { refresh {} }, size = BtnSize.Sm) })
                }
                report == null -> Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = Dsh.colors.selectionAccent, strokeWidth = 2.dp)
                }
            }
        }
    }
}

@Composable
private fun UsageBudget(report: UsageReport?) {
    val feedback = rememberFeedback()
    val ink = Dsh.colors.labelPrimary
    val muted = Dsh.colors.labelSecondary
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
