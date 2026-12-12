package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.SessionActivityKind
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnStatus
import io.github.jackwener.dsh.core.session.Usage
import io.github.jackwener.dsh.core.session.sessionActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #76: the running status line names the step, and "/" commands never eat the draft. */
class ChatItemsTest {
    private fun tool(id: String, state: ToolState) = Block.Tool("k$id", id, "bash", "{}", null, state, null, null, null, 0, null)
    private fun turn(vararg blocks: Block, status: TurnStatus = TurnStatus.Running) =
        Turn("t", 1, null, blocks.toList(), 0, null, status, null, Usage())

    @Test fun `status follows the turn's steps`() {
        val live = SessionLive("chat", running = true)
        assertEquals(SessionActivityKind.WaitingModel, sessionActivity(live).kind)
        assertEquals(SessionActivityKind.Thinking, sessionActivity(live, turn(Block.Reasoning("r", "…"))).kind)
        val running = tool("b", ToolState.Running)
        assertEquals(running, sessionActivity(live, turn(tool("a", ToolState.Done), running)).tool)
        val between = sessionActivity(live, turn(tool("a", ToolState.Done), tool("b", ToolState.Error)))
        assertEquals(SessionActivityKind.NextStep, between.kind)
        assertEquals(1, between.completedTools)
        assertEquals(0, sessionActivity(live, turn(tool("denied", ToolState.Rejected), tool("halted", ToolState.Stopped))).completedTools)
        assertEquals(SessionActivityKind.Unlock, sessionActivity(live.copy(waitingForUnlock = true), turn(running)).kind)
        assertEquals(SessionActivityKind.Idle, sessionActivity(live.copy(running = false), turn(running, status = TurnStatus.Completed)).kind)
    }

    @Test fun `slash query is a leading slash plus one word`() {
        assertEquals("", SlashCommands.query("/"))
        assertEquals("mo", SlashCommands.query("/mo"))
        assertNull(SlashCommands.query("/model please"))
        assertNull(SlashCommands.query("/sdcard/Download"))
        assertNull(SlashCommands.query("hi /model"))
        assertNull(SlashCommands.query(""))
    }

    @Test fun `slash matches the English id or the shown label`() {
        assertTrue(SlashCommands.matches("", "model", "模型"))
        assertTrue(SlashCommands.matches("Mo", "model", "模型"))
        assertTrue(SlashCommands.matches("模型", "model", "模型"))
        assertFalse(SlashCommands.matches("xyz", "model", "模型"))
    }
}
