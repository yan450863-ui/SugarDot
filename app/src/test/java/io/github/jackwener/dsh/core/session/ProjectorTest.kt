package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.model.Risk
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectorTest {
    @Test fun gitPanelUsesOnlyCompletedReportsInTheCurrentDirectory() {
        val call = ev(1, "tool/call", """{"callId":"g","name":"git_status_update","arguments":"{\"repo\":\"a/b\",\"state\":\"modified\",\"current\":\"topic\",\"main\":\"main\",\"branches\":[\"topic\",\"other\"]}"}""")
        val done = ev(2, "tool/result", """{"message":{"toolCallId":"g","content":"OK"}}""")
        val failed = ev(3, "tool/result", """{"message":{"toolCallId":"g","isError":true}}""")
        fun status(vararg events: LoggedEvent) = Projector.conversation(events.toList(), false).gitStatus
        assertNull(status(call))
        assertNull(status(call, failed))
        val report = checkNotNull(status(call, done))
        assertEquals(listOf("main", "topic", "other"), report.branches)
        assertEquals(done.time, report.updated)
        val detached = checkNotNull(GitStatus.from(ev(3, "tool/call", """{"repo":"a/b","state":"clean","current":"HEAD abc1234"}""").data, 3000))
        assertTrue(detached.branches.isEmpty())
        assertEquals("HEAD abc1234", detached.local)
        assertNull(status(call, done, ev(4, "working-directory/change", """{"cwd":"/another"}""")))
    }

    @Test fun timedOutputIsWeightedByDuration() {
        val a = Turn("a", 1, null, emptyList(), 0, 1000, TurnStatus.Completed, null, Usage(output = 30),
            timedTokens = 30, timedMillis = 1000)
        val b = a.copy(key = "b", usage = Usage(output = 90), timedTokens = 90, timedMillis = 2000)
        assertEquals(40.0, Conversation(listOf(a, b)).averageSpeed!!, 0.001)
        assertNull(Conversation().averageSpeed)
    }

    @Test fun directoryLookupMatchesReplayAndStopsAtLatestValidChange() {
        val changes = listOf(
            ev(1, "working-directory/change", """{"cwd":"/old"}"""),
            ev(2, "working-directory/change", """{"cwd":"/new"}"""),
            ev(3, "working-directory/change", """{"cwd":null}"""),
            ev(4, "working-directory/change", """{"cwd":{}}"""),
            ev(5, "app/notice", """{"cwd":"/ignored"}"""),
        )
        for (end in 0..changes.size) {
            val events = changes.take(end)
            assertEquals(Projector.conversation(events, false).cwd, Projector.workingDirectory(events))
        }
        val log = object : AbstractList<LoggedEvent>() {
            override val size = 10000
            override fun get(index: Int): LoggedEvent {
                check(index == lastIndex) { "Read unrelated history" }
                return changes[1]
            }
        }
        assertEquals("/new", Projector.workingDirectory(log))
    }

    @Test fun previewSharesHistoryWithoutReadingOrMutatingEarlierTurns() {
        val active = Projector.conversation(listOf(ev(1, "turn/start", """{"turn":1}""")), true).turns.single()
        val previous = active.copy(status = TurnStatus.Completed, number = 0)
        var historyReads = 0
        val turns = object : AbstractList<Turn>() {
            override val size = 500
            override fun get(index: Int) = if (index == lastIndex) active else previous.also { historyReads++ }
        }
        val original = Conversation(turns)
        fun frame(text: String) = Projector.withAssistantPreview(original, AssistantReplyPreview("a", 1, 0, text)).turns
        val first = frame("a")
        val next = frame("ab")
        assertEquals(0, historyReads)
        assertEquals(500, next.size)
        assertTrue(next.first() === previous)
        assertTrue(original.turns.last().blocks.isEmpty())
        assertEquals("a", (first.last().blocks.single() as Block.Text).text)
        assertEquals("ab", (next.last().blocks.single() as Block.Text).text)
    }

    @Test fun firstBodyExcludesReasoningToolsAndDiscardedAttempts() {
        val start = ev(1, "turn/start", """{"turn":1}""")
        val tool = ev(2, "assistant/message", """{"firstTokenTime":1400,"message":{"content":[{"type":"tool-call","name":"read"}]}}""")
        val discarded = ev(3, "assistant/attempt", """{"firstTextTime":2200}""")
        val reply = ev(4, "assistant/message", """{"message":{"content":[{"type":"text","text":"Hi"}]},"stream":[
            {"type":"reasoning-chunks","time0":3100,"dt":[]},{"type":"text-chunks","time0":3800,"dt":[]}]}""")
        val body = reply.copy(data = slimAssistantData(reply.data))
        fun project(vararg events: LoggedEvent) = Projector.conversation(listOf(start) + events, true).turns.single()
        assertNull(project(tool, discarded).firstTextLatencyMs)
        assertEquals(2100L, project(body).firstTokenLatencyMs)
        assertEquals(400L, project(tool, discarded, body).firstTokenLatencyMs)
        assertEquals(2800L, project(tool, discarded, body).firstTextLatencyMs)
    }

    @Test fun firstTokenLatencyUsesOnlyRealFirstMessageTiming() {
        fun latency(field: String) = Projector.conversation(listOf(
            ev(1, "turn/start", """{"turn":1}"""),
            ev(2, "assistant/message", """{"message":{},"firstTokenTime":$field}"""),
            ev(3, "assistant/message", """{"message":{},"firstTokenTime":2900}"""),
        ), true).turns.single().firstTokenLatencyMs
        assertEquals(450L, latency("1450"))
        assertNull(latency("null"))
        assertNull(latency("900"))
        assertNull(latency("2200"))
    }

    private fun ev(seq: Long, type: String, json: String, time: Long = seq * 1000) =
        LoggedEvent(seq, type, time, RpcJson.parseToJsonElement(json) as JsonObject)

    @Test fun publicSummarySurvivesSettlementWithoutExposingReasoning() {
        var live = SessionLive("s", running = true)
        fun frame(phase: String, text: String, id: String = "a") {
            live = live.withAssistantFrame(ev(0, "frame", """{"turn":1,"step":2,"attemptId":"$id","phase":"$phase","text":"$text"}""").data)
        }
        frame("start", "")
        frame("thinking", "")
        frame("thinking", "old", "b")
        frame("thinking", "checking")
        frame("thinking", " files")
        val start = ev(0, "turn/start", """{"turn":1}""")
        val active = Projector.withAssistantPreview(Projector.conversation(listOf(start), true), live.assistantPreview)
        assertEquals("checking files", (active.turns.single().blocks.single() as Block.Reasoning).text)
        frame("append", "answer")
        val blocks = Projector.withAssistantPreview(active, live.assistantPreview).turns.single().blocks
        assertEquals(2, blocks.size)
        assertEquals("answer", (blocks.last() as Block.Text).text)
        val data = ev(1, "assistant/message", """{"turn":1,"step":2,"stream":[],"message":{"content":[{"type":"reasoning","text":"hidden"},{"type":"text","text":"answer"}]}}""").data
        fun replay(d: JsonObject) = Projector.conversation(listOf(start, ev(1, "assistant/message", d.toString())), false).turns.single()
        assertTrue(replay(data.withPublicSummary(live.assistantPreview?.copy(step = 3))).process.isEmpty())
        val saved = replay(slimAssistantData(data).withPublicSummary(live.assistantPreview))
        assertEquals("checking files", (saved.process.single() as Block.Reasoning).text)
        assertEquals("answer", saved.reply?.text)
        val old = ev(1, "assistant/message", """{"message":{"source":{"replayState":{"blocks":[{"type":"reasoning","item":"{\"summary\":[{\"type\":\"summary_text\",\"text\":\"public\"},{\"type\":\"reasoning_text\",\"text\":\"hidden\"}]}"}]}}}}""").data
        assertEquals("public", (replay(old).blocks.single() as Block.Reasoning).text)
    }

    @Test fun twentyFourCallsStayInterleavedWithTextDuringStreamingAndReplay() {
        val events = mutableListOf(ev(0, "turn/start", """{"turn":1}"""))
        fun add(type: String, data: String) { events += ev(events.size.toLong(), type, data) }
        repeat(24) { i ->
            add("assistant/message", """{"message":{"content":[{"type":"text","text":"step $i"},{"type":"tool-call","id":"c$i"}]}}""")
            add("tool/call", """{"callId":"c$i","name":"read","arguments":"{}"}""")
            val running = Projector.conversation(events, true).turns.single().blocks
            assertEquals(2 * i + 2, running.size)
            assertEquals(ToolState.Running, (running.last() as Block.Tool).state)
            add("tool/result", """{"message":{"toolCallId":"c$i","content":"result $i"}}""")
        }
        add("assistant/message", """{"message":{"content":"done"}}""")
        add("turn/end", """{"turn":1,"reason":{"kind":"completed"}}""")
        val turn = Projector.conversation(events.map { ev(it.seq, it.type, it.data.toString()) }, false).turns.single()
        assertEquals("done", turn.reply?.text)
        assertEquals(48, turn.process.size)
        turn.process.chunked(2).forEachIndexed { i, (text, tool) ->
            assertEquals("step $i", (text as Block.Text).text)
            assertEquals("c$i", (tool as Block.Tool).callId)
            assertEquals(ToolState.Done, tool.state)
            assertEquals("result $i", tool.result)
        }
    }

    @Test fun finalUsageSurvivesNullHeadersAndUnrelatedTimingFrames() {
        val data = slimAssistantData(ev(1, "assistant/message", """{"usage":null,"stream":[
            {"type":"chunk","time0":1,"dt":[9500],"chunk":{"type":"usage","usage":{"outputTokens":1}}},
            {"type":"text-chunks","time0":1000,"dt":[500]},
            {"type":"tool-call-chunks","time0":1500,"dt":[250]},
            {"type":"chunk","chunk":{"type":"usage","usage":{"outputTokens":30,"cacheReadTokens":0}}}
        ]}""").data)
        assertNull(data["stream"])
        assertEquals(1000L, data.l("firstTokenTime"))
        assertEquals(750L, data.l("outputDurationMs"))
        assertEquals(30L, data.o("usage")?.l("outputTokens"))
        assertEquals(0L, data.o("usage")?.l("cacheReadTokens"))
        val broken = slimAssistantData(ev(2, "assistant/message", """{"stream":[
            {"type":"text-chunks","time0":1000,"dt":[500]},
            {"type":"tool-call-chunks","time0":1700},
            {"type":"chunk","chunk":{"type":"usage","usage":{"outputTokens":40}}}
        ]}""").data)
        assertNull(broken["outputDurationMs"])
        assertEquals(40L, broken.o("usage")?.l("outputTokens"))
    }

    @Test fun retryKeepsOneSafeNoticeUntilTheModelResponds() {
        val start = listOf(
            ev(0, "turn/start", """{"turn":1}"""),
            ev(1, "step/start", """{"turn":1,"step":2}"""),
            ev(2, "assistant/attempt", """{"turn":1,"step":2}"""),
            ev(3, "llm/retry", """{"turn":1,"step":2,"retryId":"r","mode":"normal","retry":1,"maxRetries":5,"failure":{"code":"TRANSPORT"}}"""),
        )
        val first = Projector.conversation(start, true).turns.single().blocks.single() as Block.Notice
        assertEquals(RetryReason.Network, first.retry?.reason)
        val waiting = start + listOf(
            ev(4, "llm/retry-started", """{"turn":1,"step":2,"retryId":"r","retry":1}"""),
            ev(5, "assistant/attempt", """{"turn":1,"step":2}"""),
            ev(6, "llm/retry", """{"turn":1,"step":2,"retryId":"r","mode":"normal","retry":2,"maxRetries":5,
                "provider":"private","policyKey":"private","delayMs":900,"failure":{"code":"TIMEOUT","message":"private","requestId":"private"}}"""),
        )
        val expected = Block.Notice(first.key, "", LLM_RETRY, retry = LlmRetry(2, 2, 5, RetryReason.Timeout))
        assertEquals(expected, Projector.conversation(waiting, true).turns.single().blocks.single())
        val events = waiting + ev(7, "llm/retry-started", """{"turn":1,"step":2,"retryId":"r","retry":2}""")
        val live = Projector.conversation(events, true)
        fun preview(frame: AssistantReplyPreview) = Projector.withAssistantPreview(live, frame).turns.single().blocks
        val frame = AssistantReplyPreview("a", 1, 2)
        assertEquals(expected, preview(frame).single())
        assertTrue(preview(frame.copy(thinking = true)).isEmpty())
        assertTrue(preview(frame.copy(text = "ok")).single() is Block.Text)
        val answer = ev(8, "assistant/message", """{"turn":1,"step":2,"message":{"content":"ok"}}""")
        assertTrue(Projector.conversation(events + answer, true).turns.single().blocks.single() is Block.Text)
    }

    @Test fun unlimitedRetryHasNoInventedLimitOrRawErrorAndClearsOnStop() {
        val events = listOf(
            ev(0, "turn/start", """{"turn":1}"""),
            ev(1, "llm/retry", """{"turn":1,"step":0,"mode":"always","retry":8,"failure":{"code":"private","message":"private"}}"""),
        )
        val notice = Projector.conversation(events, true).turns.single().blocks.single() as Block.Notice
        assertEquals(LlmRetry(0, 8, null, RetryReason.Unknown), notice.retry)
        assertTrue("private" !in notice.toString())
        assertTrue(Projector.conversation(events, false).turns.single().blocks.isEmpty())
        val stopped = events + ev(2, "turn/end", """{"turn":1,"reason":{"kind":"aborted"}}""")
        assertTrue(Projector.conversation(stopped, true).turns.single().blocks.isEmpty())
    }

    @Test fun onlyAStartedRetryCountsTheEarlierSampleSeparately() {
        val start = listOf(
            ev(0, "turn/start", """{"turn":1}"""),
            ev(1, "step/start", """{"turn":1,"step":1}"""),
            ev(2, "assistant/attempt", """{"turn":1,"step":1,"usage":{"inputTokens":60,"cacheReadTokens":40,"outputTokens":20}}"""),
        )
        val answer = ev(5, "assistant/message", """{"turn":1,"step":1,"usage":{"inputTokens":100,"cacheReadTokens":0,"outputTokens":30},"message":{"content":"done"}}""")
        val retry = ev(4, "llm/retry-started", """{"turn":1,"step":1}""")
        val retried = Projector.conversation(start + retry + answer, false)
        assertEquals(250L, retried.usage.total)
        assertEquals(100L, retried.contextTokens)
        assertEquals(0.2, retried.usage.cacheHitRate!!, 1e-9)
        val turn = retried.turns.single()
        assertEquals(turn.usage, retried.usage)
        assertEquals(25.0, turn.outputTokensPerSecond!!, 1e-9)
        assertTrue(turn.outputSpeedEstimated && !turn.outputSpeedPartial)
        assertEquals(1, turn.blocks.size)
        val twice = Projector.conversation(start + retry + answer + answer.copy(seq = 6), false)
        assertEquals(retried.usage, twice.usage)
        assertEquals(turn.outputTokensPerSecond, twice.turns.single().outputTokensPerSecond)
        val unrelated = ev(4, "llm/retry-started", """{"turn":1,"step":2}""")
        val settled = Projector.conversation(start + unrelated + answer, false)
        assertEquals(130L, settled.usage.total)
        assertEquals(0.0, settled.usage.cacheHitRate!!, 1e-9)
        assertNull(settled.turns.single().outputTokensPerSecond)
    }

    @Test fun routeDetailAndFooterUseTheSameRetryBoundaries() {
        val events = listOf(
            ev(0, "turn/start", """{"turn":1}"""),
            ev(1, "step/start", """{"turn":1,"step":1}"""),
            ev(2, "assistant/attempt", """{"turn":1,"step":1,"firstTokenTime":1500,"usage":{"outputTokens":15}}"""),
            ev(8, "llm/retry-started", """{"turn":1,"step":1}"""),
            ev(9, "assistant/message", """{"turn":1,"step":1,"firstTokenTime":8250,"usage":{"outputTokens":25}}"""),
            ev(10, "assistant/message", """{"turn":1,"step":1,"$SURFACE_OP_KEY":{"op":"replace"}}"""),
        )
        val rows = Projector.latestRequests(events, 0)
        assertEquals(listOf(Projector.RequestTiming(true, 1000L, 500L), Projector.RequestTiming(false, 1000L, 250L)), rows)
        val turn = Projector.conversation(events, false).turns.single()
        assertEquals(20.0, turn.outputTokensPerSecond!!, 1e-9)
        assertEquals(8250L, turn.firstTokenLatencyMs)
        val settled = events.filterNot { it.type == "llm/retry-started" }
        assertEquals(Projector.RequestTiming(false, 8000L, 7250L), Projector.latestRequests(settled, 0).single())
        assertTrue(Projector.latestRequests(events + ev(11, "turn/start", """{"turn":2}"""), 0).isEmpty())
    }

    @Test fun placeholderCountersCannotOverwriteTheFinalStreamReceipt() {
        val data = slimAssistantData(ev(1, "assistant/message", """{"usage":{"totalTokens":40},"stream":[
            {"type":"chunk","chunk":{"type":"usage","usage":{"outputTokens":30,"cacheReadTokens":0}}},
            {"type":"chunk","chunk":{"type":"usage","usage":{"inputTokens":null,"outputTokens":-1}}}
        ]}""").data)
        assertEquals(30L, Usage.of(data.o("usage"))?.output)
        assertEquals(true, Usage.of(data.o("usage"))?.cacheReported)
    }

    @Test fun missingSettlementAndHistoryRewritesDoNotEraseOrDuplicateUsage() {
        val start = ev(0, "turn/start", """{"turn":1}""")
        val attempt = ev(1, "assistant/attempt", """{"turn":1,"step":1,"usage":{"inputTokens":20,"outputTokens":8},"outputDurationMs":500}""")
        val settle = ev(2, "assistant/message", """{"turn":1,"step":1,"message":{"content":"ok"}}""")
        val rewrite = ev(3, "assistant/message", """{"turn":1,"step":1,"message":{"content":"old"},"usage":{"inputTokens":90},"$SURFACE_OP_KEY":{"op":"replace"}}""")
        val turn = Projector.conversation(listOf(start, attempt, settle, rewrite), false).turns.single()
        assertEquals(28L, turn.usage.total)
        assertEquals(16.0, turn.outputTokensPerSecond!!, 1e-9)
        assertEquals("ok", turn.reply?.text)
        assertEquals(28L, Projector.conversation(listOf(start, attempt), false).usage.total)
    }

    @Test fun `approval rejection survives old and structured receipts without changing regular outputs`() {
        val start = ev(0, "turn/start", """{"turn":1}""")
        val call = ev(1, "tool/call", """{"callId":"c1","name":"write","arguments":"{}"}""")
        fun state(result: String) = Projector.conversation(listOf(start, call, ev(2, "tool/result", result)), true)
            .turns.single().blocks.filterIsInstance<Block.Tool>().single().state
        val legacy = """{"message":{"toolCallId":"c1","isError":true,"content":[{"type":"text","text":"Error: The call to \"write\" did not run because approval was not granted. Respect the decision."}]}}"""
        assertEquals(ToolState.Rejected, state(legacy))
        assertEquals(ToolState.Rejected, state("""{"message":{"toolCallId":"c1"},"error":{"code":"APPROVAL_REJECTED"}}"""))
        assertEquals(ToolState.Done, state(legacy.replace("true", "false")))
        assertEquals(ToolState.Error, state(legacy.replace("write", "read")))
    }

    @Test fun `output speed spans token deltas and excludes time between requests`() {
        val stream = RpcJson.parseToJsonElement("""[
            {"type":"reasoning-chunks","time0":2000,"dt":[100,200]},
            {"type":"text-chunks","time0":2500,"dt":[500]},
            {"type":"chunk","time":9000,"chunk":{"type":"usage"}}
        ]""") as kotlinx.serialization.json.JsonArray
        assertEquals(1000L, slimAssistantData(JsonObject(mapOf("stream" to stream))).l("outputDurationMs"))
        val started = ev(0, "turn/start", """{"turn":1}""")
        val first = ev(1, "assistant/message", """{"usage":{"outputTokens":30},"outputDurationMs":1000}""", 9000)
        val second = ev(2, "assistant/message", """{"usage":{"outputTokens":90},"outputDurationMs":2000}""", 100_000)
        assertEquals(40.0, Projector.conversation(listOf(started, first, second), false).turns.single()
            .outputTokensPerSecond!!, 1e-9)
        val legacy = second.copy(data = JsonObject(second.data - "outputDurationMs"))
        val partial = Projector.conversation(listOf(started, first, legacy), false).turns.single()
        assertEquals(30.0, partial.outputTokensPerSecond!!, 1e-9)
        assertTrue(partial.outputSpeedPartial)
        assertEquals(120L, partial.usage.output)
    }

    @Test fun `buffered deltas or unobserved reasoning do not imply an output rate`() {
        val text = RpcJson.parseToJsonElement("""[{"type":"text-chunks","time0":1000,"dt":[500]}]""") as kotlinx.serialization.json.JsonArray
        val usage = RpcJson.parseToJsonElement("""{"reasoningTokens":75}""")
        assertNull(slimAssistantData(JsonObject(mapOf("stream" to text, "usage" to usage)))["outputDurationMs"])
        val start = ev(0, "turn/start", """{"turn":1}""")
        val burst = ev(1, "assistant/message", """{"usage":{"inputTokens":10781,"outputTokens":82,"reasoningTokens":75},"outputDurationMs":11}""")
        val steady = ev(2, "assistant/message", """{"usage":{"outputTokens":30},"outputDurationMs":1000}""")
        val turn = Projector.conversation(listOf(start, burst), false).turns.single()
        assertNull(turn.outputTokensPerSecond)
        assertEquals(75L, turn.usage.reasoning)
        assertEquals(10863L, turn.usage.total)
        val partial = Projector.conversation(listOf(start, burst, steady), false).turns.single()
        assertEquals(30.0, partial.outputTokensPerSecond!!, 1e-9)
        assertTrue(partial.outputSpeedPartial)
    }

    @Test fun shortBurstAfterLongWaitUsesOnlyItsOwnRequestAsEstimate() {
        val open = ev(0, "turn/start", """{"turn":1}""")
        val step = ev(1, "step/start", """{"turn":1,"step":1}""", 1000)
        val answer = ev(2, "assistant/message", """{"turn":1,"step":1,"usage":{"outputTokens":392},
            "stream":[{"type":"text-chunks","time0":9200,"dt":[250]}]}""", 9450)
        val message = answer.copy(data = slimAssistantData(answer.data))
        fun replay(start: Long) = Projector.conversation(listOf(open, step.copy(time = start), message), false).turns.single()
        val burst = replay(1000)
        assertEquals(392 / 8.45, burst.outputTokensPerSecond!!, 1e-9)
        assertTrue(burst.outputSpeedEstimated && !burst.outputSpeedPartial)
        assertEquals(9200L, burst.firstTokenLatencyMs)
        val repeated = Projector.conversation(listOf(open, step, message, message.copy(seq = 3, time = 12000)), false).turns.single()
        assertEquals(burst.outputTokensPerSecond, repeated.outputTokensPerSecond)
        assertTrue(repeated.outputSpeedEstimated)
        assertEquals(392L, repeated.usage.output)
        val normal = replay(8200)
        assertEquals(1568.0, normal.outputTokensPerSecond!!, 1e-9)
        assertTrue(!normal.outputSpeedEstimated)
    }

    @Test fun hiddenReasoningUsesMatchingRequestTimeWithoutDoubleCountingOrToolDelays() {
        val open = ev(0, "turn/start", """{"turn":1}""")
        val step = ev(1, "step/start", """{"turn":1,"step":1}""", 1000)
        val first = ev(2, "assistant/message", """{"turn":1,"step":1,"usage":{"outputTokens":925,"reasoningTokens":239}}""", 10250)
        val next = ev(3, "step/start", """{"turn":1,"step":2}""", 100000)
        val second = ev(4, "assistant/message", """{"turn":1,"step":2,"usage":{"outputTokens":75},"outputDurationMs":750}""", 102000)
        val turn = Projector.conversation(listOf(open, step, first, next, second), false).turns.single()
        assertEquals(100.0, turn.outputTokensPerSecond!!, 1e-9)
        assertTrue(turn.outputSpeedEstimated && !turn.outputSpeedPartial)
        assertNull(Projector.conversation(listOf(open, next, first.copy(time = 106000)), false).turns.single().outputTokensPerSecond)
        val failed = ev(2, "assistant/attempt", """{"turn":1,"step":1}""")
        assertNull(Projector.conversation(listOf(open, step, failed, first), false).turns.single().outputTokensPerSecond)
    }

    private fun result(seq: Long, text: String, replace: Boolean = false) = ev(seq, "tool/result",
        """{"message":{"toolCallId":"c1","content":[{"type":"text","text":"$text"}]}${if (replace) ""","$SURFACE_OP_KEY":{"op":"replace"}""" else ""}}""")

    @Test fun `duplicate tool results cannot resurrect or replace settled activity`() {
        val start = ev(0, "turn/start", """{"turn":1}""")
        val call = ev(1, "tool/call", """{"callId":"c1","name":"screen_click","arguments":"{}"}""")
        val live = SessionLive("chat", running = true)
        val active = Projector.conversation(listOf(start, call), running = true).turns.single()
        assertEquals(SessionActivityKind.Tool, sessionActivity(live, active).kind)
        val settled = Projector.conversation(listOf(start, call, result(2, "first"), result(3, "duplicate")), running = true)
        assertEquals(SessionActivityKind.NextStep, sessionActivity(live, settled.turns.single()).kind)
        assertEquals("first", settled.tool("c1")!!.result)

        val end = ev(4, "turn/end", """{"turn":1,"reason":{"kind":"completed"}}""")
        val ended = Projector.conversation(listOf(start, call, end), running = false)
        assertEquals(ToolState.Stopped, ended.tool("c1")!!.state)
        assertEquals(SessionActivityKind.Idle, sessionActivity(live.copy(running = false), ended.turns.single()).kind)
    }

    @Test fun `canvas regions replay without adding a chat turn or accepting a broken reference`() {
        val created = ev(0, CANVAS_UPDATE_EVENT, """{"region":"draft","revision":1,"fallback":"云朵连接存储。","remove":[],"elements":[
            {"id":"cloud","type":"shape","shape":"cloud","x":20,"y":20,"width":120,"height":70},
            {"id":"disk","type":"shape","shape":"cylinder","x":215,"y":20,"width":120,"height":70},
            {"id":"edge","type":"arrow","from":"cloud","to":"disk"}]}""")
        val invalid = ev(1, CANVAS_UPDATE_EVENT, """{"region":"draft","revision":2,"fallback":"空","remove":["disk"],"elements":[]}""")
        val conversation = Projector.conversation(listOf(created, invalid), running = false)
        assertTrue(conversation.turns.isEmpty())
        assertEquals(1, conversation.canvas.getValue("draft").revision)
        assertEquals("disk", conversation.canvas.getValue("draft").elements.last().to)
    }

    @Test fun `pruned replacement does not overwrite the tool result`() {
        val events = listOf(
            ev(0, "turn/start", """{"turn":1}"""),
            ev(1, "tool/call", """{"callId":"c1","name":"file_read","arguments":"{}"}"""),
            result(2, "full"),
            ev(3, "turn/end", """{"turn":1,"reason":{"kind":"completed"}}"""),
            result(900, "[pruned]", replace = true),
        )
        val tool = Projector.conversation(events, running = false).tool("c1")!!
        assertEquals("full", tool.result)
        assertEquals(2000L, tool.endTime)
    }

    @Test fun `compaction estimates are not billed and yield to fresh usage`() {
        val start = listOf(
            ev(0, "turn/start", """{"turn":1}"""),
            ev(1, "assistant/message", """{"message":{"content":[]},"usage":{"inputTokens":4000,"cacheReadTokens":500,"outputTokens":20}}"""),
            ev(2, "compaction/start", """{"compactionId":"c"}"""),
        )
        fun end(extra: String) = ev(3, "compaction/end", """{"compactionId":"c",$extra}""")
        val events = start + end(""""androidContextBefore":4500,"androidContextAfter":700""")
        val compacted = Projector.conversation(events, running = true)
        assertEquals(true, compacted.contextEstimated)
        assertEquals(700L, compacted.contextTokens)
        assertEquals(4500L, compacted.usage.input)
        listOf(""""success":true""", """"androidContextAfter":-1""", """"androidContextAfter":"5"""",
            """"error":"cancelled","androidContextAfter":600""").forEach {
            assertEquals(4500L, Projector.conversation(start + end(it), running = true).contextTokens)
        }
        val real = Projector.conversation(events + ev(4, "assistant/message",
            """{"message":{"content":[]},"usage":{"inputTokens":791,"outputTokens":11}}"""), running = true)
        assertEquals(791L, real.contextTokens)
        assertEquals(false, real.contextEstimated)
    }

    @Test fun legacyChecklistCallsAndReceiptsStayHiddenWhenCallIdsAreReused() {
        val hidden = ev(2, "tool/call", """{"callId":"c1","name":"todo_write","arguments":"{}"}""")
        assertTrue(Projector.conversation(listOf(hidden, result(3, "old")), false).isEmpty)
        val events = listOf(
            ev(0, "turn/start", """{"turn":1}"""),
            ev(1, "tool/call", """{"callId":"c1","name":"read","arguments":"{}"}"""),
            hidden, result(3, "old"), result(4, "read result"),
            ev(5, "tool/call", """{"callId":"c1","name":"todo_write"}"""),
            ev(6, "tool/call", """{"callId":"c1","name":"search"}"""),
            ev(7, "tool/result", """{"message":{"toolCallId":"c1","toolName":"todo_write","isError":true}}"""),
            result(8, "search result"),
        )
        val blocks = Projector.conversation(events, true).turns.single().blocks
        assertEquals(2, blocks.size)
        val tools = blocks.filterIsInstance<Block.Tool>()
        assertEquals(listOf("read", "search"), tools.map { it.name })
        assertEquals(listOf("read result", "search result"), tools.map { it.result })
        assertTrue(tools.all { it.state == ToolState.Done })
    }

    @Test fun `context counts cached input across turns and ignores legacy checklists`() {
        val events = listOf(
            ev(0, "turn/start", """{"turn":1}"""),
            ev(1, "todo/write", """{"todos":[{"content":"a","status":"pending"}]}"""),
            ev(2, "assistant/message", """{"message":{"content":[{"type":"text","text":"hi"}]},"usage":{"inputTokens":100,"cacheReadTokens":9000,"cacheWriteTokens":50,"outputTokens":7}}"""),
            ev(3, "turn/end", """{"turn":1,"reason":{"kind":"completed"}}"""),
            ev(4, "turn/start", """{"turn":2}"""),
        )
        val conv = Projector.conversation(events, running = true)
        assertEquals(9150L, conv.contextTokens)
        assertEquals(9150L, conv.turns.first().usage.input)
        assertEquals(EndReason.Done, conv.turns.first().endReason)
        assertEquals("hi", conv.turns.first().reply?.text)
        assertTrue(conv.turns.last().blocks.isEmpty())
    }

    @Test fun modelSelectionDoesNotAddANotice() {
        val events = listOf(
            ev(0, "turn/start", """{"turn":2}"""),
            ev(1, "user/message", """{"source":{"kind":"user"},"content":[{"type":"text","text":"再仔细想想"}]}"""),
            ev(2, "user/message", """{"source":{"kind":"model-selection","form":"notice","summary":"deepseek-official/deepseek-flash → kimi/kimi-k3"},"content":[{"type":"text","text":"[model changed: …]"}]}"""),
            ev(3, "assistant/message", """{"message":{"content":[{"type":"text","text":"好"}]}}"""),
        )
        val turn = Projector.conversation(events, running = true).turns.single()
        assertEquals("再仔细想想", turn.user?.text)
        assertTrue(turn.blocks.none { it is Block.Notice })
    }

    @Test fun `a working-directory change shows the new folder in the turn it reaches (#76)`() {
        val events = listOf(
            // Set before the first prompt: the record lands first, dsh's notice inside the turn.
            ev(0, "working-directory/change", """{"cwd":"/data/home/blog"}"""),
            ev(1, "turn/start", """{"turn":1}"""),
            ev(2, "user/message", """{"source":{"kind":"user"},"content":[{"type":"text","text":"写一篇"}]}"""),
            ev(3, "user/message", """{"source":{"kind":"working-directory"},"content":[{"type":"text","text":"The working directory changed from …"}]}"""),
            ev(4, "assistant/message", """{"message":{"content":[{"type":"text","text":"好"}]}}"""),
        )
        val conv = Projector.conversation(events, running = true)
        val turn = conv.turns.single()
        assertEquals("写一篇", turn.user?.text)
        val notice = turn.blocks.filterIsInstance<Block.Notice>().single()
        assertEquals(WORKDIR_CHANGE, notice.kind)
        assertEquals("/data/home/blog", notice.text)
        assertEquals("/data/home/blog", conv.cwd)
        assertNull(Projector.conversation(events.take(0), running = false).cwd)
    }

    @Test fun `app prompt is not shown as a user message`() {
        val events = listOf(
            ev(0, "turn/start", """{"turn":1}"""),
            ev(1, "user/message", """{"source":{"kind":"user"},"content":[{"type":"text","text":"${APP_PROMPT_PREFIX}continue"}]}"""),
        )
        assertNull(Projector.conversation(events, running = true).turns.single().user)
    }

    @Test fun `offline failure followed by the network wait notice is not a final failure`() {
        val events = listOf(
            ev(0, "turn/start", """{"turn":1}"""),
            ev(1, "tool/call", """{"callId":"c1","name":"wifi_set","arguments":"{}"}"""),
            result(2, "Wi-Fi off"),
            ev(3, "turn/end", """{"turn":1,"reason":{"kind":"error","error":{"message":"DeepSeek Messages transport failed","code":"TRANSPORT"}}}"""),
            ev(-1, "app/notice", """{"kind":"$NETWORK_WAIT","text":"offline"}""", time = 4000),
        )
        val turn = Projector.conversation(events, running = true).turns.single()
        assertEquals(TurnStatus.Running, turn.status)
        assertNull(turn.error)
        assertTrue(turn.blocks.last() is Block.Notice)
        // Without the notice the same log is a failed turn.
        assertEquals(TurnStatus.Failed, Projector.conversation(events.dropLast(1), running = false).turns.single().status)
    }

    private val offlineTurn = listOf(
        ev(0, "turn/start", """{"turn":1}"""),
        ev(1, "user/message", """{"source":{"kind":"user"},"content":[{"type":"text","text":"turn off wifi"}]}"""),
        ev(2, "tool/call", """{"callId":"c1","name":"wifi_set","arguments":"{}"}"""),
        result(3, "Wi-Fi off"),
        ev(4, "turn/end", """{"turn":1,"reason":{"kind":"error","error":{"message":"transport failed","code":"TRANSPORT"}}}"""),
        ev(-1, "app/notice", """{"kind":"$NETWORK_WAIT","text":"offline"}""", time = 4500),
    )
    private val continuation = listOf(
        ev(5, "turn/start", """{"turn":2}"""),
        ev(6, "user/message", """{"source":{"kind":"user"},"content":[{"type":"text","text":"${APP_PROMPT_PREFIX}continue"}]}"""),
        ev(7, "assistant/message", """{"message":{"content":[{"type":"text","text":"Wi-Fi is off."}]}}"""),
    )

    @Test fun `offline failure continued after the network is back is one turn with the continuation's status`() {
        val waiting = Projector.conversation(offlineTurn, running = true).turns.single()
        assertEquals(TurnStatus.Running, waiting.status)
        assertEquals(false, (waiting.blocks.last() as Block.Notice).resumed)

        val running = Projector.conversation(offlineTurn + continuation, running = true).turns.single()
        assertEquals(TurnStatus.Running, running.status)

        val done = offlineTurn + continuation + ev(8, "turn/end", """{"turn":2,"reason":{"kind":"completed"}}""")
        val turn = Projector.conversation(done, running = false).turns.single()
        assertEquals(TurnStatus.Completed, turn.status)
        assertNull(turn.error)
        assertEquals("turn off wifi", turn.user?.text)
        assertEquals("Wi-Fi is off.", turn.reply?.text)
        val notice = turn.blocks.filterIsInstance<Block.Notice>().single()
        assertTrue(notice.resumed)
        assertEquals(ToolState.Done, (turn.blocks.first { it is Block.Tool } as Block.Tool).state)
    }

    @Test fun `continuation that fails again shows one failure`() {
        val events = offlineTurn + continuation.take(2) +
            ev(8, "turn/end", """{"turn":2,"reason":{"kind":"error","error":{"message":"transport failed","code":"TRANSPORT"}}}""")
        val conv = Projector.conversation(events, running = false)
        val turn = conv.turns.single()
        assertEquals(TurnStatus.Failed, turn.status)
        assertEquals("TRANSPORT", turn.error?.code)
        assertTrue(turn.blocks.filterIsInstance<Block.Notice>().single().resumed)
    }

    @Test fun `continuation prompt logged before its turn start continues the same turn`() {
        val events = offlineTurn + listOf(continuation[1], continuation[0], continuation[2], ev(8, "turn/end", """{"turn":2,"reason":{"kind":"completed"}}"""))
        val turn = Projector.conversation(events, running = false).turns.single()
        assertEquals(TurnStatus.Completed, turn.status)
        assertTrue(turn.blocks.filterIsInstance<Block.Notice>().single().resumed)
    }

    @Test fun `engine crash continuation is folded into the interrupted turn`() {
        val events = listOf(
            ev(0, "turn/start", """{"turn":1}"""),
            ev(1, "tool/call", """{"callId":"c1","name":"shell","arguments":"{}"}"""),
            ev(-1, "app/notice", """{"kind":"$ENGINE_RECOVERING","text":"restarting"}""", time = 1500),
        ) + continuation + ev(8, "turn/end", """{"turn":2,"reason":{"kind":"completed"}}""")
        val turn = Projector.conversation(events, running = false).turns.single()
        assertEquals(TurnStatus.Completed, turn.status)
        assertTrue(turn.blocks.filterIsInstance<Block.Notice>().single().resumed)
    }

    @Test fun `a user prompt after a wait notice starts a new turn`() {
        val events = offlineTurn + ev(5, "turn/start", """{"turn":2}""") +
            ev(6, "user/message", """{"source":{"kind":"user"},"content":[{"type":"text","text":"never mind"}]}""")
        assertEquals(2, Projector.conversation(events, running = true).turns.size)
    }

    @Test fun `pending requests queue and the next becomes visible`() {
        val a = PendingApproval("a", "s", "t1", null, null, null, Risk.read, true)
        val b = PendingApproval("b", "s", "t2", null, null, null, Risk.read, true)
        var live = SessionLive("s").withPending(a).withPending(b)
        assertEquals("a", live.approval?.requestKey)
        live = live.withoutPending("b")
        assertEquals("a", live.approval?.requestKey)
        live = live.withoutPending("a")
        assertNull(live.approval)
        assertTrue(!live.hasPendingRequest)
    }

    @Test fun `idle hands the queue back to the composer`() {
        val live = SessionLive("s", running = true, queue = listOf(QueuedMessage("1", "one"), QueuedMessage("2", "two"))).idle()
        assertTrue(live.queue.isEmpty() && !live.running)
        assertNotNull(live.restoredDraft)
        assertEquals("one\n\ntwo", live.restoredDraft)
        assertNull(SessionLive("s", running = true).idle().restoredDraft)
    }

    @Test fun `turn summary counts calls and time to first output`() {
        val events = listOf(
            ev(0, "turn/start", """{"turn":1}"""),
            ev(1, "step/start", """{"turn":1,"step":1}"""),
            ev(3, "assistant/message", """{"turn":1,"step":1,"firstTokenTime":1500,"message":{"content":[{"type":"tool-call","name":"screen_read"}]}}"""),
            ev(4, "tool/call", """{"callId":"c1","name":"screen_read","arguments":"{}"}"""),
            result(5, "ok"),
            ev(6, "assistant/message", """{"turn":1,"step":2,"message":{"content":[{"type":"text","text":"done"}]}}"""),
            ev(7, "turn/end", """{"turn":1,"reason":{"kind":"completed"}}"""),
        )
        val turn = Projector.conversation(events, running = false).turns.single { it.number == 1 }
        assertEquals(1, turn.blocks.filterIsInstance<Block.Tool>().size)
        assertEquals(1500L, turn.firstTokenLatencyMs)
        assertEquals(7000L, turn.endTime!! - turn.startTime)
        val noToken = Projector.conversation(events.map { if (it.seq == 3L) ev(3, "assistant/message", """{"turn":1,"step":1,"message":{"content":[]}}""") else it },
            running = false).turns.single { it.number == 1 }
        assertNull(noToken.firstTokenLatencyMs)
    }
}
