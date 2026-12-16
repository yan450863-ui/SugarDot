package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnStatus

internal sealed interface ConversationRow {
    val key: String
    val turn: Turn

    data class User(override val turn: Turn) : ConversationRow { override val key = "${turn.key}/user" }
    data class Header(override val turn: Turn, val expanded: Boolean, val process: List<Block>) : ConversationRow {
        override val key = "${turn.key}/header"
        val hasProcess get() = process.isNotEmpty() || turn.status == TurnStatus.Running
    }
    data class Group(override val turn: Turn, val tools: List<Block.Tool>, val expanded: Boolean, val expansionKey: String) : ConversationRow {
        override val key = expansionKey
    }
    data class Step(override val turn: Turn, val block: Block, val live: Boolean, val grouped: Boolean) : ConversationRow {
        override val key = "${turn.key}/block/${block.key}"
    }
    data class Text(override val turn: Turn, val block: Block.Text, val isReply: Boolean) : ConversationRow {
        override val key = "${turn.key}/block/${block.key}"
    }
    /** A finished turn's files, end card and error, right under its reply (对照稿 v1). */
    data class Outcome(override val turn: Turn) : ConversationRow { override val key = "${turn.key}/outcome" }
    data class Footer(override val turn: Turn) : ConversationRow { override val key = "${turn.key}/footer" }
}

// Opening a running process must not carry over to the completed process.
internal fun processExpansionKey(turn: Turn) =
    "${turn.key}/process/${if (turn.status == TurnStatus.Running) "running" else "done"}"

// Keep every unresolved call and every non-success visible inside the timeline.
internal fun Block.Tool.groupsWith(next: Block): Boolean {
    if (state != ToolState.Done || next !is Block.Tool || next.state != ToolState.Done) return false
    val kind = ToolPresentation.info(name).activity
    return when (kind) {
        Activity.Other, Activity.Files, Activity.Browser, Activity.System, Activity.Apps,
        Activity.Media, Activity.Messages, Activity.Clipboard, Activity.Notifications, Activity.Rules -> name == next.name
        else -> kind == ToolPresentation.info(next.name).activity
    }
}

internal data class ExecutionSummary(
    val completed: Int,
    val failed: Int,
    val rejected: Int,
    val stopped: Int,
    val active: Int,
) {
    val hasIssues get() = failed + rejected + stopped > 0
    val issues get() = listOfNotNull(
        if (failed > 0) "$failed 步失败" else null,
        if (rejected > 0) "$rejected 步已拒绝" else null,
        if (stopped > 0) "$stopped 步已停止" else null,
    ).joinToString(" · ")
}

internal fun executionSummary(process: List<Block>): ExecutionSummary {
    val states = IntArray(ToolState.entries.size)
    for (block in process) if (block is Block.Tool) states[block.state.ordinal]++
    return ExecutionSummary(states[ToolState.Done.ordinal], states[ToolState.Error.ordinal],
        states[ToolState.Rejected.ordinal], states[ToolState.Stopped.ordinal], states[ToolState.Running.ordinal])
}

internal fun conversationRows(conversation: Conversation, expanded: Map<String, Boolean>): List<ConversationRow> = buildList {
    conversation.turns.forEach { appendTurn(it, expanded) }
}

// Retain only the previous projection. Streaming replaces the tail, while edits,
// history loads and changes to expansion state may invalidate earlier rows.
internal class ConversationRowCache {
    private var previous = emptyList<Turn>()
    private var expansion = emptyMap<String, Boolean>()
    private var rows = emptyList<ConversationRow>()

    fun project(conversation: Conversation, expanded: Map<String, Boolean>): List<ConversationRow> {
        val turns = conversation.turns
        var prefix = 0
        if (expanded == expansion) {
            val limit = minOf(turns.size, previous.size)
            while (prefix < limit && turns[prefix] === previous[prefix]) prefix++
        }
        val next = buildList<ConversationRow> {
            if (prefix > 0) {
                val last = previous[prefix - 1]
                val end = rows.indexOfLast { it is ConversationRow.Footer && it.turn === last }
                if (end >= 0) addAll(rows.subList(0, end + 1)) else prefix = 0
            }
            for (i in prefix until turns.size) appendTurn(turns[i], expanded)
        }
        previous = turns
        expansion = expanded
        rows = next
        return next
    }
}

private fun MutableList<ConversationRow>.appendTurn(turn: Turn, expanded: Map<String, Boolean>) {
    val running = turn.status == TurnStatus.Running
    val open = expanded[processExpansionKey(turn)] == true
    if (turn.user != null) add(ConversationRow.User(turn))
    // A streaming reply still belongs in the main chat. Once another tool
    // starts, the earlier assistant text becomes part of the work process.
    val replies = if (running) {
        val start = turn.blocks.indexOfLast { it !is Block.Text } + 1
        turn.blocks.subList(start, turn.blocks.size).filterIsInstance<Block.Text>()
    } else finalReplyBlocks(turn)
    val process = if (running) turn.blocks.subList(0, turn.blocks.size - replies.size)
    else {
        val replyKeys = replies.mapTo(hashSetOf()) { it.key }
        turn.blocks.filterNot { it is Block.Text && it.key in replyKeys }
    }
    if (process.isNotEmpty() || replies.isNotEmpty() || running || turn.error != null || turn.endReason != null) {
        add(ConversationRow.Header(turn, open, process))
    }
    fun addProcess() {
        var position = 0
        while (position < process.size) {
            val block = process[position]
            if (block !is Block.Tool) {
                if (block is Block.Text) add(ConversationRow.Text(turn, block, isReply = false))
                else add(ConversationRow.Step(turn, block, running && position == process.lastIndex, false))
                position++
                continue
            }
            val start = position
            position++
            while (position < process.size && block.groupsWith(process[position])) position++
            val tools = process.subList(start, position).filterIsInstance<Block.Tool>()
            val live = running && block.state == ToolState.Running
            val grouped = tools.size >= 2
            val groupKey = "${turn.key}/group/${tools.first().key}"
            val groupOpen = expanded[groupKey] == true
            if (grouped) add(ConversationRow.Group(turn, tools, groupOpen, groupKey))
            if (!grouped || groupOpen) tools.forEach { add(ConversationRow.Step(turn, it, live, grouped)) }
        }
    }
    if (open) addProcess()
    replies.forEach { add(ConversationRow.Text(turn, it, isReply = true)) }
    if (!running) add(ConversationRow.Outcome(turn))
    add(ConversationRow.Footer(turn))
}
