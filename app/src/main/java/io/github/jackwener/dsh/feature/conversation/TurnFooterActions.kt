package io.github.jackwener.dsh.feature.conversation

import androidx.compose.ui.layout.Layout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import io.github.jackwener.dsh.core.designsystem.LocalWallInk
import io.github.jackwener.dsh.core.session.Usage
import io.github.jackwener.dsh.core.remote.DesktopStats
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.Constraints
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import io.github.jackwener.dsh.core.designsystem.pressable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.copyWithFeedback
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.Turn
import java.text.NumberFormat

/** The completed reply can span several adjacent assistant text blocks. */
internal fun finalReplyBlocks(turn: Turn): List<Block.Text> {
    if (turn.status == io.github.jackwener.dsh.core.session.TurnStatus.Running) return emptyList()
    val last = turn.blocks.indexOfLast { it !is Block.Compaction && it !is Block.Notice }
    if (last < 0 || turn.blocks[last] !is Block.Text) return emptyList()
    val reply = turn.blocks.subList(0, last + 1)
    return reply.subList(reply.indexOfLast { it !is Block.Text } + 1, reply.size).filterIsInstance<Block.Text>()
}

@Composable
internal fun ReplyTextActions(messageKey: String, readAloud: ReadAloud, copy: () -> String, speech: () -> String) {
    val colors = Dsh.colors
    val context = LocalContext.current
    var copied by remember(messageKey) { mutableStateOf(false) }
    val motion = rememberHomeMotion()
    val scale = remember { Animatable(1f) }
    LaunchedEffect(copied, motion) {
        scale.snapTo(1f)
        if (copied) {
            if (motion) {
                scale.animateTo(1.16f, tween(95))
                scale.animateTo(1f, tween(150))
            }
            delay(1100)
            copied = false
        }
    }
    IconBtn(if (copied) R.drawable.dsw_check_outline else R.drawable.dsw_copy_outline, {
        copied = copyWithFeedback(context, copy())
    }, modifier = Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value },
        size = 40.dp, iconSize = 17.dp, tint = if (copied) colors.success else ChatPalette.mutedInk,
        contentDescription = stringResource(if (copied) R.string.copied else R.string.reply_copy_full))
    ReadAloudButton(readAloud, messageKey, size = 40.dp, text = speech)
}

@Composable
internal fun ReplyActions(turn: Turn, metrics: ReplyMetrics, onFork: (() -> Unit)?, readAloud: ReadAloud, forkEnabled: Boolean = true) {
    val colors = Dsh.colors
    val context = LocalContext.current
    var menuOpen by rememberSaveable(turn.key) { mutableStateOf(false) }

    val motion = rememberHomeMotion()
    val reply = remember(turn) { finalReplyBlocks(turn) }
    Column(Modifier.fillMaxWidth()) {
        if (!metrics.usage.isEmpty) ReplyUsage(turn.key, metrics)
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            if (reply.isNotEmpty()) {
                ReplyTextActions(turn.key, readAloud,
                    copy = { reply.joinToString("\n\n") { replyTextForCopy(it.text) } }, speech = { replySpeech(turn) })
            }
            if (onFork != null) Box(contentAlignment = Alignment.Center) {
                IconBtn(R.drawable.dsw_ellipsis_outline, { menuOpen = true }, size = 40.dp, iconSize = 17.dp,
                    tint = ChatPalette.mutedInk, contentDescription = stringResource(R.string.reply_more))
                if (menuOpen) Popup(alignment = Alignment.BottomStart,
                    onDismissRequest = { menuOpen = false }, properties = PopupProperties(focusable = true)) {
                    val reveal = remember { Animatable(if (motion) 0f else 1f) }
                    LaunchedEffect(motion) {
                        if (motion) reveal.animateTo(1f, tween(420)) else reveal.snapTo(1f)
                    }
                    FilledTonalButton(
                        onClick = { menuOpen = false; onFork() },
                        modifier = Modifier.heightIn(min = 48.dp).graphicsLayer {
                            scaleX = .94f + .06f * reveal.value
                            scaleY = scaleX
                        }, enabled = forkEnabled, shape = CircleShape,
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = ChatPalette.title,
                            contentColor = colors.labelPrimary),
                        elevation = ButtonDefaults.filledTonalButtonElevation(defaultElevation = 3.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            DIcon(R.drawable.dsw_branch_outline, Modifier.drawWithContent {
                                clipRect(right = size.width * reveal.value) { this@drawWithContent.drawContent() }
                            }, size = 16.dp,
                                tint = androidx.compose.material3.LocalContentColor.current)
                            Text(stringResource(R.string.reply_branch_short), style = DshType.xs13m, maxLines = 1)
                        }
                    }
                }
            }
            turn.endTime?.let {
                Text(Fmt.stamp(context, it), Modifier.padding(start = 11.dp), style = ChatPalette.wallStyle(DshType.xxs12),
                    color = ChatPalette.mutedInk, maxLines = 1, softWrap = false)
            }
        }
    }
}

internal data class ReplyMetrics(
    val usage: Usage, val elapsed: Long?, val firstTokenLatencyMs: Long?,
    val rate: Double?, val approximate: Boolean, val calls: Int = 0, val tools: Int = 0,
    val firstTextLatencyMs: Long? = null,
)

internal val Turn.elapsedMs get() = endTime?.minus(user?.time ?: startTime)?.takeIf { it >= 0 }

internal fun Turn.metrics() = ReplyMetrics(usage, elapsedMs,
    firstTokenLatencyMs, outputTokensPerSecond, outputSpeedEstimated || outputSpeedPartial,
    firstTextLatencyMs = firstTextLatencyMs)

internal fun List<Turn>.combinedMetrics(): ReplyMetrics {
    val usage = fold(Usage()) { total, turn -> total + turn.usage }
    val timed = sumOf { it.timedTokens }
    return first().metrics().copy(usage = usage,
        elapsed = last().endTime?.let { sumOf { it.elapsedMs ?: 0L } },
        rate = sumOf { it.timedMillis }.takeIf { it > 0 }?.let { timed * 1000.0 / it },
        approximate = timed < usage.output || any { it.outputSpeedEstimated || it.outputSpeedPartial })
}

internal fun DesktopStats.metrics() = ReplyMetrics(usage.asUsage(),
    if (start != null && end != null && end >= start) end - start else null, latency?.takeIf { it >= 0 },
    if (ms >= 250 && timed in 1..usage.output) timed * 1000.0 / ms else null,
    estimated || partial || timed < usage.output, calls, tools)

@Composable
internal fun ReplyUsage(key: String, metrics: ReplyMetrics) {
    if (metrics.usage.isEmpty) return
    var open by rememberSaveable(key) { mutableStateOf(false) }
    ReplyUsageLine(metrics, Modifier.fillMaxWidth()) { open = true }
    if (open) ReplyUsageDialog(metrics) { open = false }
}

@Composable
private fun ReplyUsageLine(turn: ReplyMetrics, modifier: Modifier, onClick: () -> Unit) {
    val context = LocalContext.current
    val decimal = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
    val input = compactReplyTokens(turn.usage.input)
    val output = compactReplyTokens(turn.usage.output)
    val cache = turn.usage.displayHitRate()
    val cacheLabel = stringResource(R.string.usage_cache_hit)
    val speed = turn.formattedOutputRate(decimal)
    val elapsed = turn.elapsed
    val elapsedText = elapsed?.let {
        if (it < 60_000) "${decimal.format(it / 1_000.0)}s" else Fmt.duration(context, it)
    }
    val unknown = stringResource(R.string.reply_usage_unknown_short)
    val inputLabel = stringResource(R.string.usage_input)
    val outputLabel = stringResource(R.string.usage_output)
    val speedLabel = stringResource(R.string.reply_usage_output_rate)
    val speedDescription = speed?.let { stringResource(R.string.reply_usage_tokens_per_second, it) } ?: unknown
    val elapsedDescription = elapsed?.let { stringResource(R.string.run_elapsed, Fmt.duration(context, it)) }
    val summary = listOfNotNull("$inputLabel $input", "$outputLabel $output", "$speedLabel $speedDescription",
        "$cacheLabel $cache", elapsedDescription).joinToString("，")

    // Measure complete values once. In tight spaces leave lower-priority values in the detail dialog.
    Layout(modifier = modifier.heightIn(min = 34.dp).pressable(onClick, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp)
        .semantics(mergeDescendants = true) { contentDescription = summary }, content = {
        UsageMetric(R.drawable.dsw_upload_outline, input)
        UsageMetric(R.drawable.dsw_download_outline, output)
        UsageMetric(R.drawable.dsw_bolt_outline, speed?.let { "$it/s" } ?: unknown, accent = speed != null)
        UsageMetric(R.drawable.dsw_database_outline, cache)
        elapsedText?.let { UsageMetric(R.drawable.dsw_clock_outline, it) }
        DIcon(R.drawable.dsw_bolt_outline, size = 16.dp, tint = ChatPalette.usageIcon)
    }) { children, constraints ->
        val items = children.map { it.measure(Constraints()) }
        val width = constraints.maxWidth
        val widths = items.map { it.width }
        val chosen = footerSlots(widths, 4.dp.roundToPx(), width)
        val gap = ((width - chosen.sumOf { widths[it] }) / (chosen.size - 1).coerceAtLeast(1))
            .coerceIn(0, 14.dp.roundToPx())
        val height = chosen.maxOf { items[it].height }.coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            var x = 0
            for (slot in chosen) {
                val item = items[slot]
                item.placeRelative(x, (height - item.height) / 2)
                x += item.width + gap
            }
        }
    }
}

// Last slot is a compact button for the full breakdown. Input and output stay together.
internal fun footerSlots(widths: List<Int>, gap: Int, available: Int): List<Int> {
    val fallback = widths.lastIndex
    val all = (0 until fallback).toList()
    fun fits(slots: List<Int>) = slots.sumOf { widths[it] } + gap * (slots.size - 1) <= available
    return when {
        fits(all) -> all
        fallback >= 5 && fits(listOf(0, 1, 2, 3)) -> listOf(0, 1, 2, 3)
        fallback >= 4 && fits(listOf(2, 3)) -> listOf(2, 3)
        widths[2] <= available -> listOf(2)
        else -> listOf(fallback)
    }
}

@Composable
private fun UsageMetric(icon: Int, value: String, accent: Boolean = false) {
    Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(icon, size = 14.dp, tint = ChatPalette.usageIcon)
        Text(value, style = ChatPalette.wallStyle(if (accent) DshType.xxs12m else DshType.xxs12),
            color = LocalWallInk.current.body.takeOrElse { if (accent) Dsh.colors.labelPrimary else Dsh.colors.labelSecondary },
            maxLines = 1, softWrap = false)
    }
}

internal fun Turn.formattedOutputRate(format: NumberFormat): String? = metrics().formattedOutputRate(format)

internal fun ReplyMetrics.formattedOutputRate(format: NumberFormat): String? = rate?.let {
    val prefix = if (approximate) "≈" else ""
    prefix + format.format(it)
}

internal fun compactReplyTokens(tokens: Long): String {
    if (tokens < 1000) return tokens.toString()
    val number = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
    return when {
        tokens >= 999_950_000 -> number.format(tokens / 1_000_000_000.0) + "B"
        tokens >= 999_950 -> number.format(tokens / 1_000_000.0) + "M"
        else -> number.format(tokens / 1_000.0) + "K"
    }
}

internal fun Usage.displayHitRate(): String = cacheHitRate?.let {
    (if (cachePartial) "≈" else "") + NumberFormat.getPercentInstance().apply {
        maximumFractionDigits = 1
    }.format(it)
} ?: "?"

@Composable
private fun UsagePair(title: String, value: String, tint: Color = Dsh.colors.labelPrimary) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f), style = DshType.xs13, color = Dsh.colors.labelSecondary)
        Text(value, style = DshType.xs13m, color = tint)
    }
}

@Composable
private fun PerformanceMetric(title: String, value: String, modifier: Modifier) {
    val tint = Dsh.colors.labelPrimary
    Column(modifier.background(tint.copy(alpha = .065f), RoundedCornerShape(14.dp)).padding(10.dp)) {
        Text(title, style = DshType.xxs12, color = Dsh.colors.labelSecondary)
        Text(value, style = DshType.base16m, color = tint)
    }
}

@Composable
private fun ReplyUsageDialog(turn: ReplyMetrics, onDismiss: () -> Unit) {
    val usage = turn.usage
    val numbers = NumberFormat.getIntegerInstance()
    val rate = turn.formattedOutputRate(NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 })
    val elapsed = turn.elapsed
    val colors = Dsh.colors
    val cacheColor = if (colors.isDark) Color(0xFF62D8C0) else Color(0xFF087C69)
    val unknown = stringResource(R.string.reply_usage_unknown_short)
    val approx = if (usage.cachePartial) "≈" else ""
    DDialog(onDismiss, stringResource(R.string.reply_usage_details), buttons = {
        DButton(stringResource(R.string.close), onDismiss, variant = BtnVariant.Outline)
    }) {
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PerformanceMetric(stringResource(R.string.turn_speed), rate?.let { "$it t/s" } ?: unknown,
                    Modifier.weight(1f))
                PerformanceMetric(stringResource(R.string.timing_total), elapsed?.let(Fmt::shortDuration) ?: unknown,
                    Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            UsagePair(stringResource(R.string.turn_first_token), turn.firstTokenLatencyMs?.let(Fmt::shortDuration) ?: unknown)
            turn.firstTextLatencyMs?.let { UsagePair(stringResource(R.string.turn_first_text), Fmt.shortDuration(it)) }
            if (turn.calls > 0) UsagePair(stringResource(R.string.desktop_requests), numbers.format(turn.calls))
            if (turn.tools > 0) UsagePair(stringResource(R.string.desktop_tools), numbers.format(turn.tools))
        }
        Column {
            UsagePair(stringResource(R.string.turn_tokens), stringResource(R.string.turn_token_total, numbers.format(usage.total)))
            UsagePair(stringResource(R.string.usage_input), numbers.format(usage.input))
            UsagePair(stringResource(R.string.usage_output), numbers.format(usage.output))
            if (usage.reasoning > 0) UsagePair(stringResource(R.string.reply_usage_reasoning), numbers.format(usage.reasoning))
        }
        Column {
            UsagePair(stringResource(R.string.usage_cache_hit), usage.displayHitRate(), cacheColor)
            // Missing requests cannot be classified as cache misses.
            val reported = usage.cacheReportedInput
            if (reported > 0 && !usage.cachePartial) {
                Row(Modifier.fillMaxWidth().padding(vertical = 7.dp).height(7.dp)
                    .background(colors.labelSecondary.copy(alpha = .16f), CircleShape)) {
                    if (usage.cacheRead > 0) Spacer(Modifier.weight(usage.cacheRead.toFloat()).height(7.dp)
                        .background(cacheColor, CircleShape))
                    if (usage.cacheWrite > 0) Spacer(Modifier.weight(usage.cacheWrite.toFloat()).height(7.dp)
                        .background(colors.labelSecondary.copy(alpha = .65f), CircleShape))
                    if (usage.uncached > 0) Spacer(Modifier.weight(usage.uncached.toFloat()))
                }
            }
            UsagePair(stringResource(R.string.usage_cached), if (usage.cacheReported) approx + numbers.format(usage.cacheRead) else unknown)
            UsagePair(stringResource(R.string.reply_usage_cache_write), if (usage.cacheWriteReported) approx + numbers.format(usage.cacheWrite) else unknown)
            UsagePair(stringResource(R.string.reply_usage_uncached), if (usage.cacheReported && !usage.cachePartial) numbers.format(usage.uncached) else unknown)
        }
    }
}
