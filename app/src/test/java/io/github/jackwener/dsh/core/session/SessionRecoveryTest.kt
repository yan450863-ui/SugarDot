package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class SessionRecoveryTest {
    private fun event(seq: Long, type: String, data: String) = LoggedEvent(seq, type, seq * 1000, RpcJson.parseToJsonElement(data) as JsonObject)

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

    @Test fun `task state follows actual pending and network events`() {
        val live = SessionLive("session", running = true)
        assertEquals(TaskPhase.Running, taskPhase(live))
        assertEquals(TaskPhase.Offline, taskPhase(live.copy(waitingForNetwork = true)))
        assertEquals(TaskPhase.Waiting, taskPhase(live.copy(waitingForUnlock = true)))
        assertNull(taskPhase(live.copy(running = false)))
    }
}
