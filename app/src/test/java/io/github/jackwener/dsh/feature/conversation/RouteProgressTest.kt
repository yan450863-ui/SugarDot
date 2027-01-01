package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.remote.*
import io.github.jackwener.dsh.core.session.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RouteProgressTest {
    private fun event(time: Long, type: String, fields: JsonObjectBuilder.() -> Unit = {}) =
        LoggedEvent(time, type, time, buildJsonObject { put("turn", 1); put("step", 1); fields() })
    private val live = SessionLive("s", running = true, runStartedAt = 1000,
        events = listOf(event(1000, "turn/start"), event(1200, "step/start")))
    private fun SessionLive.progress() = routeProgress(Projector.conversation(events, running).turns.lastOrNull())
    private fun SessionLive.frame(time: Long, phase: String, text: String = "", id: String = "a") =
        withAssistantFrame(event(time, "frame") { put("attemptId", id); put("phase", phase); put("text", text) }.data, time)

    @Test fun framesSplitPhaseTimeFromLastContentAndResetOnRetry() {
        val waiting = live.frame(1300, "start")
        assertEquals(RouteProgress(R.string.work_wait_first, 1300), waiting.progress())
        val thinking = waiting.frame(2500, "thinking")
        assertEquals(RouteProgress(R.string.sugar_generating_thinking, 2500), thinking.progress())
        val reply = thinking.frame(3100, "thinking", "摘要").frame(4200, "append", "甲").frame(5400, "append", "乙")
        assertEquals(RouteProgress(R.string.work_returning, 4200, 5400), reply.progress())
        assertEquals(2500L, reply.assistantPreview?.firstResponseAt)
        val retry = reply.frame(8500, "start", id = "b").frame(8800, "append", "旧帧")
        assertEquals(RouteProgress(R.string.work_wait_first, 8500), retry.progress())
        assertNull(retry.assistantPreview?.firstResponseAt)
        assertNull(reply.idle().progress())
    }

    @Test fun retryDelayAndNewAttemptHaveDifferentClocks() {
        val retry = live.copy(events = live.events + event(3000, LLM_RETRY) { put("retry", 2) } + event(4000, "session/title"))
        assertEquals(2, retry.progress()?.retry?.attempt)
        assertEquals(3000L, retry.progress()?.since)
        val resumed = retry.copy(events = retry.events + event(6000, "llm/retry-started"))
        assertEquals(RouteProgress(R.string.work_wait_first, 6000, retry = retry.progress()?.retry), resumed.progress())
    }

    @Test fun rateLimitRemainsVisibleUntilReasoningAndSurvivesInRequestDetails() {
        val events = live.events + event(2100, "assistant/attempt") + event(3000, LLM_RETRY) {
            put("retry", 2); put("maxRetries", 3)
            putJsonObject("failure") { put("status", 429); put("message", "private") }
        }
        val retry = LlmRetry(1, 2, 3, RetryReason.RateLimit, 429)
        val blocked = live.copy(events = events)
        assertEquals(RouteProgress(R.string.work_rate_limit, 3000, retry = retry), blocked.progress())
        val resumed = blocked.copy(events = events + event(4400, "llm/retry-started")).frame(4500, "start")
        assertEquals(RouteProgress(R.string.work_wait_first, 4500, retry = retry), resumed.progress())
        val thinking = resumed.frame(5100, "thinking", "摘要").progress()!!
        assertTrue(thinking.thinking)
        assertFalse(thinking.returning)
        assertNull(thinking.retry)
        val rows = Projector.latestRequests(resumed.events + event(6300, "assistant/message"), 1000)
        assertEquals(retry, rows.first().retry)
        assertNull(rows.last().retry)
    }

    @Test fun terminalErrorShowsOnlyCategoryAndStatusAndNeverKeepsTicking() {
        val failed = live.copy(running = false, events = live.events + event(3100, "turn/end") {
            putJsonObject("reason") {
                put("kind", "error")
                putJsonObject("error") { put("message", "HTTP 401 private") }
            }
        })
        assertEquals(RouteProgress(R.string.work_auth_failed, null, httpStatus = 401), failed.progress())
        assertEquals(R.string.work_quota, routeFailure("ACCOUNT_QUOTA", 429).label)
        assertEquals(R.string.work_disconnected, routeFailure("STREAM_CLOSED", null).label)
        assertEquals(R.string.work_server_error, routeFailure(null, 503).label)
        assertEquals(R.string.work_timeout, routeFailure(null, 504).label)
        assertEquals(R.string.work_denied, routeFailure(null, 403).label)
    }

    @Test fun desktopDistinguishesRetryThinkingAndReply() {
        val clock = DesktopRouteClock()
        val msg = DesktopMessage(1, "assistant", "摘要", turnId = "id", phase = "reasoning_summary")
        val page = DesktopReply(running = true, liveTurn = "id", messages = listOf(msg))
        val issue = DesktopRouteIssue(status = 503, retry = 1, limit = 3)
        fun read(problem: DesktopRouteIssue?, now: Long) = clock.observe(page.copy(summary = DesktopMetrics(issue = problem)).routePhase(), now)!!
        assertEquals(R.string.work_server_error, read(issue, 1000).label)
        assertEquals(1000L, read(issue, 2100).since)
        assertEquals(2500L, read(issue.copy(retry = 2), 2500).since)
        assertTrue(read(issue.copy(started = true), 3000).waiting)
        assertTrue(read(null, 4500).thinking)
        val returned = clock.observe(page.copy(messages = listOf(msg.copy(phase = null))).routePhase(), 5100)!!
        assertTrue(returned.returning)
        assertEquals(5100L, returned.since)
    }

    @Test fun gatesOverrideToolsAndDoNotRestartWhenAnotherQuestionQueues() {
        val tool = live.copy(events = live.events + event(2700, "tool/call") { put("name", "read"); put("callId", "a") })
        assertEquals(RouteProgress(R.string.act_read_live, 2700), tool.progress())
        val question = tool.withPending(PendingQuestion("one", "s", emptyList())).copy(pendingSince = 3200)
        val queued = question.withPending(PendingQuestion("two", "s", emptyList()))
        assertEquals(RouteProgress(R.string.waiting_answer_inline, 3200), queued.progress())
        assertEquals(RouteProgress(R.string.waiting_unlock, 4000), queued.copy(waitingForUnlock = true, unlockSince = 4000).progress())
        assertEquals(tool.progress(), queued.withoutAnyPending().progress())
        assertEquals(R.string.waiting_network, live.copy(waitingForNetwork = true).progress()?.label)
        assertEquals(R.string.preparing_turn, live.copy(startingEngine = true).routeProgress(null)?.label)
    }

    @Test fun desktopDoesNotDateHistoricalTextAsNewContent() {
        val clock = DesktopRouteClock()
        val initial = DesktopPhase("one", R.string.work_returning, "a", 12)
        assertNull(clock.observe(initial, 1000)?.lastContentAt)
        assertNull(clock.observe(initial, 2000)?.lastContentAt)
        val more = initial.copy(length = 21)
        assertEquals(RouteProgress(R.string.work_returning, 1000, 3100, observed = true), clock.observe(more, 3100))
        assertEquals(3100L, clock.observe(more, 4400)?.lastContentAt)
        assertNull(clock.observe(more.copy(turn = "two"), 5100)?.lastContentAt)
        assertNull(clock.observe(null, 6000))
        assertEquals(7300L, clock.observe(initial, 7300)?.since)
    }

    @Test fun desktopOnlyTracksThisTurnAndGivesGatesPriority() {
        val msg = DesktopMessage(1, "assistant", "文字", turnId = "old")
        val page = DesktopReply(running = true, liveTurn = "new", messages = listOf(msg))
        assertEquals(R.string.run_waiting_model, page.routePhase()?.label)
        val reply = page.copy(messages = listOf(msg.copy(turnId = "new")))
        assertEquals(R.string.work_returning, reply.routePhase()?.label)
        val log = DesktopMessage(2, "tool", "", tool = DesktopTool("read", "running"))
        assertEquals(R.string.work_tool_running, page.copy(messages = listOf(log)).routePhase()?.label)
        val tool = reply.copy(activeTools = listOf(DesktopTool("read", "running")))
        assertEquals(R.string.work_tool_running, tool.routePhase()?.label)
        assertEquals(R.string.waiting_approval_inline, tool.copy(approval = DesktopApproval("1", "cmd", "", "")).routePhase()?.label)
        assertNull(reply.copy(running = false).routePhase())
    }
}
