package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.shape.*
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext

private val sea: Color @Composable get() = Dsh.colors.positiveInk
internal val workInk: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.labelPrimary else Color(0xFF2B3B57)
internal val workMuted: Color @Composable get() = Dsh.colors.labelSecondary
internal val workBlue: Color @Composable get() = Dsh.colors.actionInk
internal val workLine: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.borderL4 else Color(0xFFCBD6E6)
internal val workBase: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.bgBase else Color(0xFFF0F3FA)

@Composable
internal fun WorkHeading(title: String, subtitle: String, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = DshType.base16m.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
                color = workInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = DshType.xxs12, color = workMuted)
        }
        action()
    }
}

@Composable
internal fun WorkCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(17.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(Dsh.colors.floating.copy(alpha = .91f))
        .border(1.dp, workLine, shape).then(modifier).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp), content = content)
}

@Composable
internal fun WorkTitle(icon: Int, title: String, tail: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DIcon(icon, size = 17.dp, tint = workBlue)
        Text(title, Modifier.weight(1f), style = DshType.xs13m, fontWeight = FontWeight.SemiBold, color = workInk)
        tail()
    }
}

@Composable
internal fun WorkContext(provider: String, model: String, meter: ContextMeter, conversation: Conversation, window: Long, parts: Map<String, Int>) {
    val usage = conversation.usage
    val liveText = (conversation.turns.lastOrNull()?.blocks?.lastOrNull() as? Block.Text)?.takeIf { it.streaming }?.text
    val extra = ((liveText?.length ?: 0) + 2L) / 3L
    WorkContextCard(provider, model, meter, usage, window, parts, extra, estimated = conversation.contextEstimated, averageSpeed = conversation.averageSpeed, showTotals = true)
}

@Composable
internal fun WorkContextCard(provider: String, model: String, meter: ContextMeter, usage: Usage?, window: Long,
                             parts: Map<String, Int>, extra: Long = 0, estimated: Boolean = false,
                             averageSpeed: Double? = null, showTotals: Boolean = false, openModel: (() -> Unit)? = null) {
    val baseline = meter.tokens.takeIf { it > 0 } ?: parts.values.sumOf { it.toLong() }
    val known = window > 0 && baseline + extra > 0
    val fraction = if (known) ((baseline + extra).toFloat() / window).coerceIn(0f, 1f) else 0f
    val prefix = if (estimated || extra > 0 || meter.tokens == 0L) "≈" else ""
    WorkCard {
        Column(Modifier.fillMaxWidth().then(if (openModel == null) Modifier else Modifier.pressable(openModel, Radius.md)
            .heightIn(min = 48.dp)), verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(6.dp).background(workBlue.copy(alpha = .7f), CircleShape))
                Text(provider, Modifier.weight(1f), style = DshType.xxxs11, color = workMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (openModel != null) DIcon(R.drawable.dsw_chevron_down_outline, size = 12.dp, tint = workMuted)
            }
            Text(model, style = DshType.base16m, fontWeight = FontWeight.Bold, color = workInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(workLine))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            WorkMetric(stringResource(R.string.sd_context), if (known) prefix + contextPercent(baseline + extra, window) else "—", fraction, workBlue)
            WorkMetric(stringResource(R.string.work_cache), usage?.displayHitRate() ?: "—", usage?.cacheHitRate?.toFloat() ?: 0f, sea)
        }
        if (showTotals && usage != null) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            WorkMetric(stringResource(R.string.work_avg_speed), averageSpeed?.let { "%.1f".format(it) } ?: "—", null, workBlue,
                unit = if (averageSpeed != null) stringResource(R.string.work_speed_unit) else null)
            WorkMetric(stringResource(R.string.work_token_total), usage.total.takeIf { it > 0 }?.let(::compactReplyTokens) ?: "—", null, sea)
        }
        ContextMap(parts, meter.tokens, window, extra)
    }
}

@Composable
internal fun RowScope.WorkMetric(label: String, value: String, fraction: Float?, tint: Color, unit: String? = null) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = DshType.xxxs11, color = workMuted, fontWeight = FontWeight.SemiBold)
        BasicText(buildAnnotatedString {
            append(value)
            if (value.last() in "%KMB") addStyle(SpanStyle(fontSize = .6.em), value.lastIndex, value.length)
            if (unit != null) withStyle(SpanStyle(fontSize = .48.em, fontWeight = FontWeight.Medium, color = workMuted)) {
                append(" $unit")
            }
        }, style = DshType.base16m.copy(lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = if (tint == sea) sea else workInk),
            autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = 23.sp), maxLines = 1)
        if (fraction != null) Box(Modifier.fillMaxWidth(.8f).height(4.dp).clip(CircleShape).background(workLine)) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(tint.copy(alpha = .72f), CircleShape))
        }
    }
}

@Composable
internal fun workRouteSource(live: SessionLive, conversation: Conversation) = conversation.turns.lastOrNull().let { last ->
    remember(live.events.lastOrNull()?.seq, last?.key, live.sessionId) {
        live.events.asReversed().asSequence().takeWhile { it.type != "turn/start" }
            .filter { it.type == "assistant/message" && !it.isReplacement() && last != null && it.time >= last.startTime }
            .mapNotNull { it.data.o("message")?.o("source") }.firstOrNull()
            ?.takeUnless { live.hostId == null && retiredPhoneRoute(it.s("provider"), it.s("model")) }
    }
}

@Composable
internal fun WorkRoute(live: SessionLive, conversation: Conversation, detail: Boolean,
    providers: Map<String, String>, open: () -> Unit) {
    val last = conversation.turns.lastOrNull()?.takeIf { !live.running || it.status == TurnStatus.Running }
    val route = workRouteSource(live, conversation)?.takeIf { last != null }
    val provider = (route?.s("provider") ?: live.model?.provider?.takeIf { live.running })?.let {
        providers[it] ?: if (it.startsWith("deepseek-")) "DeepSeek" else null
    }
    val status = when {
        live.running -> R.string.work_active
        last == null -> R.string.work_none
        last.status == TurnStatus.Completed -> R.string.work_finished
        last.status == TurnStatus.Failed -> R.string.work_failed
        else -> R.string.work_stopped
    }
    val progress = live.routeProgress(last)
    val now = visibleClock(live.running)
    val start = last?.startTime ?: live.runStartedAt
    val end = if (live.running) now else last?.endTime
    val elapsed = if (start != null && end != null) (end - start).coerceAtLeast(0) else null
    val requests = remember(live.sessionId, last?.key, live.events.lastOrNull()?.seq) {
        last?.let { Projector.latestRequests(live.events, it.startTime) }.orEmpty()
    }
    val preview = live.assistantPreview
    val first = last?.firstTokenLatencyMs ?: preview?.firstResponseAt?.let { at ->
        if (live.running && last != null && preview.turn == last.number && requests.none { !it.failed })
            (at - last.startTime).takeIf { it >= 0 } else null
    }
    WorkCard(if (detail) Modifier else Modifier.pressable(open, Radius.lg)) {
        WorkRouteOverview(provider, status, progress, detail, first, elapsed, now)
        if (detail) {
            (route?.s("model") ?: live.model?.model?.takeIf { live.running })
                ?.takeIf { it.length <= 100 && !it.contains("://") }?.let {
                    Text(it, style = DshType.s14, color = workMuted)
                }
            requests.forEachIndexed { i, request ->
                val (failed, length, wait, retry) = request
                val label = when {
                    retry != null -> routeReason(routeFailureLabel(retry.reason, retry.httpStatus), retry.httpStatus)
                    !failed -> stringResource(R.string.work_finished)
                    request.interrupted -> stringResource(R.string.work_stopped)
                    i == requests.lastIndex && status == R.string.work_failed && progress != null ->
                        routeReason(progress.label, progress.httpStatus)
                    else -> stringResource(R.string.work_request_failed)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("#" + (i + 1) + "  " + label, Modifier.weight(1f), style = DshType.xs13m,
                        color = if (failed && !request.interrupted) Dsh.colors.error else workInk)
                    Text(length?.let { Fmt.shortDuration(it) } ?: "—", style = DshType.xxs12m)
                }
                if (wait != null && length != null) {
                    androidx.compose.material3.LinearProgressIndicator(progress = { wait.toFloat() / length },
                        modifier = Modifier.fillMaxWidth(), color = Dsh.colors.link,
                        trackColor = Dsh.colors.selector, drawStopIndicator = {})
                    Text(stringResource(R.string.work_first) + "  " + Fmt.shortDuration(wait), style = DshType.xxs12)
                }
            }
        }
    }
}

@Composable
private fun routeReason(label: Int, status: Int?) = stringResource(label) + (status?.let { " · $it" } ?: "")

@Composable
internal fun WorkRouteOverview(provider: String?, status: Int, progress: RouteProgress?,
                               detail: Boolean, first: Long?, elapsed: Long?, now: Long) {
    val running = status == R.string.work_active
    val returning = progress?.returning == true
    val thinking = progress?.thinking == true
    val retry = progress?.retry
    val failed = status == R.string.work_failed
    val blocked = failed || (retry != null && !progress.waiting)
    val flowing = running && (returning || progress?.waiting == true)
    val context = LocalContext.current
    val motion = rememberHomeMotion()
    val tint = when {
        failed -> Dsh.colors.error
        blocked -> Dsh.colors.warnLabel
        thinking -> if (Dsh.colors.isDark) Color(0xFFC0ABFF) else Color(0xFF6844BE)
        returning || status == R.string.work_finished -> sea
        running -> workBlue
        else -> workMuted
    }
    val badge = if (retry == null) stringResource(status) else {
        val action = stringResource(if (blocked) R.string.work_retry_wait else R.string.work_retrying)
        "$action " + retry.attempt + (retry.maxRetries?.let { "/$it" } ?: "")
    }
    WorkTitle(R.drawable.dsw_globe_outline, stringResource(R.string.work_route)) {
        Box(Modifier.size(5.dp).background(tint, CircleShape))
        Text(badge, style = DshType.xxxs11, color = tint)
        if (!detail) DIcon(R.drawable.dsw_chevron_down_outline, Modifier.rotate(-90f), size = 12.dp, tint = workMuted)
    }
    if (progress != null) {
        val phase = if (blocked) routeReason(progress.label, progress.httpStatus) else stringResource(progress.label)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.animation.Crossfade(phase, Modifier.weight(1f),
                animationSpec = tween(if (motion) 160 else 0), label = "routePhase") {
                Text(it, style = DshType.base16m, color = if (blocked) tint else workInk)
            }
            progress.since?.let { since ->
                val duration = Fmt.duration(context, now - since)
                Text(if (progress.observed) "≥ $duration" else duration, style = DshType.base16m, color = tint)
            }
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 80.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(62.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(48.dp).background(tint.copy(alpha = .11f), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                BuddyPortrait(BuddyStyle(BuddyRole.Ocean, BuddyHat.None, BuddyFace.Plain), Modifier.size(41.dp), active = motion && flowing)
            }
            Text(stringResource(R.string.w_dot), style = DshType.xxxs11, color = workMuted)
        }
        val pulse = if (motion && (flowing || thinking)) rememberInfiniteTransition(label = "request").animateFloat(0f, 1f,
            infiniteRepeatable(tween(1050, easing = LinearEasing)), label = "link") else null
        val path = remember { Path() }
        Canvas(Modifier.weight(.55f).height(60.dp).graphicsLayer {}) {
            path.apply {
                rewind()
                moveTo(0f, center.y - 8.dp.toPx())
                cubicTo(size.width * .42f, center.y - 8.dp.toPx(), size.width * .55f, center.y + 7.dp.toPx(), size.width, center.y + 7.dp.toPx())
            }
            val phase = pulse?.value ?: .5f
            val direction = if (returning) -1f else 1f
            val shift = if (flowing) -direction * phase * 8.dp.toPx() else 0f
            drawPath(path, tint.copy(alpha = .5f), style = Stroke(1.3.dp.toPx(), pathEffect =
                PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 5.dp.toPx()), shift)))
            when {
                blocked -> {
                    drawCircle(tint, 8.dp.toPx(), center)
                    val bar = Offset(3.5.dp.toPx(), 0f)
                    drawLine(Color.White, center - bar, center + bar, 2.dp.toPx(), StrokeCap.Round)
                }
                thinking -> {
                    val at = Offset(size.width - 10.dp.toPx(), center.y + 7.dp.toPx())
                    drawCircle(tint.copy(alpha = .4f * (1 - phase)), (4 + phase * 8).dp.toPx(), at)
                    drawCircle(tint, 3.dp.toPx(), at)
                }
                flowing -> {
                    val p = .12f + .76f * if (returning) 1f - phase else phase
                    val at = Offset(size.width * p, center.y + (p * p * (3f - 2f * p) * 15f - 8f).dp.toPx())
                    val dx = direction * 3.dp.toPx()
                    val tip = at + Offset(dx, 0f)
                    drawLine(tint, at + Offset(-dx, -4.dp.toPx()), tip, 2.5.dp.toPx(), StrokeCap.Round)
                    drawLine(tint, at + Offset(-dx, 4.dp.toPx()), tip, 2.5.dp.toPx(), StrokeCap.Round)
                }
            }
        }
        Row(Modifier.weight(1f).background(tint.copy(alpha = .08f), Radius.md).border(1.dp, tint.copy(alpha = .14f), Radius.md)
            .padding(horizontal = 8.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            DIcon(when {
                blocked -> R.drawable.dsw_warning_outline
                thinking -> R.drawable.dsw_think_outline
                else -> R.drawable.dsw_data_outline
            }, size = 17.dp, tint = tint)
            Column(Modifier.weight(1f)) {
                Text(provider ?: "—", maxLines = 2, overflow = TextOverflow.Ellipsis, style = DshType.xxs12m, color = workInk)
                if (retry != null && !blocked) {
                    Text(routeReason(routeFailureLabel(retry.reason, retry.httpStatus), retry.httpStatus),
                        style = DshType.xxxs11, color = Dsh.colors.warnLabel)
                }
                if (progress?.lastContentAt != null) {
                    val gap = now - progress.lastContentAt
                    Text(stringResource(R.string.work_last_content), style = DshType.xxxs11, color = workMuted)
                    Text(if (gap < 1000) stringResource(R.string.work_just_now)
                        else stringResource(R.string.work_ago, Fmt.duration(context, gap)),
                        style = DshType.xs13m, color = tint)
                }
            }
            if (retry == null) Box(Modifier.size(6.dp).background(tint, CircleShape))
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(workLine))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for ((label, ms) in listOf(R.string.work_first to first, R.string.work_elapsed to elapsed)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(label), style = DshType.xxxs11, color = workMuted)
                Text(when {
                    ms == null -> "—"
                    running && label == R.string.work_elapsed -> Fmt.duration(context, ms)
                    else -> Fmt.shortDuration(ms)
                }, style = DshType.xs13m, color = workInk)
            }
        }
    }
}

@Composable
internal fun WorkTabs(labels: List<String>, selected: Int, modifier: Modifier, enabled: (Int) -> Boolean = { true },
    badge: (Int) -> String? = { null }, onSelect: (Int) -> Unit) {
    ChoiceStrip(labels, selected, modifier, compact = true, role = Role.Tab, enabled = enabled,
        badge = badge, motion = rememberHomeMotion(), onSelect = onSelect)
}

@Composable
internal fun WorkAgents(children: List<io.github.jackwener.dsh.core.data.SessionEntity>) {
    WorkHeading(stringResource(R.string.subagent_section), stringResource(R.string.w_members))
    val prefs = LocalContext.current.getSharedPreferences(BuddyStyle.PREFERENCES, 0)
    val ids = children.map { it.id }
    val looks = remember(ids) { assignBuddies(ids, prefs.buddyStyle(BuddyStyle.FAVORITE)) { prefs.buddyStyle("agent/" + it) } }
    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        listOf(Triple(R.string.drawer_all, children.size, workMuted), Triple(R.string.work_active, children.count { it.running }, workBlue),
            Triple(R.string.subagent_idle, children.count { !it.running }, sea)).forEach { (label, number, tone) ->
            Column(Modifier.weight(1f).background(Dsh.colors.floating, Radius.md).padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(number.toString(), style = DshType.base16m.copy(fontSize = 20.sp), fontWeight = FontWeight.Bold, color = tone)
                Text(stringResource(label), style = DshType.xxxs11, color = workMuted)
            }
        }
    }
    if (children.isEmpty()) Text(stringResource(R.string.subagent_empty), Modifier.padding(8.dp), style = DshType.xxs12, color = workMuted)
    children.forEach { child ->
        var expanded by remember(child.id) { mutableStateOf(false) }
        WorkCard(Modifier.pressable({ expanded = !expanded }, Radius.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                looks[child.id]?.let { BuddyPortrait(it, Modifier.size(44.dp), active = child.running && rememberHomeMotion()) }
                Column(Modifier.weight(1f)) {
                    Text(child.title.ifBlank { child.id.takeLast(10) }, style = DshType.xs13m, color = workInk,
                        maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(if (child.running) R.string.subagent_running else R.string.subagent_idle),
                        style = DshType.xxxs11, color = if (child.running) workBlue else sea)
                }
                Text(Fmt.stamp(LocalContext.current, child.updatedAt), color = workMuted, style = DshType.xxxs11)
                DIcon(R.drawable.dsw_chevron_down_outline, Modifier.rotate(if (expanded) 0f else -90f), size = 12.dp, tint = workMuted)
            }
        }
    }
}

@Composable
internal fun TaskBadge(icon: Int, tone: Color) {
    Box(Modifier.padding(end = 10.dp).size(35.dp).background(tone.copy(alpha = .1f), Radius.md), contentAlignment = Alignment.Center) {
        DIcon(icon, size = 17.dp, tint = tone)
    }
}

@Composable
internal fun WorkEnvironment(host: String, directory: String, external: String?, showExternal: Boolean = true,
                             files: @Composable () -> Unit = {},
                             onOpen: (() -> Unit)? = null) {
    WorkCard(if (onOpen == null) Modifier else Modifier.pressable(onOpen, Radius.lg)) {
        WorkTitle(R.drawable.dsw_workspace_tree_outline, stringResource(R.string.header_workspace)) {
            Text(host, Modifier.widthIn(max = 110.dp).background(sea.copy(alpha = .13f), CircleShape)
                .padding(horizontal = 9.dp, vertical = 4.dp), color = workInk, style = DshType.xxxs11, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(38.dp).background(workBlue.copy(alpha = .1f), Radius.md), contentAlignment = Alignment.Center) {
                DIcon(R.drawable.dsw_folder_open_outline, size = 21.dp, tint = workBlue)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(directory, style = DshType.s14m, color = workInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (showExternal) Text(stringResource(R.string.w_external) + " · " + (external ?: stringResource(R.string.w_unbound)),
                    style = DshType.xxs12, color = workMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (onOpen != null) DIcon(R.drawable.dsw_chevron_right_outline, size = 13.dp, tint = workMuted)
        }
        files()
    }
}
