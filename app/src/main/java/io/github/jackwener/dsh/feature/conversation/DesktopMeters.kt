package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.remote.DesktopMetrics
import io.github.jackwener.dsh.core.remote.DesktopStats
import java.text.NumberFormat

import io.github.jackwener.dsh.core.remote.DesktopDay
import io.github.jackwener.dsh.feature.settings.UsageCalendarBody
import io.github.jackwener.dsh.feature.settings.UsageNumbers
import java.time.LocalDate

internal fun DesktopSummary.desktopMeter(): ContextMeter? {
    val info = metrics ?: return null
    val parts = info.parts.filterKeys { it in contextKinds }.values.filter { it in 1..Int.MAX_VALUE.toLong() }
    val used = info.contextTokens?.takeIf { it > 0 } ?: parts.sum()
    val window = info.window?.takeIf { it > 0 } ?: selected?.window?.takeIf { it > 0 } ?: 0L
    return if (used > 0) ContextMeter(used, window) else null
}

@Composable
internal fun DesktopContext(session: DesktopSummary, select: () -> Unit) {
    val meter = session.desktopMeter()
    val model = session.selected
    val provider = model?.let { it.providerName.ifBlank { it.provider } }
    val name = model?.let { it.name.ifBlank { it.model } }
    val choose = select.takeIf { model != null && !session.running }
    if (meter != null) {
        val info = requireNotNull(session.metrics)
        val parts = remember(info.parts) {
            info.parts.filter { (kind, n) -> kind in contextKinds && n in 1..Int.MAX_VALUE.toLong() }.mapValues { it.value.toInt() }
        }
        val cache = session.latest?.usage?.asUsage()
        WorkContextCard(provider ?: stringResource(R.string.sd_context), name ?: compactReplyTokens(meter.tokens) + " Token",
            meter, cache, meter.window, parts, estimated = info.estimated, openModel = choose)
    } else if (model != null) {
        WorkCard { PanelItem(R.drawable.dsw_sliders_two_outline, stringResource(R.string.model), name,
            enabled = choose != null, onClick = select) }
    }
}

@Composable
internal fun DesktopRoute(session: DesktopSummary, detail: Boolean, open: () -> Unit) {
    val info = session.metrics
    val last = session.latest?.takeUnless { session.running && it.end != null }?.metrics()
    val route = info?.route
    if (!session.running && last == null && route == null && info?.result != "failed") return
    val status = when {
        session.running -> R.string.work_active
        info?.result == "failed" -> R.string.work_failed
        info?.result in listOf("stopped", "interrupted", "cancelled") -> R.string.work_stopped
        info?.result == "completed" || last?.elapsed != null -> R.string.work_finished
        else -> R.string.work_none
    }
    val provider = route?.provider ?: session.selected?.provider?.takeIf { session.running }
    val display = session.selected?.takeIf { it.provider == provider }?.providerName?.takeIf { it.isNotBlank() }
    WorkCard(if (detail) Modifier else Modifier.pressable(open, Radius.lg)) {
        val now = visibleClock(session.running)
        val start = info?.turnStart ?: session.latest?.takeIf { it.end == null }?.start
        val end = if (session.running) now else info?.turnEnd
        val elapsed = if (start != null && end != null) (end - start).coerceAtLeast(0) else last?.elapsed
        val progress = if (status == R.string.work_failed) routeFailure(info?.issue?.code, info?.issue?.status)
            else session.progress.takeIf { session.running }
        WorkRouteOverview(display ?: provider, status, progress, detail,
            last?.firstTokenLatencyMs, elapsed, now)
        if (detail) {
            route?.let { Text(it.name.ifBlank { it.model }, color = workInk, style = DshType.s14m) }
            MeterPair(stringResource(R.string.desktop_requests), session.latest?.calls?.takeIf { it > 0 }?.toString(),
                stringResource(R.string.desktop_tools), session.latest?.tools?.takeIf { it > 0 }?.toString())
            last?.let { ReplyUsage("desktop-route", it) }
        }
    }
}

internal fun desktopCalendar(days: List<DesktopDay>): Map<LocalDate, UsageNumbers> = buildMap {
    days.forEach { bucket ->
        val day = runCatching { LocalDate.parse(bucket.day) }.getOrNull() ?: return@forEach
        if (bucket.input >= 0 && bucket.output >= 0 && bucket.calls >= 0) put(day,
            UsageNumbers(input = bucket.input, output = bucket.output, calls = bucket.calls, partial = bucket.partial))
    }
}

@Composable
internal fun DesktopUsageEntry(info: DesktopMetrics, latest: DesktopStats?, open: () -> Unit) {
    val usage = info.usage.asUsage()
    if (usage.isEmpty && latest == null && listOfNotNull(info.calls, info.tools, info.compactions).none { it > 0 }) return
    PanelSummary(R.drawable.dsw_gauge_outline, stringResource(R.string.header_usage),
        usage.takeUnless { it.isEmpty }?.let { stringResource(R.string.header_tokens, Fmt.tokens(it.total)) },
        "?", Color(0xFF369A83), open)
}

@Composable
internal fun DesktopMeters(info: DesktopMetrics, latest: DesktopStats?, refresh: () -> Unit) {
    val days = remember(info.days) { desktopCalendar(info.days) }
    if (days.isNotEmpty()) UsageCalendarBody(days, onRefresh = refresh)
    val session = info.usage.asUsage()
    val last = latest?.metrics()?.takeUnless { it.usage.isEmpty }
    if (!session.isEmpty || last != null || listOfNotNull(info.tools, info.calls, info.compactions).any { it > 0 }) {
        var selection by remember { mutableIntStateOf(0) }
        val single = last != null && (selection == 1 || session.isEmpty)
        val usage = if (single) checkNotNull(last).usage else session
        WorkCard {
            WorkTitle(R.drawable.dsw_gauge_outline, stringResource(if (single) R.string.desktop_last else R.string.w_now)) {
                if (!usage.isEmpty) Text(compactReplyTokens(usage.total) + " Token", style = DshType.s14m, color = workBlue)
            }
            if (!session.isEmpty && last != null) WorkTabs(listOf(stringResource(R.string.w_now),
                stringResource(R.string.desktop_last)), selection, Modifier.fillMaxWidth()) { selection = it }
            if (!usage.isEmpty) {
                MeterPair(stringResource(R.string.usage_input), compactReplyTokens(usage.input),
                    stringResource(R.string.usage_output), compactReplyTokens(usage.output))
                val mark = if (usage.cachePartial) "≈" else ""
                if (usage.input > 0) {
                    MeterPair(stringResource(R.string.usage_cached), if (usage.cacheReported) mark + compactReplyTokens(usage.cacheRead) else null,
                        stringResource(R.string.usage_cache_hit), usage.displayHitRate())
                    MeterPair(stringResource(R.string.reply_usage_uncached),
                        if (usage.cacheReported && !usage.cachePartial) compactReplyTokens(usage.uncached) else null,
                        stringResource(R.string.reply_usage_cache_write), if (usage.cacheWriteReported) mark + compactReplyTokens(usage.cacheWrite) else null)
                }
                MeterPair(stringResource(R.string.reply_usage_reasoning), usage.reasoning.takeIf { it > 0 }?.let(::compactReplyTokens),
                    stringResource(R.string.turn_speed), if (single) last.formattedOutputRate(NumberFormat.getNumberInstance().apply {
                        maximumFractionDigits = 1
                    })?.let { "$it/s" } else null)
            }
            if (single) MeterPair(stringResource(R.string.work_first), last.firstTokenLatencyMs?.let(Fmt::shortDuration),
                stringResource(R.string.w_time), last.elapsed?.let(Fmt::shortDuration))
            else MeterPair(stringResource(R.string.sd_recorded_turns), info.turns?.takeIf { it > 0 }?.toString(),
                stringResource(R.string.desktop_compactions), info.compactions?.takeIf { it > 0 }?.toString())
            MeterPair(stringResource(R.string.desktop_requests), (if (single) latest.calls else info.calls)?.takeIf { it > 0 }?.toString(),
                stringResource(R.string.desktop_tools), (if (single) latest.tools else info.tools)?.takeIf { it > 0 }?.toString())
        }
    }
}

@Composable
internal fun DesktopProgress(info: DesktopMetrics) {
    val total = info.tasks ?: return
    val done = info.done ?: return
    if (total > 0 && done in 0..total) WorkCard {
        WorkTitle(R.drawable.dsw_checklist_outline, stringResource(R.string.w_progress)) {
            Text("$done/$total", color = workBlue, style = DshType.xs13m)
        }
        LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth(),
            color = Dsh.colors.success, trackColor = workLine, drawStopIndicator = {})
    }
}

@Composable
private fun MeterPair(left: String, first: String?, right: String, second: String?) {
    if (first == null && second == null) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((label, value) in listOf(left to first, right to second)) {
            if (value == null) continue
            Row(Modifier.weight(1f).background(workBase, Radius.md).padding(horizontal = 8.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label, Modifier.weight(1f), color = workMuted, style = DshType.xxxs11, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(value, color = workInk, style = DshType.xs13m, maxLines = 1, softWrap = false)
            }
        }
    }
}
