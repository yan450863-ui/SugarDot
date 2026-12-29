package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*

internal class StreamNavigation {
    var locate: (() -> Unit)? = null
}

internal val LocalStreamNavigation = staticCompositionLocalOf<StreamNavigation?> { null }
internal val LocalStreamPhase = compositionLocalOf<StreamPhase?> { null }

@Composable
internal fun rememberStreamPhase(live: SessionLive, last: Turn?, connecting: Boolean): StreamPhase? {
    val event = streamPhase(live, last, connecting, System.currentTimeMillis()) ?: return null
    val start = remember(event.key) { event.started }
    return event.copy(started = start)
}

internal val StreamKind.icon: Int get() = when (this) {
    StreamKind.Think -> R.drawable.dsw_sparkle
    StreamKind.Shell -> R.drawable.sugar_command_symbol
    StreamKind.Tool -> R.drawable.dsw_settings_outline
    StreamKind.Connect -> R.drawable.dsw_refresh_outline
    StreamKind.Ask -> R.drawable.dsw_question_outline
    StreamKind.Problem -> R.drawable.dsw_warning_outline
    StreamKind.Reply -> R.drawable.dsw_edit_outline
    else -> R.drawable.dsw_clock_outline
}

@Composable
internal fun StreamKind.ink(): Color {
    val c = Dsh.colors
    return when (this) {
        StreamKind.Think -> if (c.isDark) Color(0xFFFFBA74) else Color(0xFFAB5A0C)
        StreamKind.Shell -> if (c.isDark) Color(0xFFC7AEFF) else Color(0xFF7151C4)
        StreamKind.Tool -> if (c.isDark) Color(0xFF86BDFF) else Color(0xFF226AC1)
        StreamKind.Problem -> c.error
        StreamKind.Ask, StreamKind.Silent, StreamKind.Connect -> c.warnLabel
        StreamKind.Reply -> if (c.isDark) Color(0xFF69D6BA) else Color(0xFF107B69)
        else -> if (c.isDark) Color(0xFFA7BBFF) else Color(0xFF415FB7)
    }
}

internal val StreamKind.shortLabel get() = when (this) {
    StreamKind.Think -> R.string.think
    StreamKind.Tool -> R.string.sugar_activity_tool
    StreamKind.Shell -> R.string.sugar_activity_command
    StreamKind.Ask -> R.string.stream_question
    StreamKind.Problem -> R.string.sugar_status_failed
    StreamKind.Reply -> R.string.stream_reply
    StreamKind.Connect -> R.string.stream_net
    StreamKind.Prepare -> R.string.stream_preparing
    else -> R.string.stream_pending
}

internal val StreamKind.moving get() = this == StreamKind.Think || this == StreamKind.Tool ||
    this == StreamKind.Shell || this == StreamKind.Wait || this == StreamKind.Prepare || this == StreamKind.Reply

// Read animation progress only while drawing. No per-frame list measure or layout.
@Composable
internal fun Modifier.stepGlow(kind: StreamKind?, active: Boolean = true): Modifier {
    if (!active || kind == null || !kind.moving) return this
    val tint = kind.ink()
    val wave = if (rememberHomeMotion()) rememberInfiniteTransition(label = "process-light").animateFloat(
        -0.45f, 1.45f, infiniteRepeatable(tween(2350, easing = LinearEasing)), label = "process-band"
    ) else null
    return drawWithCache {
        val radius = CornerRadius(12.dp.toPx())
        val band = Brush.horizontalGradient(listOf(Color.Transparent, tint.copy(alpha = .115f), Color.Transparent),
            startX = -size.width * .45f, endX = size.width * .45f)
        val shape = androidx.compose.ui.graphics.Path().apply {
            addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height, radius))
        }
        onDrawBehind {
            drawRoundRect(tint.copy(alpha = .06f), cornerRadius = radius)
            if (wave != null) {
                val dx = wave.value * size.width
                drawContext.canvas.save()
                drawContext.canvas.clipPath(shape)
                drawContext.canvas.translate(dx, 0f)
                drawRect(band, topLeft = Offset(-size.width * .46f, 0f), size = size)
                drawContext.canvas.restore()
            }
        }
    }
}

@Composable
internal fun phaseLabel(kind: StreamKind, live: SessionLive): String = stringResource(when (kind) {
    StreamKind.Think -> R.string.stream_think
    StreamKind.Tool -> R.string.stream_tool
    StreamKind.Shell -> R.string.stream_cmd
    StreamKind.Reply -> R.string.stream_reply
    StreamKind.Ask -> if (live.question != null) R.string.waiting_answer_inline else R.string.stream_ask
    StreamKind.Problem -> R.string.stream_issue
    StreamKind.Wait -> R.string.run_waiting_model
    StreamKind.Silent -> R.string.stream_silent
    StreamKind.Connect -> if (live.waitingForNetwork) R.string.stream_net else R.string.stream_connect
    StreamKind.Prepare -> if (live.startingEngine) R.string.stream_preparing else R.string.stream_retry
})

@Composable
internal fun phaseHint(kind: StreamKind, phase: StreamPhase, live: SessionLive, turn: Turn?, full: Boolean): String {
    val ctx = LocalContext.current
    val op = phase.activity.tool
    val last = turn?.takeIf { it.status == TurnStatus.Running }?.blocks?.lastOrNull()
    return when (kind) {
        StreamKind.Tool, StreamKind.Shell -> op?.let {
            val label = ctx.getString(ToolPresentation.info(it.name).activity.live)
            val detail = remember(ctx, it) { toolCaption(ctx, it) }
            if (kind == StreamKind.Shell) detail else listOf(label, detail).distinct().joinToString(" · ")
        }.orEmpty()
        StreamKind.Ask -> live.question?.questions?.firstOrNull()?.text ?: live.permission?.what
            ?: live.approval?.reason ?: stringResource(sessionActivityLabel(phase.activity))
        StreamKind.Think -> (last as? Block.Reasoning)?.text?.takeIf { live.assistantPreview == null }
            ?: if (full) stringResource(R.string.sugar_generating_organizing) else ""
        StreamKind.Problem -> (last as? Block.Tool)?.let { failureTextFor(it) } ?: ""
        StreamKind.Silent -> stringResource(R.string.run_waiting_model)
        StreamKind.Connect -> if (live.waitingForNetwork) stringResource(R.string.waiting_network) else ""
        StreamKind.Wait -> stringResource(if (last is Block.Tool) R.string.stream_wait_next else R.string.stream_wait)
        StreamKind.Prepare -> if (live.startingEngine) stringResource(R.string.preparing_turn) else ""
        StreamKind.Reply -> ""
    }
}

@Composable
internal fun StreamQuickBar(live: SessionLive, turn: Turn?, route: io.github.jackwener.dsh.core.capability.ScreenRoute) {
    val phase = LocalStreamPhase.current ?: return
    val navigation = LocalStreamNavigation.current
    val now = visibleClock(true)
    val kind = phase.shown(now)
    val hint = phaseHint(kind, phase, live, turn, false)
    val label = phaseLabel(kind, live)
    val detail = if (kind == StreamKind.Tool && route == io.github.jackwener.dsh.core.capability.ScreenRoute.Agent)
        stringResource(R.string.run_agent_screen, hint) else hint
    StreamStatusLine(kind, label, detail, phase.elapsed(now)) { navigation?.locate?.invoke() }
}

@Composable
internal fun StreamStatusLine(kind: StreamKind, label: String, detail: String, elapsed: Long?, locate: () -> Unit) {
    val tone = kind.ink()
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)
        .pressable(locate, Radius.lg, onClickLabel = stringResource(R.string.stream_locate))
        .heightIn(min = 44.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        DIcon(kind.icon, size = 16.dp, tint = tone)
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(label, style = DshType.xs13m, color = tone, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank() && detail != label) Text(detail, Modifier.weight(1f), style = DshType.xxs12,
                color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (elapsed != null) Text(Fmt.duration(LocalContext.current, elapsed),
            style = DshType.xxs12m, color = c.labelSecondary, maxLines = 1)
        DIcon(R.drawable.dsw_chevrons_up_down_outline, size = 14.dp, tint = c.labelTertiary)
    }
}
