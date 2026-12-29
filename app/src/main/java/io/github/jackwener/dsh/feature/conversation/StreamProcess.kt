package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.ShotStore
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*
import io.github.jackwener.dsh.core.workspace.WorkspaceChangeSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal fun toolCaption(context: Context, tool: Block.Tool): String {
    val title = context.getString(ToolPresentation.info(tool.name).title)
    return if (tool.isShell) TurnCommandResult.from(tool).command.ifBlank { title }
    else ToolPresentation.summary(context, tool)?.takeIf(String::isNotBlank) ?: title
}

@Composable
internal fun failureTextFor(t: Block.Tool): String {
    val code = if (t.isShell) remember(t) { TurnCommandResult.from(t) } else null
    if (code?.state == TurnCommandState.TIMED_OUT) return stringResource(R.string.stream_timed_out)
    val msg = remember(t) { shortFailure(t.error) }
    return msg ?: code?.exitCode?.let { "exit $it" } ?:
        stringResource(ToolPresentation.issueLabel(t.state) ?: R.string.sugar_status_failed)
}

private fun Block.Tool.kind(): StreamKind = when {
    isShell -> StreamKind.Shell
    ToolPresentation.info(name).body == BodyKind.Question -> StreamKind.Ask
    else -> StreamKind.Tool
}

private val Block.Tool.problem: Boolean get() = state == ToolState.Error ||
    state == ToolState.Rejected || state == ToolState.Stopped

private val Block.duration: Long? get() = when (this) {
    is Block.Tool -> endTime?.minus(startTime)?.takeIf { it >= 0 }
    is Block.Reasoning -> durationMs
    else -> null
}

@Composable
internal fun Elapsed(ms: Long?, ink: Color = Dsh.colors.labelSecondary) {
    Text(ms?.let(Fmt::shortDuration) ?: "—", style = DshType.xxs12, color = ink, maxLines = 1)
}

@Composable
internal fun Mark(kind: StreamKind, number: Int? = null) {
    val candy = when (kind) {
        StreamKind.Tool -> SugarCandy.Tool
        StreamKind.Shell -> SugarCandy.Command
        StreamKind.Think -> SugarCandy.Think
        else -> null
    }
    val tone = kind.ink()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        if (candy != null) SugarCandyMark(candy, 15.dp) else DIcon(kind.icon, size = 14.dp, tint = tone)
        Text(stringResource(kind.shortLabel) + (number?.let { " $it" } ?: ""), color = tone,
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = DshType.xs13m)
    }
}

@Composable
internal fun Arrow(open: Boolean) {
    DIcon(R.drawable.dsw_chevron_down_outline, Modifier.rotate(if (open) 0f else 180f),
        size = 15.dp, tint = Dsh.colors.labelSecondary)
}

@Composable
internal fun Modifier.disclose(open: Boolean, toggle: () -> Unit): Modifier {
    val state = stringResource(if (open) R.string.reply_process_expanded else R.string.reply_process_collapsed)
    return pressable(toggle, Radius.md).semantics { stateDescription = state }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProcessSummaryLine(totals: ProcessTotals, problems: Int, files: String?, elapsed: Long?,
    hasProcess: Boolean, expanded: Boolean, onToggle: () -> Unit) {
    val c = Dsh.colors
    val counting = totals.commands + totals.tools + totals.thoughts > 0
    Row(Modifier.fillMaxWidth().then(if (hasProcess) Modifier.disclose(expanded, onToggle) else Modifier)
        .heightIn(min = 44.dp).padding(horizontal = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (totals.tools > 0) Mark(StreamKind.Tool, totals.tools)
            if (totals.commands > 0) Mark(StreamKind.Shell, totals.commands)
            if (totals.thoughts > 0) Mark(StreamKind.Think, totals.thoughts)
            if (!counting && files == null) Text(stringResource(R.string.stream_step),
                style = DshType.xs13m, color = c.labelSecondary)
            if (files != null) Text(files, color = c.labelSecondary, style = DshType.xxs12m)
            if (problems > 0) Text(stringResource(R.string.stream_problem_count,
                problems), color = c.warnLabel, style = DshType.xxs12m)
        }
        if (elapsed != null) Text(Fmt.duration(LocalContext.current, elapsed),
            style = DshType.xxs12, color = c.labelSecondary, maxLines = 1)
        if (hasProcess) Arrow(expanded)
    }
}

@Composable
internal fun ProcessHeader(row: ConversationRow.Header, live: SessionLive, latest: Boolean,
    changes: WorkspaceChangeSet?, onToggle: () -> Unit) {
    val turn = row.turn
    val running = latest && live.running && turn.status == TurnStatus.Running
    val phase = LocalStreamPhase.current?.takeIf { running }
    val now = visibleClock(running)
    val blocks = row.process
    val totals = remember(blocks) { processTotals(blocks) }
    val issues = remember(blocks) { executionSummary(blocks) }
    val files = remember(changes) { changes?.let(::changeSummary) }
    val elapsed = (turn.endTime ?: if (running) now else null)?.minus(turn.startTime)
    val preview = phase != null && phase.kind != StreamKind.Reply && !row.expanded
    if (blocks.isEmpty() && !preview && files == null && !row.expanded) return
    Column(Modifier.fillMaxWidth().padding(top = 2.dp)) {
        ProcessSummaryLine(totals, issues.failed + issues.rejected + issues.stopped, files, elapsed,
            row.hasProcess, row.expanded, onToggle)
        if (phase != null && phase.kind != StreamKind.Reply) {
            if (!row.expanded) {
                val key = phase.activity.tool?.key ?: (blocks.lastOrNull() as? Block.Reasoning)
                    ?.takeIf { phase.kind == StreamKind.Think && live.assistantPreview == null }?.key
                val recent = remember(blocks, key) { recentSteps(blocks, key) }
                recent.forEach { step -> key(step.key) { HistoryLine(step) } }
                CurrentCaption(phase, live, turn, now)
            } else if (phase.activity.tool == null && phase.kind != StreamKind.Problem &&
                !(phase.kind == StreamKind.Think && blocks.lastOrNull() is Block.Reasoning)) {
                CurrentCaption(phase, live, turn, now)
            }
        }
    }
}

@Composable
private fun HistoryLine(step: Block) {
    val ctx = LocalContext.current
    val tool = step as? Block.Tool
    val kind = tool?.kind() ?: StreamKind.Think
    val issue = tool?.problem == true
    val line = if (tool != null && issue) failureTextFor(tool) else remember(step, ctx) {
        if (tool != null) toolCaption(ctx, tool) else (step as? Block.Reasoning)?.text.orEmpty()
    }
    ProcessHistoryLine(kind, line, issue, step.duration)
}

@Composable
internal fun ProcessHistoryLine(kind: StreamKind, line: String, issue: Boolean, duration: Long?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 29.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Mark(kind)
        Text(line, Modifier.weight(1f), style = DshType.xs13m, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (issue) Dsh.colors.error else Dsh.colors.labelSecondary)
        Elapsed(duration)
    }
}

@Composable
private fun CurrentCaption(phase: StreamPhase, live: SessionLive, turn: Turn, now: Long) {
    val kind = phase.shown(now)
    val hint = phaseHint(kind, phase, live, turn, true)
    val label = phaseLabel(kind, live)
    ProcessCaption(kind, phase.key, hint.ifBlank { label })
}

@Composable
internal fun ProcessCaption(kind: StreamKind, identity: Any, text: String) {
    Row(Modifier.fillMaxWidth().stepGlow(kind).padding(horizontal = 5.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        Mark(kind)
        key(identity, kind) {
            CaptionWindow(text, kind, Modifier.weight(1f))
        }
    }
}

// One clip, three line boxes. Replacing a step cancels the old animation, without queueing its tail.
@Composable
private fun CaptionWindow(text: String, kind: StreamKind, modifier: Modifier) {
    val motion = rememberHomeMotion()
    val offset = remember { Animatable(0f) }
    var travel by remember { mutableIntStateOf(0) }
    val value = remember(text) { text.trim().takeLast(2500) }
    val style = DshType.xs13m.copy(fontFamily = if (kind == StreamKind.Shell) FontFamily.Monospace else DshType.xs13m.fontFamily)
    LaunchedEffect(travel, motion) {
        if (motion && travel > 0) {
            if (offset.value == 0f) delay(125)
            offset.animateTo(travel.toFloat(), tween(680))
        } else offset.snapTo(travel.toFloat())
    }
    androidx.compose.ui.layout.Layout(modifier = modifier.clipToBounds(), content = {
        Text(value, Modifier.graphicsLayer { translationY = -offset.value.coerceAtMost(travel.toFloat()) }, style = style,
            color = if (kind == StreamKind.Problem) Dsh.colors.error else Dsh.colors.labelPrimary,
            onTextLayout = { layout ->
                // Only real overflow moves. Reserved rows never count as caption content.
                travel = if (layout.lineCount <= 3) 0 else
                    (layout.getLineTop(layout.lineCount - 3) - layout.getLineTop(0)).toInt().coerceAtLeast(0)
            })
    }) { children, constraints ->
        val p = children.single().measure(constraints.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
        val lines = style.lineHeight.roundToPx() * 3
        layout(p.width, lines.coerceIn(constraints.minHeight, constraints.maxHeight)) { p.place(0, 0) }
    }
}

@Composable
internal fun ProcessGroup(row: ConversationRow.Group, toggle: () -> Unit) {
    val kind = row.tools.first().kind()
    val total = remember(row.tools) { row.tools.mapNotNull { it.duration }.takeIf { it.size == row.tools.size }?.sum() }
    val ctx = LocalContext.current
    val label = remember(ctx, row.tools) { ToolPresentation.groupTitle(ctx, row.tools) }
    ProcessGroupLine(kind, row.tools.size, label, total, row.expanded, toggle)
}

@Composable
internal fun ProcessGroupLine(kind: StreamKind, count: Int, label: String, total: Long?, open: Boolean, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().disclose(open, toggle).heightIn(min = 46.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Mark(kind, count)
        Text(label, Modifier.weight(1f), style = DshType.xs13m, color = Dsh.colors.labelSecondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Elapsed(total)
        Arrow(open)
    }
}

@Composable
internal fun ProcessThought(block: Block.Reasoning, count: Int, active: Boolean, onDisclosure: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).stepGlow(StreamKind.Think, active)
        .padding(horizontal = 5.dp, vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Mark(StreamKind.Think, count.takeIf { it > 1 })
            Spacer(Modifier.weight(1f))
            Elapsed(block.duration)
        }
        Box(Modifier.padding(start = 18.dp)) {
            ReplyLinkPreview { ReasoningTranslation(block.key, block.text, onDisclosure) }
        }
    }
}

@Composable
internal fun ProcessTool(tool: Block.Tool, grouped: Boolean, open: Boolean, toggle: () -> Unit) {
    val ctx = LocalContext.current
    val kind = tool.kind()
    val c = Dsh.colors
    val phase = LocalStreamPhase.current
    val current = tool.state == ToolState.Running && phase?.activity?.tool?.key == tool.key
    val title = remember(ctx, tool) { toolCaption(ctx, tool) }
    val result = remember(tool) { if (tool.isShell) TurnCommandResult.from(tool) else null }
    Column(Modifier.fillMaxWidth().padding(start = if (grouped) 13.dp else 0.dp, top = 3.dp, bottom = 3.dp)
        .stepGlow(kind, current).disclose(open, toggle).heightIn(min = 48.dp).padding(horizontal = 5.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Mark(kind)
            if (!tool.isShell) Text(stringResource(ToolPresentation.info(tool.name).title), color = c.labelSecondary,
                style = DshType.xxs12m, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            else Spacer(Modifier.weight(1f))
            if (tool.problem) Text(stringResource(ToolPresentation.issueLabel(tool.state) ?: R.string.sugar_status_failed),
                style = DshType.xxs12m, color = c.error)
            else if (result?.exitCode != null) Text("exit ${result.exitCode}", style = DshType.xxs12m,
                color = if (result.exitCode == 0) c.success else c.error)
            if (current) Elapsed(phase.elapsed(visibleClock(true))) else Elapsed(tool.duration)
            Arrow(open)
        }
        if (title != stringResource(ToolPresentation.info(tool.name).title))
            Text(title, Modifier.padding(start = 18.dp), style = DshType.xs13m,
                color = c.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (tool.problem) Text(failureTextFor(tool), Modifier.padding(start = 18.dp), style = DshType.xs13m, color = c.error)
    }
}

@Composable
internal fun ProcessDetail(tool: Block.Tool, sessionId: String) {
    val context = LocalContext.current
    val shots by produceState(emptyList<java.io.File>(), sessionId, tool.callId, tool.state) {
        if (tool.state == ToolState.Done) value = withContext(Dispatchers.IO) { ShotStore.files(context, sessionId, tool.callId) }
    }
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(Fmt.dateTime(tool.startTime).substringAfter(' ') + " · " + tool.name, style = DshType.xxs12,
            color = Dsh.colors.labelSecondary)
        ToolBody(tool, ToolPresentation.info(tool.name).body)
        shots.forEach { Screenshot(it) }
    }
}
