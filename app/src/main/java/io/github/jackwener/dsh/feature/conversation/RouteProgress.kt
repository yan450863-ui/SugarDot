package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.remote.DesktopReply
import io.github.jackwener.dsh.core.session.*

internal data class RouteProgress(
    val label: Int,
    val since: Long?,
    val lastContentAt: Long? = null,
    val retry: LlmRetry? = null,
    val observed: Boolean = false,
    val httpStatus: Int? = retry?.httpStatus,
) {
    val returning get() = label == R.string.work_returning
    val thinking get() = label == R.string.sugar_generating_thinking
    val waiting get() = label == R.string.work_wait_first || label == R.string.run_waiting_model
}

internal fun routeFailureLabel(reason: RetryReason, status: Int?) = when (reason) {
    RetryReason.Network -> R.string.work_disconnected
    RetryReason.Timeout -> R.string.work_timeout
    RetryReason.RateLimit -> R.string.work_rate_limit
    RetryReason.Server -> R.string.work_server_error
    RetryReason.Quota -> R.string.work_quota
    RetryReason.Response -> R.string.work_bad_reply
    RetryReason.Unknown -> when (status) {
        401 -> R.string.work_auth_failed
        402 -> R.string.work_payment
        403 -> R.string.work_denied
        else -> R.string.work_request_failed
    }
}

internal fun routeFailure(code: String?, status: Int?): RouteProgress {
    val reason = retryReason(code?.uppercase(), status)
    return RouteProgress(routeFailureLabel(reason, status), null, httpStatus = status)
}

// Only request milestones change the clock. Title, usage and housekeeping events must not restart it.
internal fun SessionLive.routeProgress(turn: Turn?): RouteProgress? {
    if (!running) {
        if (turn?.status != TurnStatus.Failed) return null
        val error = turn.error
        return routeFailure(error?.code, error?.modelHttpStatus())
    }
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
    val retry = (active?.blocks?.lastOrNull() as? Block.Notice)?.retry
    val preview = assistantPreview?.takeIf { active == null || it.turn == active.number }
    if (preview != null) {
        val phase = when {
            preview.text.isNotEmpty() -> R.string.work_returning
            preview.thinking -> R.string.sugar_generating_thinking
            else -> R.string.work_wait_first
        }
        return RouteProgress(phase, preview.phaseStartedAt.takeIf { it > 0 }, preview.lastContentAt,
            retry = retry?.takeIf { phase == R.string.work_wait_first && it.step == preview.step })
    }
    if (active == null) return RouteProgress(R.string.preparing_turn, runStartedAt)
    val milestone = events.asReversed().firstOrNull { !it.isReplacement() && when (it.type) {
        "turn/start", "step/start", "llm/retry-started", LLM_RETRY, "tool/result", "compaction/start",
        "compaction/end", "assistant/attempt", "assistant/message", "step/end" -> true
        else -> false
    } }?.takeIf { it.time >= active.startTime }
    val since = milestone?.time ?: active.startTime
    return when (milestone?.type) {
        "compaction/start" -> RouteProgress(R.string.compacting, since)
        LLM_RETRY -> if (retry != null) RouteProgress(routeFailureLabel(retry.reason, retry.httpStatus), since, retry = retry)
            else RouteProgress(R.string.run_waiting_model, since)
        "step/start", "llm/retry-started" -> RouteProgress(R.string.work_wait_first, since, retry = retry)
        "assistant/message", "step/end", "tool/result", "compaction/end" -> RouteProgress(R.string.work_next, since)
        else -> RouteProgress(R.string.run_waiting_model, since)
    }
}

// Desktop bridges do not all send phase timestamps. Measure from the first observation in this chat.
internal data class DesktopPhase(val turn: String?, val label: Int, val item: String?, val length: Int,
                                val retry: LlmRetry? = null)

internal fun DesktopReply.routePhase(): DesktopPhase? {
    if (!running) return null
    val tool = activeTools.lastOrNull() ?: messages.lastOrNull()?.tool?.takeIf { it.status == "running" }
    val last = messages.lastOrNull()?.takeIf { liveTurn != null && it.turnId == liveTurn && it.role == "assistant" }
    val issue = summary?.issue
    val retry = issue?.retry?.takeIf { approval == null && tool == null }?.let {
        LlmRetry(0, it, issue.limit, retryReason(issue.code, issue.status), issue.status)
    }
    val label = when {
        approval != null -> R.string.waiting_approval_inline
        tool != null -> R.string.work_tool_running
        retry != null -> if (issue.started) R.string.work_wait_first else routeFailureLabel(retry.reason, retry.httpStatus)
        last?.phase == "reasoning_summary" -> R.string.sugar_generating_thinking
        last != null && last.text.isNotBlank() -> R.string.work_returning
        else -> R.string.run_waiting_model
    }
    val item = approval?.key ?: tool?.title ?: last?.itemId ?: messages.lastOrNull()?.seq?.toString()
    val length = if (approval == null && tool == null && retry == null) last?.text?.length ?: 0 else 0
    return DesktopPhase(liveTurn ?: summary?.turnStart?.toString(), label, item, length, retry)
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
        val samePhase = sameTurn && old.label == phase.label && old.item == phase.item && old.retry == phase.retry
        val since = if (samePhase) progress?.since else now
        // The first snapshot can already contain a long reply. Only a later update proves new content.
        val content = when {
            !sameTurn || phase.length == 0 -> null
            !samePhase || phase.length > old.length -> now
            else -> progress?.lastContentAt
        }
        progress = RouteProgress(phase.label, since, content, retry = phase.retry, observed = true)
        return progress
    }
}
