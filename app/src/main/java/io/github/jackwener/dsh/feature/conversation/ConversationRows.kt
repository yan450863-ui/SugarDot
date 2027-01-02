package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.EndReason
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
    data class Header(override val turn: Turn, val expanded: Boolean, val process: List<Block>,
                      val expansionKey: String = processExpansionKey(turn), val elapsed: Long? = turn.elapsedMs) : ConversationRow {
        override val key = "$expansionKey/header"
        val hasProcess get() = process.isNotEmpty()
    }
    data class Group(override val turn: Turn, val tools: List<Block.Tool>, val expanded: Boolean, val expansionKey: String,
                     val method: String? = null) : ConversationRow {
        override val key = expansionKey
    }
    data class ReplyDivider(override val turn: Turn) : ConversationRow { override val key = "${turn.key}/reply-divider" }
    data class Step(override val turn: Turn, val block: Block, val live: Boolean, val grouped: Boolean) : ConversationRow {
        override val key = "${turn.key}/block/${block.key}"
    }
    data class Text(override val turn: Turn, val block: Block.Text, val isReply: Boolean, val directory: String?, val ordinal: Int) : ConversationRow {
        // Preview attempts and persisted messages have different log keys. The text slot survives both.
        override val key = "${turn.key}/text/$ordinal"
    }
    /** A finished turn's files, end card and error, right under its reply (对照稿 v1). */
    data class Outcome(override val turn: Turn, val directory: String?) : ConversationRow { override val key = "${turn.key}/outcome" }
    data class Footer(override val turn: Turn, val directory: String?, val metrics: ReplyMetrics = turn.metrics()) : ConversationRow {
        override val key = "${turn.key}/footer"
    }
}

// Keep the disclosure choice when a running reply finishes.
internal fun processExpansionKey(turn: Turn) = "${turn.key}/process"

private const val TOOL_GROUP_GAP_MS = 5_000L

// Never fold active calls, failures, progress messages or system notices.
private fun Block.Tool.foldKey(): String? {
    if (state != ToolState.Done) return null
    if (integrationCall() != null || fileActivity(name) != null) return "work"
    if (name == "file_list" || name == "file_stat") return name
    if (name == "desktop_tool") return "desktop/${args?.get("title")}"
    if (name == "linux_output") return args?.get("job_id")?.let { "linux_output/$it" }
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
    return when (info.activity) {
        Activity.Command, Activity.Search, Activity.WebSearch, Activity.WebFetch -> "work"
        Activity.Other -> "other/$name"
        else -> info.activity.name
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

private fun Turn.continuesWith(next: Turn) = when {
    status == TurnStatus.Steered -> number == next.number
    endReason == EndReason.NeedsUser -> next.user != null || next.status == TurnStatus.Running
    else -> false
}

internal fun conversationRows(conversation: Conversation, expanded: Map<String, Boolean>): List<ConversationRow> =
    buildList { appendTurns(conversation.turns, 0, expanded) }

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
            // A new answer or a changed tail also updates the first header of the chain.
            while (prefix > 0 && (previous[prefix - 1].status == TurnStatus.Steered ||
                previous[prefix - 1].endReason == EndReason.NeedsUser)) prefix--
        }
        val next = buildList<ConversationRow>(rows.size) {
            if (prefix > 0) {
                val last = previous[prefix - 1]
                val end = rows.indexOfLast { it is ConversationRow.Footer && it.turn === last }
                if (end >= 0) addAll(rows.subList(0, end + 1)) else prefix = 0
            }
            appendTurns(turns, prefix, expanded)
        }
        previous = turns
        expansion = expanded
        rows = next
        return next
    }
}

private fun MutableList<ConversationRow>.appendTurns(turns: List<Turn>, from: Int, expanded: Map<String, Boolean>) {
    var directory = (lastOrNull() as? ConversationRow.Footer)?.directory
    var start = from
    while (start < turns.size) {
        var end = start
        while (end < turns.lastIndex && turns[end].continuesWith(turns[end + 1])) end++
        val first = turns[start]
        val last = turns[end]
        val key = processExpansionKey(first)
        val metrics = if (start == end) last.metrics() else turns.subList(start, end + 1).combinedMetrics()
        val replies = last.visibleReplies()
        val hasReply = replies.any { it.text.isNotBlank() }
        val open = expanded[key] ?: !(hasReply && last.status == TurnStatus.Completed &&
            last.endReason != EndReason.NeedsUser && last.endReason?.continuable != true)
        if (first.user != null) add(ConversationRow.User(first))
        val headerAt = size
        val allSteps = mutableListOf<Block>()
        for (i in start..end) {
            val turn = turns[i]
            if (i > start && turn.user != null) add(ConversationRow.User(turn))
            val change = turn.blocks.lastOrNull { it is Block.Notice && it.kind == WORKDIR_CHANGE } as? Block.Notice
            directory = change?.text ?: directory
            val texts = if (i == end) replies else turn.visibleReplies()
            val process = turn.blocks.filterNot { it is Block.Text && it in texts }
            allSteps.addAll(process)
            var ordinal = appendProcessBody(turn, process, texts.isNotEmpty(), expanded, open)
            if (i == end && open && hasReply && last.status != TurnStatus.Running && allSteps.isNotEmpty())
                add(ConversationRow.ReplyDivider(last))
            texts.forEach { add(ConversationRow.Text(turn, it, isReply = true, directory = directory, ordinal = ordinal++)) }
            if (turn.status != TurnStatus.Running) add(ConversationRow.Outcome(turn, directory))
        }
        if (allSteps.isNotEmpty() || last.status == TurnStatus.Running ||
            (last.status != TurnStatus.Steered && (hasReply || last.error != null || last.endReason != null))) {
            add(headerAt, ConversationRow.Header(last, open, allSteps, key, metrics.elapsed))
        }
        add(ConversationRow.Footer(last, directory, metrics))
        start = end + 1
    }
}

private fun Turn.visibleReplies(): List<Block.Text> {
    if (status != TurnStatus.Running) return finalReplyBlocks(this)
    val start = blocks.indexOfLast { it !is Block.Text } + 1
    return blocks.subList(start, blocks.size).filterIsInstance<Block.Text>()
}

// A bridge already separates its commentary from the final answer. Share the
// actual folding and grouping rules without classifying commentary a second time.
internal fun MutableList<ConversationRow>.appendProcessRows(
    turn: Turn, process: List<Block>, hasReply: Boolean, expanded: Map<String, Boolean>,
): Int {
    val processKey = processExpansionKey(turn)
    val finalReply = hasReply && process.none { it is Block.Tool && it.state == ToolState.Running }
    val open = expanded[processKey] ?: !finalReply
    val hasHeader = if (turn.status == TurnStatus.Steered) process.isNotEmpty()
        else turn.status == TurnStatus.Running || process.isNotEmpty() || hasReply || turn.error != null || turn.endReason != null
    if (hasHeader) {
        add(ConversationRow.Header(turn, open, process))
    }
    val ordinal = appendProcessBody(turn, process, hasReply, expanded, open)
    if (open && hasReply && process.isNotEmpty()) add(ConversationRow.ReplyDivider(turn))
    return ordinal
}

private fun MutableList<ConversationRow>.appendProcessBody(
    turn: Turn, process: List<Block>, hasReply: Boolean, expanded: Map<String, Boolean>, open: Boolean,
): Int {
    val running = turn.status == TurnStatus.Running
    // Hidden commentary still occupies its text slot, so disclosure never rekeys the reply.
    if (!open) return process.count { it is Block.Text }
    var ordinal = 0
    var position = 0
    while (position < process.size) {
        val start = position++
        val block = process[start]
        if (block is Block.Text) {
            add(ConversationRow.Text(turn, block, isReply = false, directory = null, ordinal = ordinal++))
            continue
        }
        val activity = (block as? Block.Tool)?.foldKey()
        if (activity != null) {
            // Parallel calls can finish out of order. Split only after the whole batch was idle.
            var lastEnd = block.endTime ?: block.startTime
            while (position < process.size) {
                val next = process[position] as? Block.Tool ?: break
                if (next.startTime - lastEnd > TOOL_GROUP_GAP_MS || next.foldKey() != activity) break
                lastEnd = maxOf(lastEnd, next.endTime ?: next.startTime)
                position++
            }
        }
        if (position - start > 1) {
            val tools = process.subList(start, position).filterIsInstance<Block.Tool>()
            val integration = tools.first().integrationCall()
            val key = "${turn.key}/group/${block.key}"
            val show = expanded[key] == true
            add(ConversationRow.Group(turn, tools, show, key))
            if (!show) continue
            if (integration == null || tools.any { it.integrationCall()?.server != integration.server }) {
                tools.forEach { add(ConversationRow.Step(turn, it, live = false, grouped = true)) }
                continue
            }
            for ((method, calls) in tools.groupBy { it.integrationCall()!!.method }) {
                if (calls.size > 1) {
                    val methodKey = "$key/method/$method"
                    val visible = expanded[methodKey] == true
                    add(ConversationRow.Group(turn, calls, visible, methodKey, method))
                    if (!visible) continue
                }
                calls.forEach { add(ConversationRow.Step(turn, it, live = false, grouped = true)) }
            }
        } else {
            val live = running && when (block) {
                is Block.Tool -> block.state == ToolState.Running
                is Block.Reasoning -> !hasReply && block === process.last()
                is Block.Compaction -> block.live
                else -> false
            }
            add(ConversationRow.Step(turn, block, live, grouped = false))
        }
    }
    return ordinal
}

// A disclosure owns only the rows before the next sibling or the reply.
internal fun List<ConversationRow>.disclosureRows(key: String): Set<String> = buildSet {
    val start = this@disclosureRows.indexOfLast {
        (it is ConversationRow.Header && it.expansionKey == key) || (it is ConversationRow.Group && it.key == key)
    }
    if (start < 0) return@buildSet
    val owner = this@disclosureRows[start]
    val tools = (owner as? ConversationRow.Group)?.tools?.mapTo(hashSetOf()) { it.key }
    for (i in start + 1..this@disclosureRows.lastIndex) {
        val row = this@disclosureRows[i]
        if (row is ConversationRow.Footer || row is ConversationRow.Header) break
        if (tools != null && row.turn !== owner.turn) break
        val child = when (row) {
            is ConversationRow.Group -> tools == null || row.key.startsWith("$key/method/")
            is ConversationRow.Step -> tools == null || row.block.key in tools
            is ConversationRow.Text -> tools == null && !row.isReply
            is ConversationRow.ReplyDivider -> tools == null
            else -> false
        }
        if (child) add(row.key) else if (tools != null) break
    }
}

// Only animate the joining tools. Progress and later calls keep their lazy keys.
internal fun List<ConversationRow>.joiningTools(): Set<String> = buildSet {
    for (i in this@joiningTools.indices.reversed()) {
        val row = this@joiningTools[i]
        if (row.turn.key != this@joiningTools.last().turn.key) break
        if (row is ConversationRow.Group && row.method == null) {
            row.tools.drop(1).forEach { add(it.key) }
        }
    }
}

internal fun List<ConversationRow>.stageToolBatch(joining: Set<String>): List<ConversationRow> {
    if (joining.isEmpty()) return this
    val start = indexOfFirst { it.turn === last().turn && it is ConversationRow.Group && it.tools.any { t -> t.key in joining } }
    if (start < 0) return this
    return buildList {
        addAll(this@stageToolBatch.subList(0, start))
        for (i in start..this@stageToolBatch.lastIndex) {
            when (val row = this@stageToolBatch[i]) {
                is ConversationRow.Group -> {
                    val previous = row.tools.filterNot { it.key in joining }
                    if (previous.size >= 2) add(row.copy(tools = previous))
                    // Keep the first standalone row in place until its group header is ready.
                    if (!row.expanded) row.tools.filter { previous.size < 2 || it.key in joining }.forEach {
                        add(ConversationRow.Step(row.turn, it, live = false, grouped = false))
                    }
                }
                else -> add(row)
            }
        }
    }
}
