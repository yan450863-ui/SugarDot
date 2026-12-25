package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import io.github.jackwener.dsh.core.designsystem.KeyValue
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.Turn
import java.text.NumberFormat
import kotlin.math.roundToLong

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

    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        val reply = finalReplyBlocks(turn)
        if (reply.isNotEmpty()) {
            IconBtn(R.drawable.dsw_copy_outline, {
                copyText(context, reply.joinToString("\n\n") { replyTextForCopy(it.text) })
            }, size = 32.dp, iconSize = 15.dp, tint = colors.labelSecondary,
                contentDescription = stringResource(R.string.reply_copy_full))
            ReadAloudButton(readAloud, turn.key, size = 32.dp) { replySpeech(turn) }
        }
        if (onFork != null) Box {
            IconBtn(R.drawable.dsw_ellipsis_outline, { menuOpen = true }, size = 32.dp, iconSize = 17.dp,
                tint = colors.labelSecondary, contentDescription = stringResource(R.string.reply_more))
            if (menuOpen) Popup(alignment = Alignment.BottomStart,
                onDismissRequest = { menuOpen = false }, properties = PopupProperties(focusable = true)) {
                FilledTonalButton(
                    onClick = { menuOpen = false; onFork() },
                    modifier = Modifier.heightIn(min = 48.dp), enabled = forkEnabled, shape = CircleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = ChatPalette.title,
                        contentColor = colors.labelPrimary),
                    elevation = ButtonDefaults.filledTonalButtonElevation(defaultElevation = 3.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        DIcon(R.drawable.dsw_branch_outline, size = 16.dp,
                            tint = androidx.compose.material3.LocalContentColor.current)
                        Text(stringResource(R.string.reply_branch_short), style = DshType.xs13m, maxLines = 1)
                    }
                }
            }
        }
        if (!turn.usage.isEmpty) {
            ReplyUsageLine(turn, Modifier.weight(1f, fill = false).padding(start = 4.dp)) { usageOpen = true }
        }
        turn.endTime?.let {
            Text(Fmt.stamp(context, it), Modifier.padding(start = 5.dp), style = DshType.xxxs11,
                color = ChatPalette.mutedInk, maxLines = 1, softWrap = false)
        }
    }
    if (usageOpen) ReplyUsageDialog(turn) { usageOpen = false }
}

@Composable
private fun ReplyUsageLine(turn: Turn, modifier: Modifier, onClick: () -> Unit) {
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

    Surface(onClick = onClick, modifier = modifier, shape = CircleShape, color = Color.Transparent,
        contentColor = ChatPalette.usageInk) {
        Box(Modifier.horizontalScroll(rememberScrollState())) {
            Row(Modifier.clearAndSetSemantics { contentDescription = summary },
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                UsageMetric(R.drawable.dsw_upload_outline, input)
                UsageMetric(R.drawable.dsw_download_outline, output)
                UsageMetric(R.drawable.dsw_bolt_outline, speed?.let { "$it/s" } ?: unknown)
                elapsedText?.let { UsageMetric(R.drawable.dsw_clock_outline, it) }
            }
        }
    }
}

@Composable
private fun UsageMetric(icon: Int, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(icon, size = 12.dp, tint = ChatPalette.usageIcon)
        Text(value, style = DshType.xxxs11, maxLines = 1, softWrap = false)
    }
}

private fun Turn.formattedOutputRate(format: NumberFormat): String? = outputTokensPerSecond?.let {
    val prefix = if (outputSpeedEstimated || outputSpeedPartial) "≈" else ""
    prefix + format.format(it)
}

private fun compactReplyTokens(tokens: Long): String = when {
    tokens >= 999_500 -> "${(tokens / 1_000_000.0).roundToLong()}M"
    tokens >= 1_000 -> "${(tokens / 1_000.0).roundToLong()}K"
    else -> tokens.toString()
}

@Composable
private fun ReplyUsageDialog(turn: Turn, onDismiss: () -> Unit) {
    val usage = turn.usage
    val numbers = NumberFormat.getIntegerInstance()
    val rate = turn.formattedOutputRate(NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 })
    val unknown = stringResource(R.string.reply_usage_unknown)
    DDialog(onDismiss, stringResource(R.string.reply_usage_details), buttons = {
        DButton(stringResource(R.string.close), onDismiss, variant = BtnVariant.Outline)
    }) {
        Column {
            if (usage.isEmpty) {
                Text(stringResource(R.string.reply_usage_no_data), style = DshType.s14, color = Dsh.colors.labelSecondary)
            } else {
                KeyValue(stringResource(R.string.usage_input), numbers.format(usage.input), mono = true)
                if (usage.cacheReported && !usage.cachePartial) {
                    KeyValue(stringResource(R.string.reply_usage_uncached), numbers.format(usage.uncached), mono = true)
                    KeyValue(stringResource(R.string.usage_cached), numbers.format(usage.cacheRead), mono = true)
                }
                if (usage.cacheWriteReported && usage.cacheWrite > 0) {
                    KeyValue(stringResource(R.string.reply_usage_cache_write), numbers.format(usage.cacheWrite), mono = true)
                }
                KeyValue(stringResource(R.string.usage_output), numbers.format(usage.output), mono = true)
                if (usage.reasoning > 0) {
                    KeyValue(stringResource(R.string.reply_usage_reasoning), numbers.format(usage.reasoning), mono = true)
                }
                KeyValue(stringResource(R.string.reply_usage_output_rate),
                    if (rate != null) stringResource(R.string.reply_usage_tokens_per_second, rate)
                    else stringResource(R.string.reply_usage_unknown_short), mono = true)
                if (turn.outputSpeedEstimated) {
                    Text(stringResource(R.string.reply_speed_estimate), style = DshType.xs13, color = Dsh.colors.labelSecondary)
                }
                if (turn.outputSpeedPartial || (rate == null && usage.output > 0)) {
                    Text(stringResource(if (rate == null) R.string.reply_speed_missing else R.string.reply_speed_partial),
                        style = DshType.xs13, color = Dsh.colors.labelSecondary)
                }
                val hit = usage.cacheHitRate?.let(Fmt::percent) ?: unknown
                KeyValue(stringResource(R.string.usage_cache_hit), if (usage.cachePartial)
                    stringResource(R.string.reply_usage_partial_short, hit) else hit, mono = true)
                if (usage.cachePartial) {
                    Text(stringResource(R.string.reply_usage_partial, usage.missingCacheReports), style = DshType.xs13)
                }
            }
        }
    }
}
