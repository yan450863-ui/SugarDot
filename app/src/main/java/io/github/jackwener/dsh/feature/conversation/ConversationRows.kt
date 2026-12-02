package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.data.WorkDetails
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnStatus

internal sealed interface ConversationRow {
    val key: String
    val turn: Turn

    data class User(override val turn: Turn) : ConversationRow { override val key = "${turn.key}/user" }
    data class Header(override val turn: Turn, val expanded: Boolean, val hasProcess: Boolean) : ConversationRow {
        override val key = "${turn.key}/header"
    }
    data class Group(override val turn: Turn, val tools: List<Block.Tool>, val live: Boolean, val expanded: Boolean, val expansionKey: String) : ConversationRow {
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
    /** A finished turn's folded step strip; its process opens below it, under the reply. */
    data class Steps(override val turn: Turn, val process: List<Block>, val expanded: Boolean) : ConversationRow {
        override val key = "${turn.key}/steps"
    }
    data class Footer(override val turn: Turn) : ConversationRow { override val key = "${turn.key}/footer" }
}

// Opening a running process must not carry over to the completed process.
internal fun processExpansionKey(turn: Turn) =
    "${turn.key}/process/${if (turn.status == TurnStatus.Running) "running" else "done"}"

internal fun conversationRows(conversation: Conversation, details: WorkDetails, expanded: Map<String, Boolean>): List<ConversationRow> = buildList {
    conversation.turns.forEach { turn ->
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
        if (process.isNotEmpty() || replies.isNotEmpty() || running) add(ConversationRow.Header(turn, open, process.isNotEmpty() || running))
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
                while (position < process.size && process[position] is Block.Tool) position++
                val tools = process.subList(start, position).filterIsInstance<Block.Tool>()
                val live = running && position == process.size
                val grouped = tools.size >= 2 && details != WorkDetails.Detailed
                val groupKey = "${turn.key}/group/${tools.first().key}"
                val groupOpen = expanded[groupKey] == true
                if (grouped) add(ConversationRow.Group(turn, tools, live, groupOpen, groupKey))
                if (!grouped || groupOpen) tools.forEach { add(ConversationRow.Step(turn, it, live, grouped)) }
            }
        }
        // Running: the work streams above the reply being written. Finished (对照稿 v1): the reply and its
        // outcome come first, the process folds into a step strip below them.
        if (running) {
            if (open) addProcess()
            replies.forEach { add(ConversationRow.Text(turn, it, isReply = false)) }
        } else {
            replies.forEach { add(ConversationRow.Text(turn, it, isReply = true)) }
            add(ConversationRow.Outcome(turn))
            if (process.isNotEmpty()) {
                add(ConversationRow.Steps(turn, process, open))
                if (open) addProcess()
            }
        }
        add(ConversationRow.Footer(turn))
    }
}
