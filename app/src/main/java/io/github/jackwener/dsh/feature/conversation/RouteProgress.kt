package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.remote.DesktopReply
import io.github.jackwener.dsh.core.session.*

internal data class RouteProgress(
    val label: Int,
    val since: Long?,
    val lastContentAt: Long? = null,
    val retry: LlmRetry? = null,
    val receiving: Boolean = false,
    val observed: Boolean = false,
)

// Only request milestones change the clock. Title, usage and housekeeping events must not restart it.
internal fun SessionLive.routeProgress(turn: Turn?): RouteProgress? {
    if (!running) return null
    val active = turn?.takeIf { it.status == TurnStatus.Running }
    val activity = sessionActivity(this, active)
    val label = sessionActivityLabel(activity)
    when (activity.kind) {
        SessionActivityKind.Starting, SessionActivityKind.Offline -> return RouteProgress(label, runStartedAt)
        SessionActivityKind.Unlock -> return RouteProgress(label, unlockSince)
        SessionActivityKind.Approval, SessionActivityKind.Question, SessionActivityKind.Takeover ->
            return RouteProgress(label, pendingSince)
        SessionActivityKind.Tool -> return RouteProgress(label, activity.tool?.startTime)
        else -> Unit
    }
    val preview = assistantPreview?.takeIf { active == null || it.turn == active.number }
    if (preview != null) {
        val phase = when {
            preview.text.isNotEmpty() -> R.string.run_replying
            preview.thinking -> R.string.sugar_generating_thinking
            else -> R.string.work_wait_first
        }
        return RouteProgress(phase, preview.phaseStartedAt.takeIf { it > 0 }, preview.lastContentAt,
            receiving = preview.firstResponseAt != null)
    }
    if (active == null) return RouteProgress(R.string.preparing_turn, runStartedAt)
    val milestone = events.asReversed().firstOrNull { !it.isReplacement() && when (it.type) {
        "turn/start", "step/start", "llm/retry-started", LLM_RETRY, "tool/result", "compaction/start",
        "compaction/end", "assistant/attempt", "assistant/message", "step/end" -> true
        else -> false
    } }?.takeIf { it.time >= active.startTime }
    val since = milestone?.time ?: active.startTime
    val retry = (active.blocks.lastOrNull() as? Block.Notice)?.retry
    return when (milestone?.type) {
        "compaction/start" -> RouteProgress(R.string.compacting, since)
        LLM_RETRY -> RouteProgress(R.string.run_waiting_model, since, retry = retry)
        "step/start", "llm/retry-started" -> RouteProgress(R.string.work_wait_first, since)
        "assistant/message", "step/end", "tool/result", "compaction/end" -> RouteProgress(R.string.work_next, since)
        else -> RouteProgress(R.string.run_waiting_model, since)
    }
}

// Desktop bridges do not all send phase timestamps. Measure from the first observation in this chat.
internal data class DesktopPhase(val turn: String?, val label: Int, val item: String?, val length: Int)

internal fun DesktopReply.routePhase(): DesktopPhase? {
    if (!running) return null
    val tool = activeTools.lastOrNull()
    val last = messages.lastOrNull()?.takeIf { liveTurn != null && it.turnId == liveTurn && it.role == "assistant" }
    val label = when {
        approval != null -> R.string.waiting_approval_inline
        tool != null -> R.string.work_tool_running
        last?.phase == "reasoning_summary" -> R.string.sugar_generating_thinking
        last != null && last.text.isNotBlank() -> R.string.run_replying
        else -> R.string.run_waiting_model
    }
    val item = approval?.key ?: tool?.title ?: last?.itemId ?: messages.lastOrNull()?.seq?.toString()
    return DesktopPhase(liveTurn, label, item, if (approval == null && tool == null) last?.text?.length ?: 0 else 0)
}

internal class DesktopRouteClock {
    private var previous: DesktopPhase? = null
    private var progress: RouteProgress? = null

    fun observe(phase: DesktopPhase?, now: Long): RouteProgress? {
        val old = previous
        previous = phase
        if (phase == null) {
            progress = null
            return null
        }
        val sameTurn = old != null && old.turn == phase.turn
        val samePhase = sameTurn && old.label == phase.label && old.item == phase.item
        val since = if (samePhase) progress?.since else now
        // The first snapshot can already contain a long reply. Only a later update proves new content.
        val content = when {
            !sameTurn || phase.length == 0 -> null
            !samePhase || phase.length > old.length -> now
            else -> progress?.lastContentAt
        }
        progress = RouteProgress(phase.label, since, content, receiving = phase.length > 0, observed = true)
        return progress
    }
}
