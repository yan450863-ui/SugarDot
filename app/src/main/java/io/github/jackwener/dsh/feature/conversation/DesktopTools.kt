package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.remote.DesktopReply
import io.github.jackwener.dsh.core.remote.DesktopMessage
import io.github.jackwener.dsh.core.remote.DesktopTool

internal fun desktopToolGroups(items: List<DesktopMessage>): List<List<DesktopMessage>> {
    val groups = mutableListOf<MutableList<DesktopMessage>>()
    for (item in items) {
        val previous = groups.lastOrNull()
        if (item.tool != null && previous != null && previous.last().tool?.kind == item.tool.kind) previous.add(item)
        else groups.add(mutableListOf(item))
    }
    return groups
}

@Composable private fun toolLabel(kind: String) = stringResource(when (kind) {
    "command" -> R.string.desktop_tool_command
    "edit" -> R.string.desktop_tool_edit
    "delete" -> R.string.desktop_tool_delete
    "create" -> R.string.desktop_tool_create
    "web" -> R.string.desktop_tool_web
    "search" -> R.string.desktop_tool_search
    "read", "list" -> R.string.desktop_tool_read
    else -> R.string.desktop_tool_other
})

internal val DesktopTool.streamKind: StreamKind
    get() = if (kind == "command") StreamKind.Shell else StreamKind.Tool

internal fun DesktopReply.currentRemoteKind(): StreamKind? {
    if (!running) return null
    if (approval != null) return StreamKind.Ask
    val last = messages.lastOrNull()
    val active = activeTools.lastOrNull() ?: last?.tool?.takeIf { it.status == "running" }
    if (active != null) return active.streamKind
    if (last?.role == "assistant" && last.stats == null && last.phase != "commentary" &&
        last.text.isNotBlank() && (liveTurn == null || last.turnId == liveTurn)) return StreamKind.Reply
    return StreamKind.Wait
}

@Composable
internal fun DesktopStatusLine(page: DesktopReply, locate: () -> Unit) {
    val kind = page.currentRemoteKind() ?: return
    val label = stringResource(when (kind) {
        StreamKind.Ask -> R.string.stream_ask
        StreamKind.Wait -> R.string.run_waiting_model
        StreamKind.Shell -> R.string.stream_cmd
        StreamKind.Tool -> R.string.stream_tool
        else -> R.string.stream_reply
    })
    val tool = if (kind == StreamKind.Tool || kind == StreamKind.Shell)
        page.activeTools.lastOrNull() ?: page.messages.lastOrNull()?.tool else null
    StreamStatusLine(kind, label, tool?.title.orEmpty(), tool?.ms, locate)
}

@Composable
internal fun DesktopProcessSummary(row: DesktopReplyRow, active: List<DesktopTool>, streaming: Boolean,
    open: Boolean, toggle: () -> Unit) {
    val tools = remember(row.process, active) { row.process.mapNotNull { it.tool } + active }
    val commands = tools.count { it.kind == "command" }
    val stats = row.message.stats
    val elapsed = if (stats?.end != null && stats.start != null) (stats.end - stats.start).takeIf { it >= 0 } else null
    ProcessSummaryLine(ProcessTotals(tools.size - commands, commands, 0), tools.count { it.status == "failed" },
        null, elapsed, true, open, toggle)
    if (open) {
        DesktopProcess(row.process)
        active.forEach { DesktopToolLine(it) }
    } else if (streaming && (row.processOnly || active.isNotEmpty())) {
        val current = tools.lastOrNull()?.takeIf { it.status == "running" }
        val recent = if (current != null) tools.dropLast(1) else tools
        recent.takeLast(2).forEach { step ->
            ProcessHistoryLine(step.streamKind, step.title.ifBlank { toolLabel(step.kind) }, step.status == "failed", step.ms)
        }
        when {
            current != null -> ProcessCaption(current.streamKind, row.message.seq to current.title,
                current.detail.ifBlank { current.title }.ifBlank { toolLabel(current.kind) })
            row.message.phase == "commentary" -> ProcessCaption(StreamKind.Reply, row.message.seq, row.message.text)
            else -> ProcessCaption(StreamKind.Wait, row.message.seq, stringResource(R.string.run_waiting_model))
        }
    }
}

@Composable internal fun DesktopProcess(items: List<DesktopMessage>) {
    val groups = remember(items) { desktopToolGroups(items) }
    groups.forEach { group -> key(group.first().seq) {
        val tool = group.first().tool
        var open by remember { mutableStateOf(false) }
        if (tool == null) ChatSelection {
            ReplyMarkdown(group.first().text, offlinePreview = true)
        } else if (group.size == 1) DesktopToolLine(tool)
        else {
            val failures = group.count { it.tool?.status == "failed" }
            val total = group.mapNotNull { it.tool?.ms }.takeIf { it.size == group.size }?.sum()
            val label = toolLabel(tool.kind) + if (failures > 0) " · " + stringResource(R.string.desktop_tool_failures, failures) else ""
            ProcessGroupLine(tool.streamKind, group.size, label, total, open) { open = !open }
            if (open) group.forEach { step -> key(step.seq) { DesktopToolLine(checkNotNull(step.tool)) } }
        }
    } }
}

@Composable internal fun DesktopToolLine(tool: DesktopTool) {
    var open by remember { mutableStateOf(false) }
    val colors = Dsh.colors
    val running = tool.status == "running"
    val failed = tool.status == "failed"
    val tint = if (failed) colors.error else if (running) colors.info else colors.success
    Row(Modifier.fillMaxWidth().stepGlow(tool.streamKind, running).heightIn(min = 44.dp).disclose(open) { open = !open }
        .padding(horizontal = 5.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Mark(tool.streamKind)
        if (tool.kind != "command" && tool.kind != "tool")
            Text(toolLabel(tool.kind), style = DshType.xs13m, color = colors.labelPrimary)
        Text(tool.title, Modifier.weight(1f), style = DshType.xxs12, color = colors.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(tool.exit?.let { "exit $it" } ?: stringResource(if (running) R.string.desktop_tool_running else if (failed) R.string.desktop_tool_failed else R.string.desktop_tool_done),
            style = DshType.xxs12m, color = tint)
        Arrow(open)
    }
    if (open) ChatSelection {
        val details = listOf(tool.detail.ifBlank { tool.title }, tool.output, tool.ms?.let { "$it ms" }.orEmpty()).filter { it.isNotBlank() }
        Text(details.joinToString("\n\n"), Modifier.fillMaxWidth().background(colors.bgModule, Radius.md).padding(10.dp),
            style = DshType.xxs12.copy(fontFamily = FontFamily.Monospace), color = colors.labelPrimary)
    }
}
