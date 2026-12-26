package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.ShotStore
import io.github.jackwener.dsh.core.platform.Workspace
import io.github.jackwener.dsh.core.designsystem.CodeCard
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshMarkdown
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.ExpandBody
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.InOutCard
import io.github.jackwener.dsh.core.designsystem.KeyValue
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Screenshot
import io.github.jackwener.dsh.core.designsystem.ShimmerText
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.StateDot
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.SugarCandy
import io.github.jackwener.dsh.core.designsystem.SugarCandyMark
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.AUTO_CONTINUE
import io.github.jackwener.dsh.core.session.NETWORK_WAIT
import io.github.jackwener.dsh.core.session.USER_CONTINUE
import io.github.jackwener.dsh.core.session.MODEL_SWITCH
import io.github.jackwener.dsh.core.session.WORKDIR_CHANGE
import io.github.jackwener.dsh.core.session.ToolState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private val Pretty = Json { prettyPrint = true }

internal enum class SugarActivity(val candy: SugarCandy, val glyph: Int) {
    Thinking(SugarCandy.Think, R.drawable.dsw_ellipsis_outline),
    Tool(SugarCandy.Tool, R.drawable.dsw_settings_outline),
    Command(SugarCandy.Command, R.drawable.sugar_command_symbol),
    Search(SugarCandy.Search, R.drawable.dsw_search_outline),
    Context(SugarCandy.Context, R.drawable.dsw_sliders_two_outline),
    File(SugarCandy.File, R.drawable.dsw_folder_close),
    Attention(SugarCandy.Confirm, R.drawable.dsw_warning_outline),
}

internal fun ToolInfo.sugarActivity(): SugarActivity = when (activity) {
    Activity.Search, Activity.WebSearch, Activity.WebFetch -> SugarActivity.Search
    Activity.Read, Activity.Edit, Activity.Write, Activity.Files -> SugarActivity.File
    Activity.Command -> SugarActivity.Command
    Activity.Question -> SugarActivity.Attention
    else -> SugarActivity.Tool
}

/** The activity a process block reads as in the step strip; null for blocks that are not steps. */
internal fun Block.sugarActivity(): SugarActivity? = when (this) {
    is Block.Reasoning -> SugarActivity.Thinking
    // A failed step keeps its own kind (对照稿 v1); the red failure is told inside the step and the turn.
    is Block.Tool -> ToolPresentation.info(name).sugarActivity()
    is Block.Compaction -> SugarActivity.Context
    else -> null
}

internal fun SugarActivity.label(): Int = when (this) {
    SugarActivity.Thinking -> R.string.think
    SugarActivity.Tool -> R.string.sugar_activity_tool
    SugarActivity.Command -> R.string.sugar_activity_command
    SugarActivity.Search -> R.string.sugar_activity_search
    SugarActivity.Context -> R.string.sugar_activity_context
    SugarActivity.File -> R.string.sugar_activity_file
    SugarActivity.Attention -> R.string.sugar_activity_attention
}

@Composable
internal fun Modifier.timelineTrack(marker: Color? = null): Modifier {
    val line = Dsh.colors.borderL2
    val background = Dsh.colors.bgModule
    return drawBehind {
        val x = 9.dp.toPx()
        val center = Offset(x, 22.dp.toPx())
        drawLine(line, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
        if (marker != null) {
            drawCircle(background, 5.dp.toPx(), center)
            drawCircle(marker, 3.dp.toPx(), center)
        }
    }.padding(start = 19.dp)
}

@Composable
internal fun TimelineItem(block: Block? = null, grouped: Boolean = false, content: @Composable () -> Unit) {
    val c = Dsh.colors
    val marker = when ((block as? Block.Tool)?.state) {
        ToolState.Running -> c.info
        ToolState.Done -> c.success
        ToolState.Error -> c.error
        ToolState.Rejected, ToolState.Stopped -> c.warnLabel
        null -> if (block == null) c.success else c.labelTertiary
    }
    Box(Modifier.fillMaxWidth().timelineTrack(marker).padding(start = if (grouped) 8.dp else 0.dp, top = 2.dp, bottom = 2.dp)) {
        content()
    }
}

fun prettyJson(raw: String?): String = raw?.let {
    runCatching { Pretty.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), Json.parseToJsonElement(it)) }.getOrDefault(it)
} ?: ""

/** Thinking row (dsh ReasoningRow): collapsed to 思考 · first-line preview; expanded body is compact markdown indented 22, then 翻译 (#15). */
@Composable
fun ReasoningRow(b: Block.Reasoning, live: Boolean, onDisclosure: () -> Unit = {}, initiallyOpen: Boolean = false) {
    var open by rememberSaveable(b.key) { mutableStateOf(initiallyOpen) }
    val preview = remember(b.text) { b.text.lineSequence().map { it.trim().trimStart('#', '*', '-', ' ') }.firstOrNull { it.isNotBlank() } ?: "" }
    Column {
        SugarActivityRow(SugarActivity.Thinking, stringResource(R.string.think), preview, open,
            { onDisclosure(); open = !open }, live = live)
        ExpandBody(open, animate = false) {
            Column(Modifier.padding(start = 22.dp, top = 4.dp, bottom = 4.dp)) {
                if (live) DshMarkdown(b.text, compact = true)
                else ReasoningTranslation(b.key, b.text, onDisclosure)
            }
        }
    }
}

/** One execution event. Keep its timing and raw arguments attached to this block, even when call IDs repeat. */
@Composable
fun ToolRow(t: Block.Tool, sessionId: String, onDisclosure: () -> Unit = {}, onInspect: (String) -> Unit) {
    val context = LocalContext.current
    val c = Dsh.colors
    val info = remember(t.name) { ToolPresentation.info(t.name) }
    var open by rememberSaveable(t.key) { mutableStateOf(false) }
    val live = t.state == ToolState.Running
    val toolSummary = remember(t.name, t.arguments, t.state, t.error, context) { ToolPresentation.summary(context, t) }
    val duration = t.endTime?.takeIf { it >= t.startTime }?.let { Fmt.shortDuration(it - t.startTime) }
    val summary = when (t.state) {
        ToolState.Error -> t.error ?: toolSummary
        ToolState.Rejected -> listOfNotNull(stringResource(R.string.tool_rejected), toolSummary).joinToString(" · ")
        ToolState.Stopped -> stringResource(R.string.tool_stopped)
        else -> toolSummary
    }
    val color = when (t.state) {
        ToolState.Error -> c.error
        ToolState.Rejected, ToolState.Stopped -> c.amber
        else -> c.labelTertiary
    }
    // Directory listing off the main thread (one per tool row).
    val shots by androidx.compose.runtime.produceState(emptyList<java.io.File>(), sessionId, t.callId, t.state) {
        value = if (t.state == ToolState.Done) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ShotStore.files(context, sessionId, t.callId) } else emptyList()
    }
    Column {
        val failed = t.state == ToolState.Error
        val status = if (failed) stringResource(R.string.sugar_status_failed) + (summary?.let { " · $it" } ?: "") else summary
        SugarActivityRow(info.sugarActivity(), stringResource(info.title), status, open, { onDisclosure(); open = !open }, live, color) {
            if (shots.isNotEmpty() && !open) DIcon(R.drawable.dsw_fullscreen_outline, size = 12.dp, tint = c.labelCaption)
            if (duration != null) Text(duration, style = DshType.xxs12, color = c.labelSecondary, maxLines = 1)
        }
        ExpandBody(open, animate = false) {
            Column(Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val timestamp = remember(t.startTime) { Fmt.dateTime(t.startTime).substringAfter(' ') }
                Text("$timestamp · ${t.name}", style = DshType.xxs12, color = c.labelSecondary)
                ToolBody(t, info.body)
                shots.forEach { Screenshot(it) }
                InspectPill { onInspect(t.callId) }
            }
        }
        // Screenshots are the point of capture tools: keep them visible without expanding.
        if (!open && shots.isNotEmpty() && info.body == BodyKind.Screen) Box(Modifier.padding(start = 22.dp, top = 4.dp, bottom = 4.dp)) { Screenshot(shots.first(), maxHeight = 200.dp) }
    }
}

@Composable
fun InspectPill(onClick: () -> Unit) {
    val c = Dsh.colors
    Row(Modifier.heightIn(min = 28.dp).clip(Radius.sm).border(Hairline, c.borderL3, Radius.sm).pressable(onClick, Radius.sm).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        DIcon(R.drawable.dsw_inspect_outline, size = 12.dp, tint = c.labelTertiary)
        Text(stringResource(R.string.inspect), style = DshType.xxs12, color = c.labelTertiary)
    }
}

private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

@Composable
private fun ToolBody(t: Block.Tool, kind: BodyKind) {
    val c = Dsh.colors
    val out = t.result.orEmpty()
    if (t.state == ToolState.Rejected) {
        Text(stringResource(R.string.tool_rejected_body), style = DshType.xs13, color = c.amber)
        return
    }
    when (kind) {
        BodyKind.Terminal -> CodeCard(out.ifBlank { "…" }, label = t.args?.str("cwd") ?: when (t.name) { "adb_shell" -> "adb shell"; "termux_run" -> "termux"; else -> "sh" }, header = "$ " + (t.args?.str("command") ?: ""), maxHeight = 224.dp)
        BodyKind.Read -> CodeCard(remember(out) { numbered(out, 8) }, label = t.args?.str("path") ?: t.args?.str("file_path"))
        BodyKind.Search, BodyKind.Web, BodyKind.Text -> if (out.isNotBlank()) CodeCard(out, label = stringResource(ToolPresentation.info(t.name).title))
        BodyKind.Todo -> TodoList((t.args?.get("todos") as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { o -> (o.str("content") ?: "") to (o.str("status") ?: "pending") } } ?: emptyList())
        BodyKind.Screen -> if (out.isNotBlank()) Text(out.take(400), style = DshType.xs13, color = c.labelTertiary)
        BodyKind.Gesture -> {
            Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.codeBlock).border(Hairline, c.borderL1, Radius.lg).padding(horizontal = 14.dp, vertical = 8.dp)) {
                t.args?.forEach { (k, v) -> KeyValue(k, (v as? JsonPrimitive)?.contentOrNull ?: v.toString(), mono = true) }
                if (out.isNotBlank()) KeyValue(stringResource(R.string.col_output), out.take(600))
            }
        }
        BodyKind.Question -> InOutCard(listOf(stringResource(R.string.col_in_short) to remember(t.arguments) { prettyJson(t.arguments) }, stringResource(R.string.col_out_short) to out))
        BodyKind.InOut -> InOutCard(listOf(stringResource(R.string.col_in_short) to remember(t.arguments) { prettyJson(t.arguments) }, stringResource(R.string.col_out_short) to out))
    }
    if (t.state == ToolState.Error && !t.error.isNullOrBlank() && t.error !in out) Text(t.error, style = DshType.xs13, color = c.error)
}

private fun numbered(text: String, window: Int): String {
    val lines = text.lines()
    val shown = lines.take(window)
    val pad = shown.size.toString().length
    return shown.mapIndexed { i, l -> "${(i + 1).toString().padStart(pad)}  $l" }.joinToString("\n") + if (lines.size > window) "\n… +${lines.size - window}" else ""
}

/** Checklist used by the todo_write row and the todo dock. */
@Composable
fun TodoList(items: List<Pair<String, String>>) {
    val c = Dsh.colors
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        items.forEach { (content, status) ->
            Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                    when (status) {
                        "completed" -> StateDot(DotKind.Done)
                        "in_progress" -> Spinner(12.dp, c.labelSecondary)
                        else -> StateDot(DotKind.Idle)
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(content, style = DshType.xs13, color = if (status == "completed") c.labelTertiary else c.labelSecondary)
            }
        }
    }
}

/**
 * Consecutive thinking + tool steps (dsh ChatGroupSeat). Two or more tool calls collapse under one
 * title ("已读取屏幕并已点击 3 次"); the group stays open while live.
 */
@Composable
internal fun StepGroupHeader(tools: List<Block.Tool>, expanded: Boolean, onToggle: () -> Unit) {
    val first = tools.first()
    val info = ToolPresentation.info(first.name)
    val completedAt = tools.mapNotNull { it.endTime }.maxOrNull()
    val start = tools.minOf { it.startTime }
    val label = if (tools.all { it.name == first.name }) stringResource(info.title) else stringResource(info.sugarActivity().label())
    val status = executionSummary(tools)
    val summary = listOf("×${tools.size}", status.issues).filter { it.isNotEmpty() }.joinToString(" · ")
    SugarActivityRow(info.sugarActivity(), label, summary, expanded, onToggle, live = status.active > 0,
        summaryColor = if (status.hasIssues) Dsh.colors.error else Dsh.colors.labelSecondary) {
        if (status.active == 0 && completedAt != null && completedAt >= start) Text(Fmt.shortDuration(completedAt - start),
            style = DshType.xxs12, color = Dsh.colors.labelSecondary, maxLines = 1)
    }
}

@Composable
internal fun StepBlock(b: Block, live: Boolean, sessionId: String, onInspect: (String) -> Unit, onDisclosure: () -> Unit) {
    when (b) {
        is Block.Reasoning -> ReasoningRow(b, live, onDisclosure)
        is Block.Tool -> ToolRow(b, sessionId, onDisclosure, onInspect)
        else -> {}
    }
}

/** Compaction row (dsh CompactionItem). */
@Composable
fun CompactionRow(b: Block.Compaction, onDisclosure: () -> Unit = {}) {
    if (b.live) {
        val sweep = rememberInfiniteTransition(label = "compaction").animateFloat(
            -0.25f, 1.25f, infiniteRepeatable(tween(1450), RepeatMode.Reverse), label = "highlight")
        val ink = Dsh.colors.labelSecondary
        Row(Modifier.padding(vertical = 6.dp).graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val center = size.width * sweep.value
                val radius = size.width * .28f
                drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = .64f), Color.Transparent),
                    center - radius, center + radius), blendMode = BlendMode.SrcAtop)
            }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DIcon(R.drawable.sugar_compacting, size = 17.dp, tint = ink)
            Text(stringResource(R.string.compacting), style = DshType.s14, color = ink)
        }
        return
    }
    var open by rememberSaveable(b.key) { mutableStateOf(false) }
    val summary = stringResource(R.string.compacted_detail, b.count, b.tokens)
    Column {
        SugarActivityRow(SugarActivity.Context, stringResource(R.string.sugar_activity_context),
            summary, open,
            if (b.summary.isNotBlank()) ({ onDisclosure(); open = !open }) else null, live = b.live)
        ExpandBody(open, animate = false) { Box(Modifier.padding(start = 22.dp)) { DshMarkdown(b.summary, compact = true) } }
    }
}

@Composable
fun NoticeRow(b: Block.Notice) {
    val c = Dsh.colors
    // A continuation notice whose continuation has started is history, not a warning.
    val text = when {
        b.kind == AUTO_CONTINUE -> stringResource(R.string.auto_continue_notice)
        b.kind == USER_CONTINUE -> stringResource(R.string.user_continue_notice)
        b.kind == MODEL_SWITCH -> stringResource(R.string.model_switched_notice, b.text)
        b.kind == WORKDIR_CHANGE -> {
            val context = LocalContext.current
            val agent = Workspace.agent(context).path
            val path = if (b.text == agent || b.text.startsWith("$agent/")) "/${Workspace.agent(context).name}" + b.text.removePrefix(agent)
                else Workspace.displayPath(Workspace.home(context).path, b.text)
            stringResource(R.string.workdir_changed_notice, path)
        }
        !b.resumed -> b.text
        else -> stringResource(if (b.kind == NETWORK_WAIT) R.string.network_resumed else R.string.engine_resumed)
    }
    // History, not a warning: a continuation that started, a model or working-directory switch.
    val quiet = b.resumed || b.kind == MODEL_SWITCH || b.kind == WORKDIR_CHANGE
    SugarActivityRow(if (quiet) SugarActivity.Context else SugarActivity.Attention, text,
        summaryColor = if (quiet) c.labelTertiary else c.warnLabel, path = b.kind == WORKDIR_CHANGE)
}

@Composable
internal fun SugarActivityRow(
    candy: SugarActivity,
    title: String,
    summary: String? = null,
    expanded: Boolean = false,
    onToggle: (() -> Unit)? = null,
    live: Boolean = false,
    summaryColor: Color = Dsh.colors.labelTertiary,
    path: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = Dsh.colors
    val disclosure = if (onToggle == null) Modifier else {
        val state = stringResource(if (expanded) R.string.reply_process_expanded else R.string.reply_process_collapsed)
        Modifier.pressable(onToggle, Radius.sm).semantics {
            role = Role.Button
            stateDescription = state
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).then(disclosure).padding(horizontal = 4.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ProcessMark(candy.candy, candy.glyph, live)
        if (summary.isNullOrEmpty()) {
            Text(title, Modifier.weight(1f), style = DshType.xxs12, color = summaryColor,
                maxLines = if (path) 1 else Int.MAX_VALUE, overflow = if (path) TextOverflow.MiddleEllipsis else TextOverflow.Clip)
        } else {
            Text(title, Modifier.weight(.45f, fill = false), style = DshType.xs13m,
                color = colors.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(summary, Modifier.weight(1f), style = DshType.xxs12, color = summaryColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
        if (onToggle != null) Chevron(open = expanded, tint = colors.labelTertiary)
    }
}
