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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*
import kotlinx.coroutines.delay
import androidx.compose.ui.draw.rotate

@Composable
private fun WorkCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Dsh.colors.floating, Radius.lg)
        .border(1.dp, Dsh.colors.borderL4, Radius.lg).then(modifier).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
internal fun WorkContext(summary: String, meter: ContextMeter, conversation: Conversation, window: Long) {
    val usage = conversation.turns.lastOrNull { it.usage.cacheHitRate != null }?.usage
    val known = window > 0 && meter.tokens > 0
    WorkCard {
        Text(summary, style = DshType.s14m, color = Dsh.colors.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WorkMetric(stringResource(R.string.sd_context), if (known) "${meter.percent}%" else "—")
            WorkMetric(stringResource(R.string.work_cache), usage?.displayHitRate() ?: "—")
        }
        val filled = if (known) meter.fraction.coerceIn(0f, 1f) * 24 else 0f
        val ink = Dsh.colors.link
        val empty = Dsh.colors.selector
        Canvas(Modifier.fillMaxWidth().height(13.dp)) {
            val step = size.width / 24f
            val width = (step - 2.dp.toPx()).coerceAtLeast(1f)
            for (i in 0 until 24) {
                val start = Offset(step * i, 0f)
                val corner = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx())
                drawRoundRect(empty, start, androidx.compose.ui.geometry.Size(width, size.height), corner)
                val portion = (filled - i).coerceIn(0f, 1f)
                if (portion > 0f) drawRoundRect(ink, start, androidx.compose.ui.geometry.Size(width * portion, size.height), corner)
            }
        }
    }
}

@Composable
private fun RowScope.WorkMetric(label: String, value: String) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = DshType.xxs12, color = Dsh.colors.labelSecondary)
        Text(value, style = DshType.base16m, color = Dsh.colors.labelPrimary)
    }
}

@Composable
internal fun WorkRoute(live: SessionLive, conversation: Conversation, detail: Boolean,
    providers: Map<String, String>, open: () -> Unit) {
    val last = conversation.turns.lastOrNull()
    val running = live.running && last?.status == TurnStatus.Running
    val context = LocalContext.current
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.work_route), Modifier.weight(1f), style = DshType.s14m, color = Dsh.colors.labelPrimary)
            Text(stringResource(status), style = DshType.xxs12m, color = if (running) Dsh.colors.link else Dsh.colors.labelSecondary)
            if (!detail) DIcon(R.drawable.dsw_chevron_down_outline, Modifier.rotate(-90f), size = 15.dp, tint = Dsh.colors.labelSecondary)
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("SugarDot", style = DshType.s14m, color = Dsh.colors.link)
            val tint = Dsh.colors.link
            val pulse = if (motion && running) rememberInfiniteTransition(label = "request").animateFloat(0f, 1f,
                infiniteRepeatable(tween(1050, easing = LinearEasing)), label = "link") else null
            Canvas(Modifier.weight(1f).height(16.dp)) {
                drawLine(tint.copy(alpha = .45f), Offset(0f, center.y), Offset(size.width, center.y), 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
                drawCircle(tint, 3.dp.toPx(), Offset(size.width * (pulse?.value ?: 1f), center.y))
            }
            Text(provider ?: "—", Modifier.widthIn(max = 120.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = DshType.s14m, color = Dsh.colors.labelPrimary)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WorkMetric(stringResource(R.string.work_first), last?.firstTokenLatencyMs?.let { Fmt.shortDuration(it) } ?: "—")
            WorkMetric(stringResource(R.string.work_elapsed), elapsed?.let { Fmt.duration(context, it) } ?: "—")
            WorkMetric(stringResource(R.string.work_redirect), "—")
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
