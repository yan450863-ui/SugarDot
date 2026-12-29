package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.*
import org.junit.Assert.*
import org.junit.Test

class StreamPhaseTest {
    private val live = SessionLive("s", running = true, runStartedAt = 1000L)
    private val cmd = Block.Tool("k", "a", "linux_exec", "{}", null, ToolState.Running,
        null, null, null, 1500L, null)
    private fun turn(vararg blocks: Block) = Turn("turn", 1, null, blocks.toList(), 1000, null, TurnStatus.Running, null, Usage())

    @Test fun waitOnlyBecomesQuietWithoutInventingDisconnects() {
        val phase = streamPhase(live, turn(), false, 1200)!!
        assertEquals(StreamKind.Wait, phase.shown(10_999))
        assertEquals(StreamKind.Silent, phase.shown(11_000))
        assertEquals(StreamKind.Connect, streamPhase(live.copy(waitingForNetwork = true), turn(), false, 2000)?.kind)
        assertEquals(StreamKind.Connect, streamPhase(live.copy(hostId = "remote"), turn(), true, 2000)?.kind)
        assertEquals(null, streamPhase(live.idle(), turn(), true, 12345))
    }

    @Test fun longCommandIsNotStalledOrThinking() {
        val phase = streamPhase(live, turn(cmd), false, 40000)!!
        assertEquals(StreamKind.Shell, phase.shown(50000))
        assertEquals(1500L, phase.started)
        assertEquals(StreamKind.Tool, streamPhase(live, turn(cmd.copy(name = "file_read")), false, 1600)?.kind)
        val ask = live.copy(permission = PendingPermission("p","s","read",null,"ask"))
        assertEquals(StreamKind.Ask, streamPhase(ask, turn(cmd), false, 1800)?.kind)
    }

    @Test fun failureReplacedWhenNextAttemptStarts() {
        val failed = turn(cmd.copy(state = ToolState.Error))
        val preview = AssistantReplyPreview("a",1,2,phaseStartedAt = 1500)
        fun kind(frame: AssistantReplyPreview?) = streamPhase(live.copy(assistantPreview = frame), failed, false, 2000)?.kind
        assertEquals(StreamKind.Problem, kind(null))
        assertEquals(StreamKind.Wait, kind(preview))
        assertEquals(StreamKind.Think, kind(preview.copy(thinking = true)))
        assertEquals(StreamKind.Reply, kind(preview.copy(text = "hi")))
        assertEquals("missing file", shortFailure("Error: [linux_exit] missing file\ntrace"))
    }

    @Test fun detailsAreBeforeTheirControlsAndDoNotReplaceReply() {
        val a = cmd.copy(state = ToolState.Done, endTime = 1800L)
        val b = a.copy(key = "b", callId = "b")
        val c = b.copy(key = "c", callId = "c", name = "file_read")
        val t = turn(a,b,c,Block.Text("reply", "hello", false, true))
        val conv = Conversation(listOf(t))
        val collapsed = conversationRows(conv, emptyMap())
        val rows = conversationRows(conv, mapOf(processExpansionKey(t) to true, "turn/group/k" to true, "turn/raw/k" to true))
        val keys = rows.map { it.key }
        assertTrue(keys.indexOf("turn/raw/k") >= 0)
        assertTrue(keys.indexOf("turn/raw/k") < keys.indexOf("turn/block/k"))
        assertTrue(keys.indexOf("turn/block/b") < keys.indexOf("turn/group/k"))
        assertTrue(keys.indexOf("turn/group/k") < keys.indexOf("turn/block/c"))
        assertTrue(keys.indexOf("turn/block/c") < keys.indexOf("turn/header"))
        assertEquals(collapsed.map { it.key }, keys.takeLast(collapsed.size))
        assertEquals(ProcessTotals(1, 2, 0), processTotals(t.blocks))
        assertEquals(listOf(b,c), recentSteps(t.blocks, null))
    }
}
