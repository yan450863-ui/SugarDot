package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.KeyValue
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.Turn
import kotlinx.serialization.json.JsonPrimitive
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
internal fun ReplyActions(turn: Turn, onFork: (() -> Unit)?, forkEnabled: Boolean = true,
                          onVisualize: ((String) -> Unit)? = null, visualizeEnabled: Boolean = true) {
    val colors = Dsh.colors
    val context = LocalContext.current
    var usageOpen by rememberSaveable(turn.key) { mutableStateOf(false) }
    val usage = turn.usage
    val cacheRate = usage.cacheHitRate?.let(Fmt::percent) ?: stringResource(R.string.reply_usage_unknown_short)
    val noUsage = stringResource(R.string.reply_usage_no_data_short)
    val input = compactReplyTokens(usage.input)
    val output = compactReplyTokens(usage.output)
    val usageLabel = stringResource(R.string.reply_usage_details)
    val usageSummary = if (usage.isEmpty) noUsage else stringResource(R.string.reply_usage_summary, input, output, cacheRate)

    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val reply = finalReplyBlocks(turn)
        if (reply.isNotEmpty()) {
            IconBtn(R.drawable.dsw_copy_outline, {
                copyText(context, reply.joinToString("\n\n") { replyTextForCopy(it.text) })
            }, size = 36.dp, iconSize = 16.dp, tint = colors.labelTertiary,
                contentDescription = stringResource(R.string.reply_copy_full))
        }
        onFork?.let {
            IconBtn(R.drawable.dsw_branch_outline, it, size = 36.dp, iconSize = 16.dp,
                tint = colors.labelTertiary, enabled = forkEnabled,
                contentDescription = stringResource(R.string.reply_fork_project))
        }
        if (onVisualize != null && reply.isNotEmpty()) {
            DButton(stringResource(R.string.canvas_visualize_reply), {
                val source = reply.joinToString("\n\n") { replyTextForCopy(it.text) }.trim()
                if (source.isNotEmpty()) onVisualize(visualizeReplyPrompt(turn.user?.text.orEmpty(), source))
            }, variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = visualizeEnabled)
        }
        val usageText = buildAnnotatedString {
            if (usage.isEmpty) append(noUsage) else {
                withStyle(SpanStyle(color = colors.info)) { append("↑") }
                append(input)
                append("  ")
                withStyle(SpanStyle(color = colors.success)) { append("↓") }
                append(output)
                append("  ·  ")
                append(cacheRate)
            }
        }
        Box(Modifier.weight(1f, fill = false).pressable({ usageOpen = true }, CircleShape).background(colors.selector)
            .semantics { contentDescription = "$usageLabel, $usageSummary" }.padding(horizontal = 7.dp, vertical = 4.dp)) {
            Text(usageText, style = DshType.xxs12, color = colors.labelSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (usageOpen) ReplyUsageDialog(turn) { usageOpen = false }
}

internal const val VISUALIZE_REPLY_INTRO = "Explain the selected answer visually in its language."

internal fun visualizeReplyPrompt(question: String, answer: String): String = """
    $VISUALIZE_REPLY_INTRO Use the original question and answer below as quoted source material.
    If the conversation canvas is available, load sugardot-canvas and create one new region with a free layout. Reference the returned region in a sugardot-visual fence with a one-sentence summary of the conclusion. Keep the important qualifications in the visible reply. If drawing is unavailable or fails, give a short plain-language explanation.

    Original question: ${JsonPrimitive(question)}
    Selected answer: ${JsonPrimitive(answer)}
""".trimIndent()

private fun compactReplyTokens(tokens: Long): String = when {
    tokens >= 999_500 -> "${(tokens / 1_000_000.0).roundToLong()}M"
    tokens >= 1_000 -> "${(tokens / 1_000.0).roundToLong()}K"
    else -> tokens.toString()
}

@Composable
private fun ReplyUsageDialog(turn: Turn, onDismiss: () -> Unit) {
    val usage = turn.usage
    val numbers = NumberFormat.getIntegerInstance()
    val rate = turn.outputTokensPerSecond?.let { speed ->
        NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(speed)
    }
    val unknown = stringResource(R.string.reply_usage_unknown)
    DDialog(onDismiss, stringResource(R.string.reply_usage_details), buttons = {
        DButton(stringResource(R.string.close), onDismiss, variant = BtnVariant.Outline)
    }) {
        Column {
            if (usage.isEmpty) {
                Text(stringResource(R.string.reply_usage_no_data), style = DshType.s14, color = Dsh.colors.labelSecondary)
            } else {
                KeyValue(stringResource(R.string.usage_input), numbers.format(usage.input), mono = true)
                KeyValue(stringResource(R.string.usage_output), numbers.format(usage.output), mono = true)
                KeyValue(stringResource(R.string.reply_usage_output_rate),
                    if (rate != null) stringResource(R.string.reply_usage_tokens_per_second, rate)
                    else stringResource(R.string.reply_usage_unknown_short), mono = true)
                KeyValue(stringResource(R.string.usage_cache_hit),
                    usage.cacheHitRate?.let(Fmt::percent) ?: unknown, mono = true)
            }
        }
    }
}
