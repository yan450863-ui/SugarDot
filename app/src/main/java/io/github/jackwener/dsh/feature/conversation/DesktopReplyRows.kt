package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.remote.DesktopMessage

private val DesktopMessage.isProcess get() = tool != null || phase == "commentary" || phase == "reasoning_summary"

internal data class DesktopReplyRow(val message: DesktopMessage, val process: List<DesktopMessage> = emptyList()) {
    val key get() = process.firstOrNull()?.seq ?: message.seq
    val processOnly get() = message.isProcess
    val hasBody get() = !processOnly && message.text.isNotBlank()
    fun contains(seq: Long) = message.seq == seq || process.any { it.seq == seq }
}

// Older Codex bridges send one item per progress update without a phase field.
// Keep the history and its sequence numbers intact for pagination and searching.
internal fun desktopReplyRows(messages: List<DesktopMessage>, codex: Boolean): List<DesktopReplyRow> = buildList {
    var first = 0
    while (first < messages.size) {
        var last = first
        if ((codex || messages[first].isProcess) && messages[first].role in setOf("assistant", "tool")) {
            while (last < messages.lastIndex) {
                val current = messages[last]
                val next = messages[last + 1]
                if (next.role != "assistant" && next.role != "tool" || current.stats != null ||
                    current.phase == "final_answer" || // Paged Codex sequences include private or unsupported items that were skipped.
                    codex && next.seq != current.seq + 1 && (current.turnId == null || next.turnId == null) ||
                    current.turnId != null && next.turnId != null && current.turnId != next.turnId) break
                last++
            }
        }
        val tail = messages[last]
        val end = if (tail.isProcess) last + 1 else last
        add(DesktopReplyRow(tail, messages.subList(first, end)))
        first = last + 1
    }
}

internal fun io.github.jackwener.dsh.core.remote.DesktopReply.needsToolRow() =
    running && (messages.isEmpty() || messages.last().role in setOf("user", "command"))
