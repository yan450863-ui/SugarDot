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
import kotlinx.coroutines.delay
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

private val magpieEase = CubicBezierEasing(.32f, .72f, 0f, 1f)
private val sea = Color(0xFF52A78F)
private val iris = Color(0xFF9B82CF)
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
internal fun WorkContext(provider: String, model: String, meter: ContextMeter, conversation: Conversation, window: Long) {
    val usage = conversation.turns.lastOrNull { it.usage.cacheHitRate != null }?.usage
    val known = window > 0 && meter.tokens > 0
    val fraction = meter.fraction.coerceIn(0f, 1f)
    WorkCard {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(6.dp).background(workBlue.copy(alpha = .7f), CircleShape))
                Text(provider, style = DshType.xxxs11, color = workMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(model, style = DshType.base16m, fontWeight = FontWeight.Bold, color = workInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(workLine))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            WorkMetric(stringResource(R.string.sd_context), if (known) meter.percent.toString() + "%" else "—", fraction, workBlue)
            WorkMetric(stringResource(R.string.work_cache), usage?.displayHitRate() ?: "—", usage?.cacheHitRate?.toFloat() ?: 0f, sea)
        }
        if (known) {
            Row(Modifier.fillMaxWidth().height(91.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                val small = fraction < .2f || fraction > .8f
                if (fraction > 0f) Area(fraction, stringResource(R.string.w_used), meter.percent, workBlue, small)
                if (fraction < 1f) Area(1f - fraction, stringResource(R.string.w_free), 100 - meter.percent, workMuted, small)
            }
            if (fraction < .2f || fraction > .8f) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.w_used) + "  " + meter.percent + "%", color = workBlue, style = DshType.xxxs11)
                Text(stringResource(R.string.w_free) + "  " + (100 - meter.percent) + "%", color = workMuted, style = DshType.xxxs11)
            }
        }
    }
}

@Composable
private fun RowScope.Area(weight: Float, label: String, percent: Int, tone: Color, small: Boolean) {
    val shape = RoundedCornerShape(9.dp)
    val animate = rememberHomeMotion()
    val blue = workBlue
    val enter = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(animate) {
        if (animate) enter.animateTo(1f, tween(380, if (tone == blue) 30 else 50, magpieEase)) else enter.snapTo(1f)
    }
    Column(Modifier.weight(weight).fillMaxHeight().graphicsLayer {
        alpha = enter.value
        scaleX = .94f + .06f * enter.value
        scaleY = scaleX
    }.background(tone.copy(alpha = if (tone == workMuted) .085f else .16f), shape)
        .border(1.dp, tone.copy(alpha = .11f), shape), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        if (!small) {
            Text(label, style = DshType.xxxs11, color = tone, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(percent.toString() + "%", style = DshType.base16m.copy(fontSize = 19.sp), color = tone, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun RowScope.WorkMetric(label: String, value: String, fraction: Float, tint: Color) {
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
internal fun WorkRoute(live: SessionLive, conversation: Conversation, detail: Boolean,
    providers: Map<String, String>, open: () -> Unit) {
    val last = conversation.turns.lastOrNull()
    val running = live.running && last?.status == TurnStatus.Running
    val route = remember(live.events.lastOrNull()?.seq, last?.key, live.sessionId) {
        live.events.asReversed().asSequence().takeWhile { it.type != "turn/start" }
            .filter { it.type == "assistant/message" && last != null && it.time >= last.startTime }
            .mapNotNull { it.data.o("message")?.o("source") }.firstOrNull()
    }
    val provider = route?.s("provider")?.let { providers[it] ?: if (it.startsWith("deepseek-")) "DeepSeek" else null }
    val status = when (last?.status) {
        TurnStatus.Running -> R.string.work_active
        TurnStatus.Completed -> R.string.work_finished
        TurnStatus.Failed -> R.string.work_failed
        null -> R.string.work_none
        else -> R.string.work_stopped
    }
    var now by remember(last?.key) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running, last?.key) { while (running) { now = System.currentTimeMillis(); delay(1000) } }
    val elapsed = last?.let { turn -> (turn.endTime ?: now.takeIf { running })?.minus(turn.startTime)?.coerceAtLeast(0) }
    val motion = rememberHomeMotion()
    WorkCard(if (detail) Modifier else Modifier.pressable(open, Radius.lg)) {
        val tint = workBlue
        val accent = when (last?.status) {
            TurnStatus.Completed -> sea
            TurnStatus.Failed -> Dsh.colors.error
            TurnStatus.Running -> tint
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
            val returning = live.assistantPreview != null
            val phase = remember { mutableFloatStateOf(0f) }
            LaunchedEffect(motion, running) {
                if (!motion || !running) { phase.floatValue = 0f; return@LaunchedEffect }
                while (true) {
                    phase.floatValue = (android.os.SystemClock.uptimeMillis() % 700) / 700f
                    delay(67)
                }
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
                drawPath(path, tint.copy(alpha = .5f), style = Stroke(1.3.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 5.dp.toPx()), -phase.floatValue * 8.dp.toPx())))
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
            listOf(R.string.work_first to last?.firstTokenLatencyMs, R.string.w_time to elapsed, R.string.work_redirect to null).forEach { (label, ms) ->
                Text(stringResource(label) + " " + (ms?.let { Fmt.shortDuration(it) } ?: "—"), style = DshType.xxxs11, color = workMuted)
            }
        }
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
internal fun WorkTabs(labels: List<String>, selected: Int, modifier: Modifier, enabled: (Int) -> Boolean = { true },
    badge: (Int) -> String? = { null }, onSelect: (Int) -> Unit) {
    val c = Dsh.colors
    val progress by animateFloatAsState(selected.toFloat(), if (rememberHomeMotion()) tween(300, easing = magpieEase) else snap(), label = "tab")
    val face = c.floating
    val count = labels.size
    Row(modifier.selectableGroup().clip(RoundedCornerShape(15.dp))
        .background(if (c.isDark) c.bgLayer3 else Color(0xFFE6EBF5)).padding(3.dp).drawBehind {
            val w = size.width / count
            val x = (if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) count - 1 - progress else progress) * w
            val radius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx())
            val tile = androidx.compose.ui.geometry.Size(w, size.height)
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

private data class Stage(val label: Int, val icon: Int, val ink: Color, val count: Int = 1, val tool: String? = null)

@Composable
internal fun WorkTrace(turn: Turn?, open: Boolean, toggle: () -> Unit) {
    val blue = workBlue
    val stages = remember(turn, blue) {
        buildList<Stage> {
            if (turn != null) add(Stage(R.string.w_request, R.drawable.dsw_flat_list_outline, blue))
            turn?.blocks?.forEach { block ->
                when (block) {
                    is Block.Reasoning -> if (lastOrNull()?.label != R.string.w_think) add(Stage(R.string.w_think, R.drawable.dsw_context_injection_outline, iris))
                    is Block.Tool -> {
                        val recent = lastOrNull()
                        if (recent != null && recent.tool == block.name) this[lastIndex] = recent.copy(count = recent.count + 1)
                        else add(Stage(R.string.w_tool, R.drawable.dsw_code_outline, sea, tool = block.name))
                    }
                    is Block.Text -> if (lastOrNull()?.label != R.string.w_reply) add(Stage(R.string.w_reply, R.drawable.dsw_new_chat_outline, blue))
                    else -> Unit
                }
            }
        }
    }
    val running = turn?.status == TurnStatus.Running
    val motion = rememberHomeMotion()
    WorkCard(Modifier.pressable(toggle, Radius.lg)) {
        WorkTitle(R.drawable.dsw_data_outline, stringResource(R.string.w_trace)) {
            Text(stringResource(R.string.w_turn), style = DshType.xxxs11, color = workMuted)
            DIcon(R.drawable.dsw_chevron_down_outline, Modifier.rotate(if (open) 180f else 0f), size = 13.dp, tint = workMuted)
        }
        if (stages.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            if (stages.size > 4) Text("+" + (stages.size - 4), color = workMuted, style = DshType.xxxs11)
            val recent = stages.takeLast(4)
            recent.forEachIndexed { i, stage ->
                val active = running && i == recent.lastIndex
                val glow = if (active && motion) rememberInfiniteTransition(label = "stage").animateFloat(.1f, .29f,
                    infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse") else null
                val arrival = remember { Animatable(1f) }
                LaunchedEffect(stages.size, i) {
                    if (active && motion) {
                        arrival.snapTo(0f)
                        arrival.animateTo(1f, tween(380, easing = magpieEase))
                    }
                }
                if (i != 0) Canvas(Modifier.weight(1f).height(22.dp)) {
                    drawLine(stage.ink.copy(alpha = .55f), Offset.Zero, Offset(size.width, 0f), 1.dp.toPx())
                    if (arrival.value < 1f) drawCircle(stage.ink, 2.dp.toPx(), Offset(size.width * arrival.value, 0f))
                }
                Column(Modifier.width(53.dp).graphicsLayer { alpha = arrival.value; scaleX = .94f + .06f * arrival.value; scaleY = scaleX },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.size(37.dp).background(stage.ink.copy(alpha = glow?.value ?: .11f), Radius.md), contentAlignment = Alignment.Center) {
                        DIcon(stage.icon, size = 19.dp, tint = stage.ink)
                    }
                    Text(stringResource(stage.label) + if (stage.count > 1) " ×" + stage.count else "", color = workInk,
                        style = DshType.xxxs11, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(workLine))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.size(6.dp).background(stages.lastOrNull()?.ink ?: workMuted, CircleShape))
            Text(stringResource(when (turn?.status) {
                TurnStatus.Running -> R.string.work_active
                TurnStatus.Completed -> R.string.work_finished
                TurnStatus.Failed -> R.string.work_failed
                null -> R.string.work_none
                else -> R.string.work_stopped
            }), Modifier.weight(1f), color = workMuted, style = DshType.xxxs11)
            turn?.endTime?.let { Text(Fmt.shortDuration((it - turn.startTime).coerceAtLeast(0)), style = DshType.xxxs11, color = workMuted) }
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
internal fun WorkEnvironment(host: String, directory: String, external: String?) {
    WorkCard {
        WorkTitle(R.drawable.dsw_settings_outline, stringResource(R.string.header_workspace))
        Row(Modifier.fillMaxWidth().background(workBase.copy(alpha = .68f), Radius.md).padding(8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(Triple(host, R.string.header_host, R.drawable.dsw_workspace_tree_outline),
                Triple(directory, R.string.w_workspace, R.drawable.dsw_folder_open_outline)).forEachIndexed { i, (name, caption, icon) ->
                if (i > 0) {
                    Box(Modifier.width(20.dp).height(1.dp).background(workBlue.copy(alpha = .35f)), contentAlignment = Alignment.Center) {
                        Box(Modifier.requiredSize(5.dp).background(workBlue, CircleShape))
                    }
                }
                val color = if (i == 0) sea else workBlue
                Box(Modifier.size(30.dp).background(color.copy(alpha = .1f), Radius.md), contentAlignment = Alignment.Center) {
                    DIcon(icon, size = 16.dp, tint = color)
                }
                Column(Modifier.weight(1f)) {
                    Text(name, style = DshType.xxs12m, color = workInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(caption), style = DshType.xxxs11, color = workMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(stringResource(R.string.w_external), style = DshType.xxxs11, color = workMuted)
            Text(external ?: stringResource(R.string.w_unbound), Modifier.weight(1f), style = DshType.xxxs11,
                textAlign = androidx.compose.ui.text.style.TextAlign.End, color = if (external == null) workMuted else sea,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
