package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnCommandResult
import io.github.jackwener.dsh.core.session.TurnCommandState
import io.github.jackwener.dsh.core.session.TurnStatus
import io.github.jackwener.dsh.core.session.WORKDIR_CHANGE

// Keep the unfinished edge out of Markdown. Only previews pass here, never stored replies.
// A leading-pipe table is one layout unit: publishing a new width for each cell moves all rows.
internal fun stableStreamPrefix(text: String): String {
    val end = text.indexOfLast { !it.isWhitespace() } + 1
    if (end == 0) return ""
    val start = text.lastIndexOf('\n', end - 1) + 1
    val line = text.substring(start, end).trimStart()
    if (line.startsWith('|') && text.substring(end).count { it == '\n' } < 2) {
        var table = start
        while (table > 0) {
            val prior = text.lastIndexOf('\n', table - 2) + 1
            if (!text.substring(prior, table - 1).trimStart().startsWith('|')) break
            table = prior
        }
        return text.substring(0, table).trimEnd()
    }
    if (end == text.length) {
        // A partial fence, list marker or heading should not flash as a paragraph.
        if (line.all { it in "#*-+~" || it == '`' } ||
            (line.startsWith("```") && line.length < 24)) {
            return text.substring(0, start).trimEnd()
        }
        val label = line.lastIndexOf('[')
        if (label >= 0 && line.length - label < 512) {
            val close = line.indexOf(']', label)
            if (close < 0 || close == line.lastIndex ||
                (line[close + 1] == '(' && line.indexOf(')', close) < 0)) {
                return text.substring(0, end - line.length + label).trimEnd()
            }
        }
        if (text.last().isHighSurrogate()) return text.dropLast(1)
    }
    return if (end == text.length) text else text.substring(0, end)
}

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
    data class Text(override val turn: Turn, val block: Block.Text, val isReply: Boolean, val directory: String?, val ordinal: Int) : ConversationRow {
        // Preview attempts and persisted messages have different log keys. The text slot survives both.
        override val key = "${turn.key}/text/$ordinal"
    }
    /** A finished turn's files, end card and error, right under its reply (对照稿 v1). */
    data class Outcome(override val turn: Turn, val directory: String?) : ConversationRow { override val key = "${turn.key}/outcome" }
    data class Footer(override val turn: Turn, val directory: String?) : ConversationRow { override val key = "${turn.key}/footer" }
}

// Keep the disclosure choice when a running reply finishes.
internal fun processExpansionKey(turn: Turn) = "${turn.key}/process"

// Never fold active calls, failures, progress messages or system notices.
private fun Block.foldKey(): String? {
    if (this !is Block.Tool || state != ToolState.Done) return null
    val info = ToolPresentation.info(name)
    val canFold = when (info.body) {
        BodyKind.Question, BodyKind.Screen -> false
        BodyKind.Terminal -> when (TurnCommandResult.from(this).state) {
            TurnCommandState.PASSED, TurnCommandState.UNKNOWN -> true
            else -> false
        }
        else -> true
    }
    if (!canFold) return null
    return if (info.activity == Activity.Other) "other/$name" else info.activity.name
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
    var directory: String? = null
    conversation.turns.forEach { directory = appendTurn(it, expanded, directory) }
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
        val next = buildList<ConversationRow>(rows.size) {
            if (prefix > 0) {
                val last = previous[prefix - 1]
                val end = rows.indexOfLast { it is ConversationRow.Footer && it.turn === last }
                if (end >= 0) addAll(rows.subList(0, end + 1)) else prefix = 0
            }
            // The last retained footer carries the directory as of that turn, including after edits.
            var directory = (lastOrNull() as? ConversationRow.Footer)?.directory
            for (i in prefix until turns.size) directory = appendTurn(turns[i], expanded, directory)
        }
        previous = turns
        expansion = expanded
        rows = next
        return next
    }
}

private fun MutableList<ConversationRow>.appendTurn(
    turn: Turn, expanded: Map<String, Boolean>, previousDirectory: String?,
): String? {
    val change = turn.blocks.lastOrNull { it is Block.Notice && it.kind == WORKDIR_CHANGE } as? Block.Notice
    val directory = change?.text ?: previousDirectory
    val running = turn.status == TurnStatus.Running
    if (turn.user != null) add(ConversationRow.User(turn))
    // Keep earlier messages visible when tools arrive. Only the final reply owns its artifacts.
    val replies = if (running) {
        val start = turn.blocks.indexOfLast { it !is Block.Text } + 1
        turn.blocks.subList(start, turn.blocks.size).filterIsInstance<Block.Text>()
    } else finalReplyBlocks(turn)
    val process = if (running) turn.blocks.subList(0, turn.blocks.size - replies.size)
    else {
        val replyKeys = replies.mapTo(hashSetOf()) { it.key }
        turn.blocks.filterNot { it is Block.Text && it.key in replyKeys }
    }
    var ordinal = appendProcessRows(turn, process, replies.isNotEmpty(), expanded)
    replies.forEach { add(ConversationRow.Text(turn, it, isReply = true, directory = directory, ordinal = ordinal++)) }
    if (!running) add(ConversationRow.Outcome(turn, directory))
    add(ConversationRow.Footer(turn, directory))
    return directory
}

// A bridge already separates its commentary from the final answer. Share the
// actual folding and grouping rules without classifying commentary a second time.
internal fun MutableList<ConversationRow>.appendProcessRows(
    turn: Turn, process: List<Block>, hasReply: Boolean, expanded: Map<String, Boolean>,
): Int {
    val running = turn.status == TurnStatus.Running
    val open = running || expanded[processExpansionKey(turn)] == true
    val steps = if (running) process else process.filterNot { it is Block.Text }
    if (!running && (process.isNotEmpty() || hasReply || turn.error != null || turn.endReason != null)) {
        add(ConversationRow.Header(turn, open, steps))
    }
    var ordinal = 0
    fun addProcess() {
        var position = 0
        while (position < process.size) {
            val start = position
            position++
            val activity = process[start].foldKey()
            if (activity != null) {
                while (position < process.size && process[position].foldKey() == activity) position++
            }
            val run = process.subList(start, position)
            val tools = run.filterIsInstance<Block.Tool>()
            // The finished turn header already folds a single run. Opening it should show each call.
            val grouped = tools.size > 1 && (running || tools.size != steps.size)
            if (grouped) {
                val key = "${turn.key}/group/${run.first().key}"
                val show = expanded[key] == true
                add(ConversationRow.Group(turn, tools, show, key))
                if (!show) continue
            }
            for (block in run) {
                if (block is Block.Text) add(ConversationRow.Text(turn, block, isReply = false, directory = null, ordinal = ordinal++))
                else {
                    val live = running && when (block) {
                        is Block.Tool -> block.state == ToolState.Running
                        is Block.Reasoning -> !hasReply && block === process.last()
                        is Block.Compaction -> block.live
                        else -> false
                    }
                    add(ConversationRow.Step(turn, block, live, grouped))
                }
            }
        }
    }
    if (open) addProcess() else {
        for (block in process) if (block is Block.Text) {
            add(ConversationRow.Text(turn, block, isReply = false, directory = null, ordinal = ordinal++))
        }
    }
    return ordinal
}
