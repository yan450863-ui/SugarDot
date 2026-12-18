package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class SessionRecoveryTest {
    @Test fun pauseMarkerSurvivesReplay() {
        val end = io.github.jackwener.dsh.core.data.EventEntity("id", -1, "app/stopped", """{"paused":true}""")
        assertEquals(true, end.isPausedTask())
        assertEquals(false, end.copy(json = "{}").isPausedTask())
        assertEquals(TaskPhase.Interrupted, taskPhase(end))
    }
    private fun event(seq: Long, type: String, data: String) = LoggedEvent(seq, type, seq * 1000, RpcJson.parseToJsonElement(data) as JsonObject)
    private fun message(seq: Long, text: String, id: String = "m$seq") = event(seq, "user/message",
        """{"id":"$id","source":{"kind":"user"},"content":[{"type":"text","text":"$text"}]}""")
    private val start = event(1, "turn/start", """{"turn":1}""")
    private val active = SessionLive("session", running = true, events = listOf(start, message(2, "first")))
    private val end = event(5, "turn/end", """{"turn":1,"reason":{"kind":"completed"}}""")
    private val notice = event(-1, "app/notice", """{"kind":"engine_recovering"}""")

    @Test fun `recovery preserves unsent text without redelivering accepted steers`() {
        val checkpoint = SessionCheckpoint("draft", listOf("queued"),
            listOf(CheckpointSteer("already delivered", "message-1"), CheckpointSteer("not delivered", null)))
        val delivered = listOf(event(1, "user/message", """{"id":"message-1"}"""))
        assertEquals("draft\n\nnot delivered\n\nqueued", checkpoint.restoredDraft(delivered))
    }

    @Test fun `a recovered partial appears once after an interrupted run`() {
        val events = listOf(event(1, "turn/start", """{"turn":1}"""),
            event(2, "app/error", """{"kind":"engine_lost","message":"interrupted"}"""),
            event(3, "app/recovered", """{"turn":1,"step":1,"partialReply":"received text"}"""))
        val conversation = Projector.conversation(events, false)
        assertEquals(1, conversation.turns.size)
        val texts = conversation.turns.single().blocks.filterIsInstance<Block.Text>()
        assertEquals(listOf("received text"), texts.map { it.text })
        assertTrue(CheckpointReply(1, 1, "received text").settled(events))
    }

    @Test fun `a stale queue checkpoint only consumes new user deliveries once each`() {
        val live = active.copy(queue = listOf(QueuedMessage("a", "first"), QueuedMessage("b", "first"),
            QueuedMessage("c", "other")), restoredDraft = "draft")
        val captured = SessionCheckpoint.of(live)
        val checkpoint = Json.decodeFromString<SessionCheckpoint>(Json.encodeToString(captured))
        val events = live.events + listOf(
            event(3, "user/message", """{"source":{"kind":"model-selection"},"content":"other"}"""),
            event(4, "user/message", """{"_surfaceOp":"replace","content":"other"}"""),
            message(5, "first"), message(6, "first", "m5"), message(7, "[DSH] other"),
        )
        assertEquals("draft\n\nfirst\n\nother", checkpoint.restoredDraft(events))
        assertEquals("draft\n\nother", checkpoint.restoredDraft(events + message(8, "first")))
        assertEquals(SessionCheckpoint(), SessionCheckpoint.of(active))
    }

    @Test fun `pre 4 checkpoint preserves repeated text when the original capture boundary is unknown`() {
        val old = Json.decodeFromString<SessionCheckpoint>("""{"queued":["first"],"steers":[{"text":"delivered","messageId":"m2"}]}""")
        assertEquals("first", old.restoredDraft(active.events))
    }

    @Test fun `steer logged before RPC answer and an acknowledged steer each consume only their own delivery`() {
        val live = active.copy(steers = listOf(SteerMessage("early", "first"), SteerMessage("ok", "first", messageId = "m4"),
            SteerMessage("pending", "first", messageId = "m9")), queue = listOf(QueuedMessage("q", "first")))
        val arrived = live.events + message(3, "first") + message(4, "first")
        val checkpoint = SessionCheckpoint.of(live.copy(events = arrived), mapOf("early" to 2L))
        assertEquals("first\n\nfirst", checkpoint.restoredDraft(arrived))
        assertEquals("first", checkpoint.restoredDraft(arrived + message(5, "first", "m9")))
    }

    @Test fun `terminal evidence suppresses obsolete previews even without a final assistant message`() {
        val preview = CheckpointReply(1, 2, "partial")
        val events = active.events
        for (terminal in listOf(end, event(-1, "app/stopped", "{}"), event(4, TURN_OUTCOME, """{"turn":1,"reason":"done"}"""),
                event(4, "assistant/message", """{"turn":1,"step":3}"""), event(4, "turn/start", """{"turn":2}"""))) {
            assertTrue(terminal.type, preview.settled(events + terminal))
        }
        assertFalse(preview.settled(events + event(-1, "app/error", """{"kind":"engine_lost"}""")))
        assertFalse(preview.settled(events + event(4, "turn/end", """{"turn":99}""")))
    }

    @Test fun `a repeated turn number cannot revive a previous preview or hide the new one`() {
        val old = active.copy(assistantPreview = AssistantReplyPreview("old", 1, 1, "old text"))
        val next = active.events + event(3, "assistant/message", """{"turn":1,"step":1}""") + end +
            event(8, "turn/start", """{"turn":1}""") + event(9, "assistant/attempt", """{"turn":1,"step":1}""")
        assertTrue(SessionCheckpoint.of(old).partial!!.settled(next))
        val fresh = SessionCheckpoint.of(active.copy(events = next, assistantPreview = AssistantReplyPreview("new", 1, 1, "fresh")))
        assertFalse(fresh.partial!!.settled(next))
        assertTrue(fresh.partial.settled(next + event(10, "assistant/message", """{"turn":1,"step":1}""")))
    }

    @Test fun `an end or outcome before idle closes stale running state without continuing or adding an error`() {
        for (terminal in listOf(end, event(4, TURN_OUTCOME, """{"turn":1,"reason":"done"}"""),
                event(-1, "app/stopped", "{}"), event(-2, "app/error", """{"kind":"engine_lost"}"""))) {
            val live = active.copy(events = active.events + terminal + event(8, "session/title", "{}"))
            assertTrue(SessionRecovery.settled(live.events))
            assertEquals(SessionRecovery.Settled, SessionRecovery.afterLoss(live, 1))
        }
        assertFalse(SessionRecovery.settled(active.events + end + message(6, "new input")))
        assertFalse(SessionRecovery.settled(active.events + end + notice))
    }

    @Test fun `lost receipts completed calls and pending jobs never authorize a fresh automatic prompt`() {
        for (evidence in listOf(
            event(3, "tool/call", """{"callId":"c1","name":"write"}"""),
            event(4, "tool/result", """{"message":{"toolCallId":"c1","content":"completed"}}"""),
            event(4, "tool/result", """{"message":{"toolCallId":"c2","content":"accepted"}}"""),
            event(-8, BROWSER_DOWNLOAD_SAVED, """{"callId":"c1"}"""),
            event(4, "assistant/message", """{"turn":1,"step":1}"""),
            message(4, "[DSH] engine restarted"),
        )) {
            val live = active.copy(events = active.events + evidence)
            assertEquals(evidence.type, SessionRecovery.NeedsUser, SessionRecovery.afterLoss(live, 1))
        }
        assertEquals(SessionRecovery.NeedsUser, SessionRecovery.afterLoss(active.withSteer(SteerMessage("s", "send")), 1))
        assertEquals(SessionRecovery.NeedsUser, SessionRecovery.afterLoss(active.copy(events = listOf(start)), 1))
        assertEquals(SessionRecovery.NeedsUser, SessionRecovery.afterLoss(active.copy(startingEngine = true), 1))
    }

    @Test fun `recovery is scoped to the current turn and a claim can be consumed only once`() {
        val next = active.copy(events = active.events + event(3, "tool/call", "{}") + end +
            event(6, "turn/start", """{"turn":2}""") + message(7, "next") +
            event(8, "tool/result", """{"_surfaceOp":"replace"}"""))
        val resume = SessionRecovery.afterLoss(next, 2) as SessionRecovery.Resume
        val waiting = next.copy(startingEngine = true, events = next.events + notice)
        assertTrue(resume.claim(waiting, 2))
        assertFalse(resume.claim(waiting, 2))
    }

    @Test fun `stop new prompt late receipt or changed host during backoff invalidates recovery`() {
        val waiting = active.copy(startingEngine = true, events = active.events + notice)
        for (changed in listOf(waiting.idle(), waiting.copy(startingEngine = false), waiting.copy(hostId = "new-host"),
            waiting.copy(sessionId = "new"), waiting.copy(events = waiting.events + end),
            waiting.copy(events = waiting.events + event(4, "tool/result", "{}")))) {
            val resume = SessionRecovery.afterLoss(active, 1) as SessionRecovery.Resume
            assertFalse(resume.claim(changed, 1))
        }
        val old = SessionRecovery.afterLoss(active, 1) as SessionRecovery.Resume
        assertFalse(old.claim(waiting, 2))
    }

    @Test fun `task state follows actual pending and network events`() {
        val live = SessionLive("session", running = true)
        assertEquals(TaskPhase.Running, taskPhase(live))
        assertEquals(TaskPhase.Offline, taskPhase(live.copy(waitingForNetwork = true)))
        assertEquals(TaskPhase.Waiting, taskPhase(live.copy(waitingForUnlock = true)))
        assertNull(taskPhase(live.copy(running = false)))
    }
}
