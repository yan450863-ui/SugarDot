package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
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
import io.github.jackwener.dsh.core.designsystem.LocalSkin
import io.github.jackwener.dsh.core.designsystem.InOutCard
import io.github.jackwener.dsh.core.designsystem.KeyValue
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Screenshot
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.designsystem.processIndent
import io.github.jackwener.dsh.core.designsystem.SugarCandy
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.AUTO_CONTINUE
import io.github.jackwener.dsh.core.session.NETWORK_WAIT
import io.github.jackwener.dsh.core.session.USER_CONTINUE
import io.github.jackwener.dsh.core.session.WORKDIR_CHANGE
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.TurnCommandResult
import io.github.jackwener.dsh.core.session.TurnCommandState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private val Pretty = Json { prettyPrint = true }

private fun ToolInfo.processIcon(integration: IntegrationCall?) = when {
    integration != null -> R.drawable.dsw_cordis_plugin_outline
    activity == Activity.Command -> R.drawable.sugar_command_symbol
    else -> icon
}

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
    Activity.Image, Activity.Read, Activity.Edit, Activity.Write, Activity.Files -> SugarActivity.File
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
internal fun ProcessItem(grouped: Boolean = false, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().processIndent(LocalSkin.current.timeline, grouped, ChatPalette.processInk)) {
        content()
    }
}

fun prettyJson(raw: String?): String = raw?.let {
    runCatching { Pretty.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), Json.parseToJsonElement(it)) }.getOrDefault(it)
} ?: ""

@Composable
fun ReasoningRow(b: Block.Reasoning, live: Boolean, onDisclosure: () -> Unit = {}, initiallyOpen: Boolean = false) {
    var open by rememberSaveable(b.key, live) { mutableStateOf(live || initiallyOpen) }
    Column {
        SugarActivityRow(SugarActivity.Thinking, stringResource(R.string.think), expanded = open,
            onToggle = { onDisclosure(); open = !open }) {
            b.durationMs?.let { Text(Fmt.shortDuration(it), style = DshType.xxs12, color = ChatPalette.processInk) }
        }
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
fun ToolRow(t: Block.Tool, sessionId: String, onDisclosure: () -> Unit = {}, grouped: Boolean = false,
            merge: State<Float>? = null) {
    val context = LocalContext.current
    val info = remember(t.name) { ToolPresentation.info(t.name) }
    val integration = t.integrationCall()
    var open by rememberSaveable(t.key) { mutableStateOf(false) }
    val toolSummary = remember(t.name, t.arguments, t.state, t.error, context) { ToolPresentation.summary(context, t) }
    val duration = t.endTime?.takeIf { it >= t.startTime }?.let { Fmt.shortDuration(it - t.startTime) }
    val command = if (info.body == BodyKind.Terminal) remember(t) { TurnCommandResult.from(t).state } else null
    val compactTitle = when {
        grouped || t.state != ToolState.Done -> null
        integration != null -> stringResource(R.string.process_integration_used, integration.server.integrationLabel(), 1)
        t.isImageView -> stringResource(R.string.images_viewed, 1)
        command == TurnCommandState.PASSED || command == TurnCommandState.UNKNOWN ->
            if (duration == null) stringResource(R.string.command_finished)
            else stringResource(R.string.command_finished_in, duration.replace(".0s", "s"))
        else -> ToolPresentation.fileTitle(context, listOf(t))
    }
    val summary = when (t.state) {
        ToolState.Error -> t.error ?: toolSummary
        ToolState.Rejected -> listOfNotNull(stringResource(R.string.tool_rejected), toolSummary).joinToString(" · ")
        ToolState.Stopped -> stringResource(R.string.tool_stopped)
        else -> if (integration == null) toolSummary else null
    }
    // Directory listing off the main thread (one per tool row).
    val shots by androidx.compose.runtime.produceState(emptyList<java.io.File>(), sessionId, t.callId, t.state) {
        value = if (sessionId.isNotEmpty() && t.state == ToolState.Done) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ShotStore.files(context, sessionId, t.callId) } else emptyList()
    }
    Column {
        val status = when (t.state) {
            ToolState.Running -> stringResource(if (info.body == BodyKind.Terminal) R.string.act_cmd_live else R.string.desktop_tool_running)
            ToolState.Error -> stringResource(R.string.sugar_status_failed) + (summary?.let { " · $it" } ?: "")
            else -> summary
        }
        val title = compactTitle ?: integration?.method?.integrationLabel() ?: stringResource(info.title)
        Box(if (merge == null) Modifier else Modifier.clipToBounds()) {
            Box(if (merge == null) Modifier else Modifier.graphicsLayer { alpha = if (grouped) merge.value else 0f }) {
                SugarActivityRow(info.sugarActivity(), title,
                    if (compactTitle == null) status else null, open, { onDisclosure(); open = !open },
                    icon = info.processIcon(integration), maxLines = if (integration != null) 2 else 1) {
                    if (shots.isNotEmpty() && !open) DIcon(R.drawable.dsw_fullscreen_outline, size = 12.dp, tint = ChatPalette.processInk)
                    if (duration != null && compactTitle == null) Text(duration, style = DshType.xxs12, color = ChatPalette.processInk, maxLines = 1)
                }
            }
            if (merge != null) Box(Modifier.graphicsLayer {
                translationY = -size.height * merge.value
                alpha = 1f - merge.value
            }) {
                SugarActivityRow(info.sugarActivity(), title, status, icon = R.drawable.dsw_check_outline, maxLines = 1)
            }
        }
        ExpandBody(open, animate = false) {
            Column(Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val timestamp = remember(t.startTime) { Fmt.dateTime(t.startTime).substringAfter(' ') }
                if (t.isImageView) toolSummary?.let { Text(it, style = DshType.xxs12, color = ChatPalette.processInk) }
                else if (command == null) Text(if (sessionId.isEmpty()) t.name else "$timestamp · ${t.name}", style = DshType.xxs12, color = ChatPalette.processInk)
                if (!t.isImageView || !t.result.isNullOrBlank() || t.state != ToolState.Done) ToolBody(t, info.body)
                shots.forEach { Screenshot(it) }
            }
        }
        // Screenshots are the point of capture tools: keep them visible without expanding.
        if (!open && shots.isNotEmpty() && info.body == BodyKind.Screen) Box(Modifier.padding(start = 22.dp, top = 4.dp, bottom = 4.dp)) { Screenshot(shots.first(), maxHeight = 200.dp) }
    }
}

private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

@Composable
private fun ToolBody(t: Block.Tool, kind: BodyKind) {
    val c = Dsh.colors
    val out = t.result.orEmpty()
    if (t.state == ToolState.Rejected) {
        Text(stringResource(R.string.tool_rejected_body), style = DshType.xs13, color = ChatPalette.processInk)
        return
    }
    when (kind) {
        BodyKind.Terminal -> {
            val command = remember(t) { TurnCommandResult.from(t) }
            val text = listOfNotNull("$ " + command.command, out.takeIf { it.isNotBlank() }).joinToString("\n")
            CodeCard(text, label = "Shell", maxHeight = 100.dp, scrollHorizontally = true, copyValue = command.command) {
                val label = when (command.state) {
                    TurnCommandState.PASSED -> R.string.sd_command_passed
                    TurnCommandState.FAILED -> R.string.sd_failed
                    TurnCommandState.BLOCKED -> R.string.sd_command_blocked
                    TurnCommandState.TIMED_OUT -> R.string.sd_command_timeout
                    TurnCommandState.STOPPED -> R.string.tool_stopped
                    TurnCommandState.RUNNING -> R.string.desktop_tool_running
                    TurnCommandState.BACKGROUND -> R.string.sd_command_background
                    TurnCommandState.UNKNOWN -> R.string.sd_command_exit_missing
                }
                val code = command.exitCode?.let { stringResource(R.string.sd_command_exit, it) }
                Text(listOfNotNull(stringResource(label), code).joinToString(" · "), style = DshType.xxs12m, color = ChatPalette.processInk)
            }
        }
        BodyKind.Read -> CodeCard(remember(out) { numbered(out, 8) }, label = t.args?.str("command") ?: t.args?.str("path") ?: t.args?.str("file_path"))
        BodyKind.Search, BodyKind.Web, BodyKind.Text -> if (out.isNotBlank()) CodeCard(out, label = stringResource(ToolPresentation.info(t.name).title))
        BodyKind.Screen -> if (out.isNotBlank()) Text(out.take(400), style = DshType.xs13, color = ChatPalette.processInk)
        BodyKind.Gesture -> {
            Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.codeBlock).border(Hairline, c.borderL1, Radius.lg).padding(horizontal = 14.dp, vertical = 8.dp)) {
                t.args?.forEach { (k, v) -> KeyValue(k, (v as? JsonPrimitive)?.contentOrNull ?: v.toString(), mono = true) }
                if (out.isNotBlank()) KeyValue(stringResource(R.string.col_output), out.take(600))
            }
        }
        BodyKind.Question -> InOutCard(listOf(stringResource(R.string.col_in_short) to remember(t.arguments) { prettyJson(t.arguments) }, stringResource(R.string.col_out_short) to out))
        BodyKind.InOut -> InOutCard(listOf(stringResource(R.string.col_in_short) to remember(t.arguments) { prettyJson(t.arguments) }, stringResource(R.string.col_out_short) to out))
    }
    if (t.state == ToolState.Error && !t.error.isNullOrBlank() && t.error !in out) Text(t.error, style = DshType.xs13, color = ChatPalette.processInk)
}

private fun numbered(text: String, window: Int): String {
    val lines = text.lines()
    val shown = lines.take(window)
    val pad = shown.size.toString().length
    return shown.mapIndexed { i, l -> "${(i + 1).toString().padStart(pad)}  $l" }.joinToString("\n") + if (lines.size > window) "\n… +${lines.size - window}" else ""
}

@Composable
internal fun StepGroupHeader(tools: List<Block.Tool>, expanded: Boolean, method: String? = null, onToggle: () -> Unit) {
    val info = ToolPresentation.info(tools.first().name)
    val integration = tools.first().integrationCall()
    val label = when {
        method != null -> stringResource(R.string.process_method_calls, method.integrationLabel(), tools.size)
        integration != null -> stringResource(R.string.process_integration_used, integration.server.integrationLabel(), tools.size)
        tools.first().isImageView -> stringResource(R.string.images_viewed, tools.size)
        info.activity == Activity.Command -> stringResource(R.string.commands_ran, tools.size)
        info.activity == Activity.Search || info.activity == Activity.WebSearch -> stringResource(R.string.searches_run, tools.size)
        else -> ToolPresentation.fileTitle(LocalContext.current, tools) ?: (stringResource(info.title) + " × " + tools.size)
    }
    val elapsed = if (tools.first().name == "linux_output" && tools.all { (it.endTime ?: -1L) >= it.startTime })
        Fmt.shortDuration(tools.sumOf { requireNotNull(it.endTime) - it.startTime }) else null
    SugarActivityRow(info.sugarActivity(), label, summary = elapsed, expanded = expanded, onToggle = onToggle,
        icon = info.processIcon(integration), maxLines = if (integration != null) 2 else 1)
}

/** Compaction row (dsh CompactionItem). */
@Composable
fun CompactionRow(b: Block.Compaction, onDisclosure: () -> Unit = {}) {
    if (b.live) {
        SugarActivityRow(SugarActivity.Context, stringResource(R.string.compacting))
        return
    }
    var open by rememberSaveable(b.key) { mutableStateOf(false) }
    val before = b.beforeTokens
    val after = b.afterTokens
    val summary = when {
        b.failed -> stringResource(R.string.sd_failed)
        before != null && after != null -> stringResource(R.string.compact_meter, Fmt.tokens(before), Fmt.tokens(after),
            Fmt.tokens((before - after).coerceAtLeast(0L)))
        else -> stringResource(R.string.compacted_detail, b.count, b.tokens)
    }
    Column {
        SugarActivityRow(SugarActivity.Context, if (after != null) summary else stringResource(R.string.sugar_activity_context),
            if (after != null) "" else summary, open,
            if (b.summary.isNotBlank()) ({ onDisclosure(); open = !open }) else null)
        ExpandBody(open, animate = false) { Box(Modifier.padding(start = 22.dp)) { DshMarkdown(b.summary, compact = true) } }
    }
}

@Composable
fun NoticeRow(b: Block.Notice) {
    // A continuation notice whose continuation has started is history, not a warning.
    val text = when {
        b.kind == AUTO_CONTINUE -> stringResource(R.string.auto_continue_notice)
        b.kind == USER_CONTINUE -> stringResource(R.string.user_continue_notice)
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
    // History, not a warning: a continuation that started, a working-directory switch.
    val quiet = b.resumed || b.kind == WORKDIR_CHANGE
    SugarActivityRow(if (quiet) SugarActivity.Context else SugarActivity.Attention, text,
        path = b.kind == WORKDIR_CHANGE)
}

@Composable
internal fun SugarActivityRow(
    candy: SugarActivity,
    title: String,
    summary: String? = null,
    expanded: Boolean = false,
    onToggle: (() -> Unit)? = null,
    icon: Int = candy.processKind.icon,
    path: Boolean = false,
    maxLines: Int = if (onToggle != null || path || summary != null) 1 else Int.MAX_VALUE,
    trailing: (@Composable () -> Unit)? = null,
) {
    val disclosure = if (onToggle == null) Modifier else {
        val state = stringResource(if (expanded) R.string.reply_process_expanded else R.string.reply_process_collapsed)
        Modifier.pressable(onToggle, Radius.sm).semantics {
            role = Role.Button
            stateDescription = state
        }
    }
    val ink = ChatPalette.processInk
    val text = if (summary.isNullOrBlank()) title else "$title  $summary"
    Row(Modifier.fillMaxWidth().then(disclosure).heightIn(min = 32.dp).padding(vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically) {
        ProcessGlyph(icon, ink)
        Text(text, Modifier.weight(1f, fill = false).padding(start = 8.dp), style = DshType.s14, color = ink,
            maxLines = maxLines,
            overflow = if (path) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis)
        if (trailing != null) Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) { trailing() }
        if (onToggle != null) {
            Box(Modifier.padding(start = with(LocalDensity.current) { DshType.s14.fontSize.toDp() })) { ProcessArrow(expanded, ink) }
        }
    }
}
