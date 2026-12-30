package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*

internal enum class ProcessKind(val label: Int, val icon: Int, val light: Color, val dark: Color) {
    Thought(R.string.process_thought_count, R.drawable.dsw_think_outline, Color(0xff703df4), Color(0xffbc92ff)),
    Command(R.string.process_command_count, R.drawable.sugar_command_symbol, Color(0xff135bf2), Color(0xff75a5ff)),
    Tool(R.string.process_tool_count, R.drawable.dsw_settings_outline, Color(0xffc63d00), Color(0xffff8549));

    @Composable fun tone() = if (Dsh.colors.isDark) dark else light
}

internal val SugarActivity.processKind get() = when (this) {
    SugarActivity.Thinking -> ProcessKind.Thought
    SugarActivity.Command -> ProcessKind.Command
    else -> ProcessKind.Tool
}

internal data class ProcessPreview(val counts: List<Int>, val recent: List<Block>, val active: Block?)

internal fun processPreview(process: List<Block>, activity: SessionActivityKind?): ProcessPreview {
    val counts = MutableList(ProcessKind.entries.size) { 0 }
    val recent = ArrayDeque<Block>(2)
    var active: Block? = null
    for (block in process) {
        if (block !is Block.Tool && block !is Block.Reasoning) continue
        val kind = block.sugarActivity()?.processKind ?: continue
        counts[kind.ordinal]++
        when {
            block is Block.Tool && block.state == ToolState.Running -> active = block
            block is Block.Reasoning && block === process.last() && activity == SessionActivityKind.Thinking -> active = block
            else -> {
                if (recent.size == 2) recent.removeFirst()
                recent.addLast(block)
            }
        }
    }
    return ProcessPreview(counts, recent, active)
}

@Composable
internal fun ProcessGlyph(icon: Int, color: Color, pulse: Boolean = false) {
    val alpha = if (pulse && rememberHomeMotion()) rememberInfiniteTransition(label = "step").animateFloat(
        .58f, 1f, infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "pulse") else null
    DIcon(icon, modifier = Modifier.graphicsLayer { this.alpha = alpha?.value ?: 1f }, size = 16.dp, tint = color)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProcessCounters(counts: List<Int>) {
    FlowRow(Modifier.fillMaxWidth().padding(bottom = 3.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ProcessKind.entries.forEach { kind ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ProcessGlyph(kind.icon, kind.tone())
                Text(stringResource(kind.label), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
                Text(counts[kind.ordinal].toString(), style = DshType.xxs12m, color = Dsh.colors.labelPrimary)
            }
        }
    }
}

@Composable
private fun stepText(block: Block, active: Boolean): String {
    val context = LocalContext.current
    return remember(context, block, active) {
        when (block) {
            is Block.Reasoning -> block.text.trim().trimStart('#', '*', ' ')
            is Block.Tool -> {
                val info = ToolPresentation.info(block.name)
                val issue = ToolPresentation.issueLabel(block.state)
                when {
                    issue != null -> context.getString(issue) + " · " + context.getString(info.title)
                    active && info.body == BodyKind.Terminal -> TurnCommandResult.from(block).command
                    else -> ToolPresentation.summary(context, block)?.takeIf { it.isNotBlank() } ?: context.getString(info.title)
                }
            }
            else -> ""
        }
    }
}

@Composable
internal fun ProcessPreviewRows(preview: ProcessPreview) {
    for (step in preview.recent) {
        val kind = step.sugarActivity()?.processKind ?: continue
        val elapsed = when (step) {
            is Block.Reasoning -> step.durationMs
            is Block.Tool -> step.endTime?.minus(step.startTime)
            else -> null
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ProcessGlyph(kind.icon, kind.tone())
            Text(stringResource(kind.label), style = DshType.xs13m, color = kind.tone())
            Text(stepText(step, false), Modifier.weight(1f), style = DshType.xs13,
                color = if (step is Block.Tool && step.state == ToolState.Error) Dsh.colors.error else Dsh.colors.labelSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (elapsed != null && elapsed >= 0) Text(Fmt.shortDuration(elapsed), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
        }
    }
    val step = preview.active ?: return
    val kind = step.sugarActivity()?.processKind ?: return
    val tone = kind.tone()
    val motion = rememberHomeMotion()
    val shine = if (motion) rememberInfiniteTransition(label = "live").animateFloat(-1f, 1f,
        infiniteRepeatable(tween(3200, easing = LinearEasing)), label = "shine") else null
    Column(Modifier.fillMaxWidth().clip(Radius.md).background(tone.copy(alpha = .07f)).drawBehind {
        if (shine != null) {
            val left = size.width * shine.value
            drawRect(Brush.linearGradient(listOf(Color.Transparent, tone.copy(alpha = .10f), Color.Transparent),
                Offset(left, 0f), Offset(left + size.width, size.height * .3f)))
        }
    }.padding(horizontal = 10.dp, vertical = 7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ProcessGlyph(kind.icon, tone)
            Text(stringResource(kind.label), style = DshType.xs13m, color = tone)
        }
        key(step.key) { LiveSubtitle(stepText(step, true), motion) }
    }
}

/** Only measured overflow moves. A new step cancels the previous animation. */
@Composable
private fun LiveSubtitle(text: String, motion: Boolean) {
    val scroll = rememberScrollState()
    val limit = with(LocalDensity.current) { (19.sp.roundToPx() * 3).toDp() }
    val bottom = scroll.maxValue
    LaunchedEffect(bottom, motion) {
        if (bottom <= 0 || bottom == Int.MAX_VALUE) return@LaunchedEffect
        if (motion) scroll.animateScrollTo(bottom, tween(650, easing = LinearEasing))
        else scroll.scrollTo(bottom)
    }
    Text(text.takeLast(4096), Modifier.padding(start = 22.dp, top = 2.dp).heightIn(max = limit)
        .verticalScroll(scroll, enabled = false), style = DshType.xs13.copy(lineHeight = 19.sp), color = Dsh.colors.labelPrimary)
}
