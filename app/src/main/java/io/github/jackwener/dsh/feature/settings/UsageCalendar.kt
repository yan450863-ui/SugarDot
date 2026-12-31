package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.feature.conversation.WorkCard
import io.github.jackwener.dsh.feature.conversation.WorkTitle
import io.github.jackwener.dsh.feature.conversation.workInk
import io.github.jackwener.dsh.feature.conversation.workBlue
import io.github.jackwener.dsh.feature.conversation.workMuted
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException

@Composable
internal fun UsageCalendar(vm: MagpieSettingsViewModel = hiltViewModel()) {
    UsageCalendarBody(null, { period, zone -> vm.dailyUsage(period, zone) })
}

/** A shared calendar view; computer sessions supply their own days and never query the phone account. */
@Composable
internal fun UsageCalendarBody(source: Map<LocalDate, UsageNumbers>?,
    load: (suspend (CalendarRange, ZoneId) -> Map<LocalDate, UsageNumbers>)? = null,
    onRefresh: (() -> Unit)? = null) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    var calls by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val period = remember(today, page) { CalendarRange(today, page) }
    var daily by remember(period) { mutableStateOf<Map<LocalDate, UsageNumbers>?>(null) }
    var failed by remember(period) { mutableStateOf(false) }
    var selected by remember(period) { mutableStateOf(period.end) }
    val locale = Locale.getDefault()
    val metric = if (calls) UsageMetric.Calls else UsageMetric.Tokens
    val unit = if (calls) stringResource(R.string.w_calls) else "Token"
    val palette = if (Dsh.colors.isDark) listOf(Color(0xFF29343D), Color(0xFF175236), Color(0xFF24844B), Color(0xFF40B362), Color(0xFF85E599))
        else listOf(Color(0xFFEDF1F4), Color(0xFFACEBBE), Color(0xFF55C977), Color(0xFF2EA44F), Color(0xFF12652C))
    LaunchedEffect(period, refresh, zone, source) {
        failed = false
        try { daily = source?.filterKeys { it in period.start..period.end } ?: load?.invoke(period, zone) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    val numbers = daily.orEmpty()
    val peak = numbers.values.maxOfOrNull { it.value(metric) ?: 0.0 } ?: 0.0
    val month = remember(locale) { DateTimeFormatter.ofPattern("MMM", locale) }
    val dow = remember(locale) { DateTimeFormatter.ofPattern("EEE", locale) }
    val date = remember(locale) { DateTimeFormatter.ofPattern("M/d", locale) }
    val shape = RoundedCornerShape(3.dp)
    WorkCard {
        WorkTitle(R.drawable.dsw_data_outline, stringResource(R.string.w_calendar)) {
            DButton(unit, { calls = !calls }, variant = BtnVariant.Ghost, size = BtnSize.Sm)
            IconBtn(R.drawable.dsw_refresh_outline, { onRefresh?.invoke() ?: run { refresh++ } }, size = 34.dp, iconSize = 15.dp, contentDescription = stringResource(R.string.w_refresh))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBtn(R.drawable.dsw_chevron_left_outline, { page++ }, enabled = source == null || source.keys.any { it < period.start }, size = 36.dp, iconSize = 15.dp, contentDescription = stringResource(R.string.w_older))
            Text(period.start.year.toString() + "/" + date.format(period.start) + " – " + period.end.year + "/" + date.format(period.end),
                Modifier.weight(1f), style = DshType.xxs12m, color = workInk, textAlign = TextAlign.Center)
            IconBtn(R.drawable.dsw_chevron_right_outline, { if (page > 0) page-- }, size = 36.dp, iconSize = 15.dp, enabled = page > 0,
                contentDescription = stringResource(R.string.w_newer))
        }
        when {
            failed -> Text(stringResource(R.string.w_unavailable), style = DshType.xxs12, color = workMuted)
            daily == null -> Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { Spinner(18.dp) }
            else -> {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 34.dp).height(19.dp)) {
                        val width = maxWidth / 14
                        val months = remember(period) {
                            generateSequence(period.start) { it.withDayOfMonth(1).plusMonths(1) }
                                .takeWhile { !it.isAfter(period.end) }.toList()
                        }
                        var previous = -2f
                        months.forEachIndexed { index, d ->
                            val week = (d.toEpochDay() - period.start.toEpochDay()) / 7f
                            val x = week.coerceIn(previous + 2f, 14f - 2f * (months.size - index))
                            Text(month.format(d), Modifier.offset(x = width * x), style = DshType.xxxs11, color = workMuted, maxLines = 1)
                            previous = x
                        }
                    }
                    for (row in 0..6) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (row % 2 == 0) dow.format(period.start.plusDays(row.toLong())) else "", Modifier.width(31.dp),
                            style = DshType.xxxs11, color = workMuted, maxLines = 1)
                        for (week in 0..13) {
                            val day = period.start.plusDays(week * 7L + row)
                            val value = numbers[day]?.value(metric)
                            val level = usageLevel(value, peak)
                            val caption = day.toString() + " · " + (value?.toLong()?.toString() ?: "—") + " $unit"
                            if (day > period.end) Spacer(Modifier.weight(1f).aspectRatio(1f))
                            else Box(Modifier.weight(1f).aspectRatio(1f).background(palette[level], shape)
                                .border(if (day == selected) 1.5.dp else .5.dp, if (day == selected) workBlue else workMuted.copy(alpha = .12f), shape)
                                .semantics { contentDescription = caption; this.selected = day == selected }
                                .pressable({ selected = day }, shape))
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.w_less), style = DshType.xxxs11, color = workMuted)
                    palette.forEach { Box(Modifier.size(11.dp).background(it, shape)) }
                    Text(stringResource(R.string.w_more), style = DshType.xxxs11, color = workMuted)
                    Spacer(Modifier.weight(1f))
                    Text(date.format(selected), style = DshType.xxs12m, color = workInk)
                }
                val usage = numbers[selected]
                Text(if (usage == null) stringResource(R.string.work_none) else
                    (if (usage.partial) "≈" else "") + (usage.tokens?.let { io.github.jackwener.dsh.core.designsystem.Fmt.tokens(it) } ?: "—") + " Token   ·   " +
                        usage.calls + " " + stringResource(R.string.w_calls), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = DshType.xs13m, color = workInk)
            }
        }
    }
}
