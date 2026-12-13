package io.github.jackwener.dsh.core.session

import java.util.concurrent.atomic.AtomicBoolean

internal fun LoggedEvent.belongsToTurn(turn: Int?): Boolean = data.i("turn")?.let { it == turn } ?: true

internal fun LoggedEvent.isUserDelivery(): Boolean {
    if (type != "user/message" || seq < 0 || isReplacement()) return false
    val source = data.o("source")?.s("kind")
    return source == null || source == "user"
}

/**
 * Decide from the app's durable events after the lost peer has drained. SDK notifications can
 * precede the SDK journal write. Resuming the SDK alone cannot prove a tool did not already run.
 */
internal sealed interface SessionRecovery {
    /** A terminal event beat the idle notification. Clear the stale running flag without a new turn. */
    data object Settled : SessionRecovery

    /** Preserve pending input as draft and offer explicit continuation, never resend the prompt. */
    data object NeedsUser : SessionRecovery

    /** Only schedule this instance when autoContinued.add(id) succeeds for this particular loss. */
    class Resume internal constructor(live: SessionLive, private val attempt: Int) : SessionRecovery {
        private val session = live.sessionId
        private val host = live.hostId
        private val count = live.events.size
        private val tail = live.events.last().seq
        private val claimed = AtomicBoolean()

        // Call immediately before dispatch, after the backoff and the foreground check. The only
        // intervening event allowed is this recovery's notice. Stop, a new attempt or a late
        // terminal/tool event must invalidate the scheduled continuation even if running is true.
        fun claim(live: SessionLive, currentAttempt: Int?): Boolean {
            if (!claimed.compareAndSet(false, true) || currentAttempt != attempt ||
                live.sessionId != session || live.hostId != host || !live.running || !live.startingEngine ||
                live.waitingForNetwork || live.hasPendingRequest || live.steers.isNotEmpty() ||
                live.events.size != count + 1 || live.events[count - 1].seq != tail) return false
            val notice = live.events.last()
            return notice.seq < 0 && notice.type == "app/notice" && notice.data.s("kind") == ENGINE_RECOVERING
        }
    }

    companion object {
        /** Also used for rows left running at process death, where no automatic prompt is sent. */
        fun settled(events: List<LoggedEvent>): Boolean {
            val start = events.indexOfLast { it.type == "turn/start" }
            val turn = events.getOrNull(start)?.data?.i("turn")
            for (i in events.lastIndex downTo start + 1) {
                val event = events[i]
                if (event.isReplacement()) continue
                if (event.isUserDelivery()) return false
                if (event.type == "app/notice" && event.data.s("kind") in CONTINUATION_NOTICES) return false
                if (turn != null && !event.belongsToTurn(turn)) continue
                when (event.type) {
                    "turn/end", "app/stopped", "app/error", TURN_OUTCOME -> return true
                }
            }
            return false
        }

        /** Evaluate after preserving a partial reply, before appending ENGINE_RECOVERING. */
        fun afterLoss(live: SessionLive, attempt: Int?): SessionRecovery {
            val events = live.events
            if (settled(events)) return Settled
            if (attempt == null || !live.running || live.startingEngine || live.waitingForNetwork ||
                live.hasPendingRequest || live.steers.isNotEmpty()) return NeedsUser
            val start = events.indexOfLast { it.type == "turn/start" }
            val turn = events.getOrNull(start)?.data?.i("turn") ?: return NeedsUser
            var delivered = false
            for (i in start + 1 until events.size) {
                val event = events[i]
                if (event.isReplacement() || !event.belongsToTurn(turn)) continue
                // A lost result is ambiguous too. A command may have finished, or a background
                // job may still be running. Never infer safety from an exit code or tool output.
                when (event.type) {
                    "tool/call", "tool/result", BROWSER_DOWNLOAD_SAVED, "assistant/message" -> return NeedsUser
                    "app/notice" -> if (event.data.s("kind") in CONTINUATION_NOTICES) return NeedsUser
                    "user/message" -> if (event.isUserDelivery()) {
                        if (textOf(event.data["content"]).startsWith(APP_PROMPT_PREFIX)) return NeedsUser
                        delivered = true
                    }
                }
            }
            return if (delivered) Resume(live, attempt) else NeedsUser
        }
    }
}
