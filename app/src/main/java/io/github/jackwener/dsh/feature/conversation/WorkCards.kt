package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.shape.*
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.platform.LocalContext

private val sea = Color(0xFF52A78F)
internal val workInk: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.labelPrimary else Color(0xFF2B3B57)
internal val workMuted: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.labelSecondary else Color(0xFF7186A5)
internal val workBlue: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.link else Color(0xFF578AEB)
internal val workLine: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.borderL4 else Color(0xFFE5ECF7)
internal val workBase: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.bgBase else Color(0xFFF0F3FA)

@Composable
internal fun WorkHeading(title: String, subtitle: String, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = DshType.base16m.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
                color = workInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = DshType.xxxs11, color = workMuted)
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
    val usage = conversation.turns.lastOrNull { it.usage.cacheHitRate != null }?.usage
    val liveText = (conversation.turns.lastOrNull()?.blocks?.lastOrNull() as? Block.Text)?.takeIf { it.streaming }?.text
    val extra = ((liveText?.length ?: 0) + 2L) / 3L
    WorkContextCard(provider, model, meter, usage, window, parts, extra, estimated = conversation.contextEstimated)
}

@Composable
internal fun WorkContextCard(provider: String, model: String, meter: ContextMeter, usage: Usage?, window: Long,
                             parts: Map<String, Int>, extra: Long = 0, estimated: Boolean = false,
                             openModel: (() -> Unit)? = null) {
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
        ContextMap(parts, meter.tokens, window, extra)
    }
}

@Composable
internal fun RowScope.WorkMetric(label: String, value: String, fraction: Float, tint: Color) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = DshType.xxxs11, color = workMuted, fontWeight = FontWeight.SemiBold)
        Text(buildAnnotatedString {
            append(value.removeSuffix("%"))
            if (value.endsWith("%")) withStyle(SpanStyle(fontSize = 14.sp)) { append("%") }
        }, style = DshType.base16m.copy(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold),
            color = if (tint == sea) sea else workInk, maxLines = 1)
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(workLine)) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(tint.copy(alpha = .72f), CircleShape))
        }
    }
}

@Composable
internal fun workRouteSource(live: SessionLive, conversation: Conversation) = conversation.turns.lastOrNull().let { last ->
    remember(live.events.lastOrNull()?.seq, last?.key, live.sessionId) {
        live.events.asReversed().asSequence().takeWhile { it.type != "turn/start" }
            .filter { it.type == "assistant/message" && last != null && it.time >= last.startTime }
            .mapNotNull { it.data.o("message")?.o("source") }.firstOrNull()
            ?.takeUnless { live.hostId == null && retiredPhoneRoute(it.s("provider"), it.s("model")) }
    }
}

@Composable
internal fun WorkRoute(live: SessionLive, conversation: Conversation, detail: Boolean,
    providers: Map<String, String>, open: () -> Unit) {
    val last = conversation.turns.lastOrNull()
    val running = live.running && last?.status == TurnStatus.Running
    val route = workRouteSource(live, conversation)
    val provider = route?.s("provider")?.let { providers[it] ?: if (it.startsWith("deepseek-")) "DeepSeek" else null }
    val status = when (last?.status) {
        TurnStatus.Running -> R.string.work_active
        TurnStatus.Completed -> R.string.work_finished
        TurnStatus.Failed -> R.string.work_failed
        null -> R.string.work_none
        else -> R.string.work_stopped
    }
    val now = visibleClock(running)
    val elapsed = last?.let { turn -> (turn.endTime ?: now.takeIf { running })?.minus(turn.startTime)?.coerceAtLeast(0) }
    WorkCard(if (detail) Modifier else Modifier.pressable(open, Radius.lg)) {
        WorkRouteOverview(provider, status, running, live.assistantPreview != null, detail, last?.firstTokenLatencyMs, elapsed)
        if (detail) {
            Text(route?.s("model")?.takeIf { it.length <= 100 && !it.contains("://") } ?: stringResource(R.string.work_none),
                style = DshType.s14, color = Dsh.colors.labelSecondary)
            val events = remember(live.sessionId, last?.key, live.events.lastOrNull()?.seq) {
                live.events.asReversed().takeWhile { it.type != "turn/start" && last != null && it.time >= last.startTime }
                    .asReversed().filter { it.type in setOf("step/start", "assistant/message", "assistant/attempt") }
            }
            val starts = events.filter { it.type == "step/start" }.associate { it.data.i("step") to it.time }
            events.filter { it.type != "step/start" }.forEachIndexed { i, event ->
                val start = starts[event.data.i("step")]
                val first = event.data.l("firstTokenTime")
                val length = start?.let { event.time - it }?.takeIf { it > 0 }
                val wait = if (start != null && first != null && first in start..event.time) first - start else null
                val failed = event.type == "assistant/attempt" || event.data.b("interrupted") == true
                val label = stringResource(if (failed) R.string.work_stopped else R.string.work_finished)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("#" + (i + 1) + "  " + label, Modifier.weight(1f), style = DshType.xs13m)
                    Text(length?.let { Fmt.shortDuration(it) } ?: "—", style = DshType.xxs12m)
                }
                if (wait != null && length != null) {
                    androidx.compose.material3.LinearProgressIndicator(progress = { wait.toFloat() / length },
                        modifier = Modifier.fillMaxWidth(), color = Dsh.colors.link,
                        trackColor = Dsh.colors.selector, drawStopIndicator = {})
                    Text(stringResource(R.string.work_first) + "  " + Fmt.shortDuration(wait), style = DshType.xxs12)
                }
            }
            Text(stringResource(R.string.work_route_hint), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
        }
    }
}

@Composable
internal fun WorkRouteOverview(provider: String?, status: Int, running: Boolean, returning: Boolean,
                               detail: Boolean, first: Long?, elapsed: Long?) {
    val motion = rememberHomeMotion()
    val tint = workBlue
    val accent = when (status) {
        R.string.work_finished -> sea
        R.string.work_failed -> Dsh.colors.error
        R.string.work_active -> tint
        else -> workMuted
    }
    WorkTitle(R.drawable.dsw_globe_outline, stringResource(R.string.work_route)) {
        Box(Modifier.size(5.dp).background(accent, CircleShape))
        Text(stringResource(status), style = DshType.xxxs11, color = accent)
        if (!detail) DIcon(R.drawable.dsw_chevron_down_outline, Modifier.rotate(-90f), size = 12.dp, tint = workMuted)
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 80.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(62.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(48.dp).background(tint.copy(alpha = .11f), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                BuddyPortrait(BuddyStyle(BuddyRole.Ocean, BuddyHat.None, BuddyFace.Plain), Modifier.size(41.dp), active = motion && running)
            }
            Text(stringResource(R.string.w_dot), style = DshType.xxxs11, color = workMuted)
        }
        val pulse = if (motion && running) rememberInfiniteTransition(label = "request").animateFloat(0f, 1f,
            infiniteRepeatable(tween(1050, easing = LinearEasing)), label = "link") else null
        val path = remember { Path() }
        Canvas(Modifier.weight(.55f).height(60.dp).graphicsLayer {}) {
            path.apply {
                rewind()
                moveTo(0f, center.y - 8.dp.toPx())
                cubicTo(size.width * .42f, center.y - 8.dp.toPx(), size.width * .55f, center.y + 7.dp.toPx(), size.width, center.y + 7.dp.toPx())
            }
            // Use the pulse's frame instead of a separate 67 ms coroutine for the dashes.
            val phase = if (pulse != null) (android.os.SystemClock.uptimeMillis() % 700) / 700f else 0f
            drawPath(path, tint.copy(alpha = .5f), style = Stroke(1.3.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 5.dp.toPx()), -phase * 8.dp.toPx())))
            val p = pulse?.value?.let { if (returning) 1f - it else it } ?: .67f
            val at = Offset(size.width * p, center.y + (p * p * (3f - 2f * p) * 15f - 8f).dp.toPx())
            drawCircle(tint.copy(alpha = .12f), 6.dp.toPx(), at)
            if (returning || !running) drawCircle(accent, 3.dp.toPx(), at, style = Stroke(1.6.dp.toPx()))
            else drawCircle(tint, 2.5.dp.toPx(), at)
        }
        Row(Modifier.weight(1f).background(tint.copy(alpha = .08f), Radius.md).border(1.dp, tint.copy(alpha = .14f), Radius.md)
            .padding(horizontal = 8.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            DIcon(R.drawable.dsw_data_outline, size = 17.dp, tint = tint)
            Column(Modifier.weight(1f)) {
                Text(provider ?: "—", maxLines = 2, overflow = TextOverflow.Ellipsis, style = DshType.xxs12m, color = workInk)
                Text(stringResource(status), style = DshType.xxxs11, color = accent)
            }
            Box(Modifier.size(6.dp).background(accent, CircleShape))
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(workLine))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf(R.string.work_first to first, R.string.w_time to elapsed, R.string.work_redirect to null).forEach { (label, ms) ->
            Text(stringResource(label) + " " + (ms?.let { Fmt.shortDuration(it) } ?: "—"), style = DshType.xxxs11, color = workMuted)
        }
    }
}

@Composable
internal fun WorkTabs(labels: List<String>, selected: Int, modifier: Modifier, enabled: (Int) -> Boolean = { true },
    badge: (Int) -> String? = { null }, onSelect: (Int) -> Unit) {
    val c = Dsh.colors
    if (labels.isEmpty()) return
    val edges = jellyEdges(selected.coerceIn(labels.indices), rememberHomeMotion())
    val face = c.floating
    val count = labels.size
    Row(modifier.selectableGroup().clip(RoundedCornerShape(15.dp))
        .background(if (c.isDark) c.bgLayer3 else Color(0xFFE6EBF5)).padding(3.dp).drawBehind {
            val w = size.width / count
            val span = jellySpan(edges.start.value, edges.end.value, count,
                layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl)
            val x = span.left * w
            val radius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx())
            val tile = androidx.compose.ui.geometry.Size(span.width * w, size.height)
            drawRoundRect(Color(0x0D344E73), Offset(x, 2.dp.toPx()), tile, radius)
            drawRoundRect(face, Offset(x, 0f), tile, radius)
        }, verticalAlignment = Alignment.CenterVertically) {
        labels.forEachIndexed { i, label ->
            Row(Modifier.weight(1f).heightIn(min = if (count == 3) 39.dp else 34.dp).clip(Radius.md)
                .selectable(selected == i, enabled = enabled(i), role = Role.Tab, onClick = { onSelect(i) }),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                Text(label, Modifier.weight(1f, false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = if (count == 3) DshType.xs13m else DshType.xxxs11,
                    fontWeight = if (selected == i) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected == i) workBlue else workMuted)
                badge(i)?.let { value ->
                    val ink = if (i == 1) sea else workBlue
                    Text(value, Modifier.background(ink.copy(alpha = .13f), CircleShape).padding(horizontal = 5.dp, vertical = 1.dp),
                        style = DshType.xxxs11, color = ink)
                }
            }
        }
    }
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
    }
}
