package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.horizontalScroll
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
import io.github.jackwener.dsh.core.session.Usage
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Surface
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
import io.github.jackwener.dsh.core.designsystem.copyText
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
internal fun ReplyActions(turn: Turn, onFork: (() -> Unit)?, readAloud: ReadAloud, forkEnabled: Boolean = true) {
    val colors = Dsh.colors
    val context = LocalContext.current
    var usageOpen by rememberSaveable(turn.key) { mutableStateOf(false) }
    var menuOpen by rememberSaveable(turn.key) { mutableStateOf(false) }

    var copied by remember(turn.key) { mutableStateOf(false) }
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
    Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f, fill = false), verticalAlignment = Alignment.CenterVertically) {
        val reply = finalReplyBlocks(turn)
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        if (reply.isNotEmpty()) {
            IconBtn(if (copied) R.drawable.dsw_check_outline else R.drawable.dsw_copy_outline, {
                val text = reply.joinToString("\n\n") { replyTextForCopy(it.text) }
                copied = try {
                    copyText(context, text)
                    true
                } catch (_: RuntimeException) {
                    android.widget.Toast.makeText(context, R.string.turn_copy_failed, android.widget.Toast.LENGTH_SHORT).show()
                    false
                }
            }, modifier = Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value },
                size = 40.dp, iconSize = 16.dp, tint = if (copied) colors.success else colors.labelSecondary,
                contentDescription = stringResource(if (copied) R.string.copied else R.string.reply_copy_full))
        }
        }
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            if (reply.isNotEmpty()) ReadAloudButton(readAloud, turn.key, size = 40.dp) { replySpeech(turn) }
        }
        Box(Modifier.width(72.dp).height(40.dp), contentAlignment = Alignment.Center) {
            turn.endTime?.let {
            Text(Fmt.stamp(context, it), style = DshType.xxxs11,
                color = ChatPalette.mutedInk, maxLines = 1, softWrap = false)
            }
        }
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            if (onFork != null) IconBtn(R.drawable.dsw_ellipsis_outline, { menuOpen = true }, size = 40.dp, iconSize = 17.dp,
                tint = colors.labelSecondary, contentDescription = stringResource(R.string.reply_more))
            if (onFork != null && menuOpen) Popup(alignment = Alignment.BottomStart,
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
        }
        if (!turn.usage.isEmpty) {
            ReplyUsageLine(turn, Modifier.weight(1f).padding(start = 8.dp), alignEnd = true) { usageOpen = true }
        }
    }
    if (usageOpen) ReplyUsageDialog(turn) { usageOpen = false }
}

@Composable
private fun ReplyUsageLine(turn: Turn, modifier: Modifier, alignEnd: Boolean = false, onClick: () -> Unit) {
    val context = LocalContext.current
    val decimal = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
    val input = compactReplyTokens(turn.usage.input)
    val output = compactReplyTokens(turn.usage.output)
    val speed = turn.formattedOutputRate(decimal)
    val elapsed = turn.endTime?.let { (it - (turn.user?.time ?: turn.startTime)).coerceAtLeast(0L) }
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
        elapsedDescription).joinToString("，")

    Surface(onClick = onClick, modifier = modifier.heightIn(min = 40.dp), shape = RoundedCornerShape(10.dp), color = Color.Transparent,
        contentColor = ChatPalette.usageInk) {
        Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = summary },
                horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                UsageMetric(R.drawable.dsw_upload_outline, input)
                UsageMetric(R.drawable.dsw_download_outline, output)
                UsageMetric(R.drawable.dsw_bolt_outline, speed?.let { "$it/s" } ?: unknown, accent = speed != null)
                elapsedText?.let { UsageMetric(R.drawable.dsw_clock_outline, it) }
            }
        }
    }
}

@Composable
private fun UsageMetric(icon: Int, value: String, accent: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(icon, size = 12.dp, tint = ChatPalette.usageIcon)
        Text(value, style = if (accent) DshType.xxs12m else DshType.xxxs11,
            color = if (accent) Dsh.colors.brandPrimary else ChatPalette.usageInk, maxLines = 1, softWrap = false)
    }
}

internal fun Turn.formattedOutputRate(format: NumberFormat): String? = outputTokensPerSecond?.let {
    val prefix = if (outputSpeedEstimated || outputSpeedPartial) "≈" else ""
    prefix + format.format(it)
}

private fun compactReplyTokens(tokens: Long): String {
    if (tokens < 1000) return tokens.toString()
    val millions = tokens >= 999_950
    val number = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
    return number.format(tokens / if (millions) 1_000_000.0 else 1_000.0) + if (millions) "M" else "K"
}

internal fun Usage.displayHitRate(): String = cacheHitRate?.let {
    (if (cachePartial) "≈" else "") + NumberFormat.getPercentInstance().apply {
        maximumFractionDigits = 1
    }.format(it)
} ?: "—"

@Composable
private fun UsagePair(title: String, value: String, tint: Color = Dsh.colors.labelPrimary) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f), style = DshType.xs13, color = Dsh.colors.labelSecondary)
        Text(value, style = DshType.xs13m, color = tint)
    }
}

@Composable
private fun PerformanceMetric(title: String, value: String, tint: Color, modifier: Modifier) {
    Column(modifier.background(tint.copy(alpha = .065f), RoundedCornerShape(14.dp)).padding(10.dp)) {
        Text(title, style = DshType.xxs12, color = Dsh.colors.labelSecondary)
        Text(value, style = DshType.base16m, color = tint)
    }
}

@Composable
private fun ReplyUsageDialog(turn: Turn, onDismiss: () -> Unit) {
    val usage = turn.usage
    val numbers = NumberFormat.getIntegerInstance()
    val rate = turn.formattedOutputRate(NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 })
    val elapsed = turn.endTime?.minus(turn.user?.time ?: turn.startTime)?.takeIf { it >= 0 }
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
                    colors.brandPrimary, Modifier.weight(1f))
                PerformanceMetric(stringResource(R.string.timing_total), elapsed?.let(Fmt::shortDuration) ?: unknown,
                    colors.labelPrimary, Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            UsagePair(stringResource(R.string.turn_first_token), turn.firstTokenLatencyMs?.let(Fmt::shortDuration) ?: unknown)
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
                        .background(colors.brandPrimary.copy(alpha = .55f), CircleShape))
                    if (usage.uncached > 0) Spacer(Modifier.weight(usage.uncached.toFloat()))
                }
            }
            UsagePair(stringResource(R.string.usage_cached), if (usage.cacheReported) approx + numbers.format(usage.cacheRead) else unknown)
            UsagePair(stringResource(R.string.reply_usage_cache_write), if (usage.cacheWriteReported) approx + numbers.format(usage.cacheWrite) else unknown)
            UsagePair(stringResource(R.string.reply_usage_uncached), if (usage.cacheReported && !usage.cachePartial) numbers.format(usage.uncached) else unknown)
        }
    }
}
