package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.replyBubble
import io.github.jackwener.dsh.core.remote.DesktopReply
import io.github.jackwener.dsh.core.remote.DesktopTool
import io.github.jackwener.dsh.core.session.*
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The bridge supplies inert display data. Never use server strings as local
// tool names, screenshot IDs, local workspace paths or navigation callbacks.
private fun DesktopTool.displayBlock(key: String): Block.Tool {
    val (name, field) = when (kind) {
        "command" -> "shell" to "command"
        "edit" -> "edit" to "path"
        "create" -> "write" to "path"
        "delete" -> "file_delete" to "path"
        "list" -> "file_list" to "path"
        "read" -> "read" to "path"
        "web" -> "web_search" to "query"
        "search" -> "grep" to "pattern"
        else -> "desktop_tool" to "title"
    }
    val args = buildJsonObject { put(field, detail.ifBlank { title }) }
    val state = when {
        status == "running" -> ToolState.Running
        status == "rejected" -> ToolState.Rejected
        status == "stopped" || status == "cancelled" -> ToolState.Stopped
        status == "failed" || status == "error" || (exit != null && exit != 0) -> ToolState.Error
        else -> ToolState.Done
    }
    val result = listOfNotNull(output.takeIf { it.isNotBlank() }, exit?.let { "exit code: $it" }).joinToString("\n")
    return Block.Tool(key, key, name, args.toString(), args, state, result,
        result.takeIf { state == ToolState.Error && it.isNotBlank() }, null, 0L, ms?.takeIf { it >= 0 })
}

internal fun DesktopReplyRow.displayTurn(streaming: Boolean, active: List<DesktopTool>): Turn {
    val id = "desktop/$key"
    val blocks = buildList<Block> {
        process.forEach { event ->
            val slot = "$id/${event.seq}"
            add(event.tool?.displayBlock(slot) ?: Block.Text(slot, event.text, interrupted = false,
                streaming = streaming && event === message && active.isEmpty()))
        }
        // Some hosts include a running step both in the transcript and the live snapshot.
        val logged = process.mapNotNull { it.tool }.filter { it.status == "running" }.toMutableList()
        active.forEachIndexed { index, tool ->
            val at = logged.indexOfFirst { it.kind == tool.kind && it.title == tool.title && it.detail == tool.detail }
            if (at >= 0) logged.removeAt(at) else add(tool.displayBlock("$id/live/$index"))
        }
    }
    return Turn(id, null, null, blocks, message.stats?.start ?: 0L, message.stats?.end,
        if (streaming) TurnStatus.Running else TurnStatus.Completed, null, Usage())
}

@Composable
internal fun DesktopProcessSummary(row: DesktopReplyRow, active: List<DesktopTool>, streaming: Boolean,
    open: Boolean, toggle: () -> Unit) {
    val turn = remember(row, streaming, active) { row.displayTurn(streaming, active) }
    val live = remember(streaming) { SessionLive("", running = streaming, hostId = "desktop") }
    val groups = remember(turn.key) { mutableStateMapOf<String, Boolean>() }
    val expanded = groups.toMap()
    val projected = remember(turn, expanded, open) {
        buildList { appendProcessRows(turn, turn.blocks, !row.processOnly, expanded + (processExpansionKey(turn) to open)) }
    }
    projected.forEach { item -> key(item.key) {
        if (item is ConversationRow.Text) {
            Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp).replyBubble()) {
                ReplyLinkPreview { AssistantMarkdown(item.block.text, item.block.streaming, offline = true) }
            }
        } else TurnProcessRow(item, live, streaming, null, true, {}) { key ->
            if (key == processExpansionKey(turn)) toggle() else groups[key] = groups[key] != true
        }
    } }
}

@Composable
internal fun DesktopStatusLine(page: DesktopReply) {
    val live = remember { SessionLive("", running = true, hostId = "desktop") }
    val turn = remember(page.messages.lastOrNull(), page.activeTools) {
        page.messages.lastOrNull()?.takeIf { it.role != "user" }?.let { last ->
            val row = DesktopReplyRow(last, listOf(last))
            row.displayTurn(true, page.activeTools)
        }
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        RunningIndicator(live, turn, docked = true)
    }
}
