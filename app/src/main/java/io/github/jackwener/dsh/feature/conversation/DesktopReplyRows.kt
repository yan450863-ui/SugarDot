package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.remote.DesktopMessage

internal data class DesktopReplyRow(val message: DesktopMessage, val process: List<DesktopMessage> = emptyList()) {
    val key get() = process.firstOrNull()?.seq ?: message.seq
    val processOnly get() = message.tool != null || message.phase == "commentary"
    fun contains(seq: Long) = message.seq == seq || process.any { it.seq == seq }
}

// Older Codex bridges send one item per progress update without a phase field.
// Keep the history and its sequence numbers intact for pagination and searching.
internal fun desktopReplyRows(messages: List<DesktopMessage>, codex: Boolean): List<DesktopReplyRow> = buildList {
    var first = 0
    while (first < messages.size) {
        var last = first
        if ((codex || messages[first].tool != null || messages[first].phase == "commentary") && messages[first].role in setOf("assistant", "tool")) {
            while (last < messages.lastIndex) {
                val current = messages[last]
                val next = messages[last + 1]
                if (next.role != "assistant" && next.role != "tool" || current.stats != null ||
                    current.phase == "final_answer" || codex && next.seq != current.seq + 1 ||
                    current.turnId != null && next.turnId != null && current.turnId != next.turnId) break
                last++
            }
        }
        val tail = messages[last]
        val end = if (tail.tool != null || tail.phase == "commentary") last + 1 else last
        add(DesktopReplyRow(tail, messages.subList(first, end)))
        first = last + 1
    }
}

internal fun io.github.jackwener.dsh.core.remote.DesktopReply.needsToolRow() =
    running && activeTools.isNotEmpty() && (messages.isEmpty() || messages.last().role == "user")
