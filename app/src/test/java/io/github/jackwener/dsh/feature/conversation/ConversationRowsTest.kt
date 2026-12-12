package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.data.WorkDetails
import io.github.jackwener.dsh.core.designsystem.textChunks
import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.AssistantReplyPreview
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.LoggedEvent
import io.github.jackwener.dsh.core.session.Projector
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnStatus
import io.github.jackwener.dsh.core.session.Usage
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationRowsTest {
    @Test fun restrictedActionsCanForkWithoutReplacingItsSourceAndBusyActionsStayInactive() {
        val turn = conversation(false).turns.single()
        var forks = 0
        var replacements = 0
        val actions = MessageActions(
            onEdit = { replacements++ }, onRetry = { replacements++ },
            onFork = { _, selected -> assertEquals(turn, selected); forks++ },
            canReplaceSource = false,
        )
        val user = io.github.jackwener.dsh.core.session.UserMsg(1, 0, "synthetic", 0, 0)
        val ready = TurnActions(actions, listOf(turn), turn, enabled = true)
        assertFalse(ready.canReplaceSource)
        ready.edit(user)
        ready.retry(user)
        ready.fork()
        assertEquals(0, replacements)
        assertEquals(1, forks)
        TurnActions(actions, listOf(turn), turn, enabled = false).fork()
        assertEquals(1, forks)
    }

    private fun tool(index: Int) = Block.Tool("k$index", "call$index", "bash", "{}", null, ToolState.Done, "done", null, null, 0, 1)

    private fun conversation(running: Boolean) = Conversation(listOf(Turn("turn", 1, null,
        listOf(Block.Reasoning("reason", "thinking"), tool(1), tool(2), Block.Text("text", "reply", false)),
        0, if (running) null else 1, if (running) TurnStatus.Running else TurnStatus.Completed, null, Usage())))

    private fun reply(rows: List<ConversationRow>) = rows.filterIsInstance<ConversationRow.Text>().single { it.isReply }
    private fun header(rows: List<ConversationRow>) = rows.filterIsInstance<ConversationRow.Header>().single()

    @Test fun liveBodyIsVisibleDuringRunAndFinalBodyReplacesIt() {
        val running = conversation(true)
        val beforeFinal = running.copy(turns = running.turns.map { it.copy(blocks = it.blocks.dropLast(1)) })
        val live = Projector.withAssistantPreview(beforeFinal, AssistantReplyPreview("attempt", 1, 0, "first part"))
        val partial = conversationRows(live, WorkDetails.Standard, emptyMap()).filterIsInstance<ConversationRow.Text>().single()
        assertTrue(partial.block.streaming)
        assertEquals("first part", partial.block.text)
        val final = conversationRows(running, WorkDetails.Standard, emptyMap()).filterIsInstance<ConversationRow.Text>().single()
        assertFalse(final.block.streaming)
        assertEquals("reply", final.block.text)
        assertEquals(beforeFinal, Projector.withAssistantPreview(beforeFinal, AssistantReplyPreview("stale", 2, 0, "other turn")))
    }

    @Test fun completedProcessIsFoldedAndReplyRemainsVisible() {
        val rows = conversationRows(conversation(false), WorkDetails.Standard, emptyMap())
        assertFalse(rows.any { it is ConversationRow.Step })
        assertFalse(header(rows).expanded)
        assertFalse(rows.any { it is ConversationRow.Group })
        assertEquals("reply", reply(rows).block.text)
        assertEquals(rows.size, rows.map { it.key }.distinct().size)
    }

    @Test fun stoppedTurnKeepsReceivedTextInTheReplyUnlessTheEngineSettledIt() {
        fun event(seq: Long, type: String, json: String) = LoggedEvent(
            seq, type, seq * 1000, RpcJson.parseToJsonElement(json) as JsonObject,
        )
        val start = event(1, "turn/start", """{"turn":1}""")
        val stopped = event(3, "app/stopped", """{"turn":1,"step":0,"partialReply":"first part"}""")
        val partial = Projector.conversation(listOf(start, stopped), running = false)
        val partialReply = reply(conversationRows(partial, WorkDetails.Standard, emptyMap())).block
        assertEquals(TurnStatus.Stopped, partial.turns.single().status)
        assertEquals("first part", partialReply.text)
        assertTrue(partialReply.interrupted)
        assertFalse(partialReply.streaming)

        val settled = event(2, "assistant/message",
            """{"turn":1,"step":0,"message":{"content":[{"type":"text","text":"first part and the rest"}]}}""")
        val complete = Projector.conversation(listOf(start, settled, stopped), running = false)
        assertEquals("first part and the rest", reply(conversationRows(complete, WorkDetails.Standard, emptyMap())).block.text)
    }

    @Test fun expandingAGroupCreatesSeparateLazyItemsAndPreservesKeys() {
        val conv = conversation(false)
        val open = mapOf(processExpansionKey(conv.turns.single()) to true)
        val folded = conversationRows(conv, WorkDetails.Compact, open)
        val group = folded.filterIsInstance<ConversationRow.Group>().single()
        val opened = conversationRows(conv, WorkDetails.Compact, open + (group.expansionKey to true))
        assertEquals(3, opened.filterIsInstance<ConversationRow.Step>().size)
        assertEquals(folded.last().key, opened.last().key)
        assertEquals(reply(folded).key, reply(opened).key)
    }

    @Test fun compactTurnsKeepFinalReplyAndFooter() {
        val rows = conversationRows(conversation(false), WorkDetails.Compact, emptyMap())
        assertFalse(rows.any { it is ConversationRow.Group || it is ConversationRow.Step })
        assertEquals("reply", reply(rows).block.text)
        assertTrue(rows.last() is ConversationRow.Footer)
    }

    @Test fun splittingLargeOutputPreservesAllContentAndUnicode() {
        val longLine = "z".repeat(2047) + "😀" + "中文\t".repeat(40_000)
        val text = "line\n".repeat(10_000) + longLine + "\r\nend"
        val chunks = textChunks(text)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { it.length in 1..2048 && it.count { char -> char == '\n' } <= 24 })
        assertTrue(chunks.all { !it.last().isHighSurrogate() && !it.first().isLowSurrogate() })
        assertEquals(listOf("abc", "\r\n", "end"), textChunks("abc\r\nend", maxCharacters = 4, maxLines = 1))
        assertEquals(listOf(""), textChunks(""))
    }

    @Test fun addingATurnPreservesThePreviousTurnExpansion() {
        val first = conversation(false)
        val previous = first.turns.single()
        val next = first.copy(turns = first.turns + previous.copy(key = "next"))
        val expansion = mapOf(processExpansionKey(previous) to true)
        val headers = conversationRows(next, WorkDetails.Standard, expansion).filterIsInstance<ConversationRow.Header>()
        assertEquals(listOf(true, false), headers.map { it.expanded })
    }

    @Test fun replyKeepsItsLazyKeyWhenTheTurnCompletes() {
        val inProgress = conversationRows(conversation(true), WorkDetails.Standard, emptyMap())
        val completed = conversationRows(conversation(false), WorkDetails.Standard, emptyMap())
        val draft = inProgress.filterIsInstance<ConversationRow.Text>().single()
        assertTrue(draft.isReply)
        assertEquals(draft.key, reply(completed).key)
        val extended = conversation(false).let { conv ->
            conv.copy(turns = conv.turns.map { it.copy(blocks = it.blocks + Block.Text("new-text", "new final reply", false)) })
        }
        val replies = conversationRows(extended, WorkDetails.Standard, emptyMap()).filterIsInstance<ConversationRow.Text>()
        assertTrue(replies.all { it.isReply })
        assertEquals(listOf("reply", "new final reply"), replies.map { it.block.text })
        assertEquals(draft.key, replies.first().key)
        assertNotEquals(draft.key, replies.last().key)
    }

    @Test fun runningProcessAndToolGroupOnlyOpenOnRequest() {
        val running = conversation(true)
        val completed = conversation(false)
        val runningKey = processExpansionKey(running.turns.single())
        val defaults = conversationRows(running, WorkDetails.Compact, emptyMap())
        assertFalse(header(defaults).expanded)
        assertFalse(defaults.any { it is ConversationRow.Group || it is ConversationRow.Step })
        assertEquals("reply", defaults.filterIsInstance<ConversationRow.Text>().single().block.text)
        val expanded = conversationRows(running, WorkDetails.Compact, mapOf(runningKey to true))
        val liveGroup = expanded.filterIsInstance<ConversationRow.Group>().single()
        assertFalse(liveGroup.expanded)
        val reading = mapOf(runningKey to true, liveGroup.expansionKey to true)
        val folded = conversationRows(completed, WorkDetails.Compact, reading)
        assertEquals(header(defaults).key, header(folded).key)
        assertFalse(header(folded).expanded)
        assertFalse(folded.any { it is ConversationRow.Group || it is ConversationRow.Step })
        val reopened = conversationRows(completed, WorkDetails.Compact,
            reading + (processExpansionKey(completed.turns.single()) to true))
        val completedGroup = reopened.filterIsInstance<ConversationRow.Group>().single()
        assertEquals(liveGroup.key, completedGroup.key)
        assertTrue(completedGroup.expanded)
        assertTrue(reopened.any { it is ConversationRow.Step && it.block.key == "k1" })
        val userClosed = conversationRows(running, WorkDetails.Compact, mapOf(runningKey to false))
        assertFalse(userClosed.any { it is ConversationRow.Step })
    }

    @Test fun finishedTurnExpandsProcessFromTheHeaderAboveTheReply() {
        val conv = conversation(false)
        val folded = conversationRows(conv, WorkDetails.Detailed, emptyMap())
        assertEquals(listOf("Header", "Text", "Outcome", "Footer"), folded.map { it.javaClass.simpleName })
        val status = header(folded)
        assertFalse(status.expanded)
        assertEquals(3, status.process.size)
        val open = conversationRows(conv, WorkDetails.Detailed, mapOf(processExpansionKey(conv.turns.single()) to true))
        val headerAt = open.indexOfFirst { it is ConversationRow.Header }
        val replyAt = open.indexOfFirst { it is ConversationRow.Text }
        assertTrue(open.withIndex().filter { it.value is ConversationRow.Step }.all { it.index in (headerAt + 1) until replyAt })
        assertTrue(open.last() is ConversationRow.Footer)
    }

    @Test fun completedWebProcessCanExpandWhenTheProviderReusesACallId() {
        fun event(seq: Long, type: String, json: String) = LoggedEvent(
            seq, type, seq * 1000, RpcJson.parseToJsonElement(json) as JsonObject,
        )
        val conv = Projector.conversation(listOf(
            event(1, "turn/start", """{"turn":1}"""),
            event(2, "user/message", """{"source":{"kind":"user"},"content":[{"type":"text","text":"Find an example"}]}"""),
            event(3, "tool/call", """{"name":"web_search","callId":"call_0"}"""),
            event(4, "tool/result", """{"message":{"toolCallId":"call_0","content":[{"type":"text","text":"Found example.org"}]}}"""),
            event(5, "tool/call", """{"name":"browser_open","callId":"call_0"}"""),
            event(6, "tool/result", """{"message":{"toolCallId":"call_0","content":[{"type":"text","text":"Opened example.org"}]}}"""),
            event(7, "assistant/message", """{"message":{"content":[{"type":"text","text":"Here is the result"}]}}"""),
            event(8, "turn/end", """{"turn":1,"reason":{"kind":"completed"}}"""),
        ), running = false)
        val turn = conv.turns.single()
        val expanded = mapOf(processExpansionKey(turn) to true)
        val collapsedRows = conversationRows(conv, WorkDetails.Standard, emptyMap())
        assertFalse(collapsedRows.any { it is ConversationRow.Step || it is ConversationRow.Group })
        val group = conversationRows(conv, WorkDetails.Standard, expanded).filterIsInstance<ConversationRow.Group>().single()
        val rows = conversationRows(conv, WorkDetails.Standard, expanded + (group.expansionKey to true))
        assertEquals(rows.size, rows.map { it.key }.distinct().size)
        val tools = rows.filterIsInstance<ConversationRow.Step>().map { it.block as Block.Tool }
        assertEquals(listOf("web_search", "browser_open"), tools.map { it.name })
        assertEquals(listOf("Found example.org", "Opened example.org"), tools.map { it.result })
        assertEquals("Here is the result", reply(rows).block.text)
    }

    @Test fun compactionAfterReplyStaysInTheStepsWithoutHidingOrDuplicatingTheReply() {
        val turn = conversation(false).turns.single().let {
            it.copy(blocks = it.blocks + Block.Compaction("compact", false, 1, 20, "summary", false))
        }
        val rows = conversationRows(Conversation(listOf(turn)), WorkDetails.Detailed, mapOf(processExpansionKey(turn) to true))
        val text = rows.filterIsInstance<ConversationRow.Text>().single()
        assertTrue(text.isReply)
        assertEquals("reply", text.block.text)
        val headerAt = rows.indexOfFirst { it is ConversationRow.Header }
        val compactAt = rows.indexOfFirst { it is ConversationRow.Step && it.block.key == "compact" }
        assertTrue(compactAt in (headerAt + 1) until rows.indexOf(text))
        assertEquals(rows.size, rows.map { it.key }.distinct().size)
    }

    @Test fun runningTurnKeepsItsProcessAboveTheStreamingReplyWithoutAStrip() {
        val running = conversation(true)
        val open = conversationRows(running, WorkDetails.Detailed, mapOf(processExpansionKey(running.turns.single()) to true))
        assertFalse(open.any { it is ConversationRow.Outcome })
        assertTrue(open.indexOfLast { it is ConversationRow.Step } < open.indexOfFirst { it is ConversationRow.Text })
    }

    @Test fun replyOnlyTurnHasNoStepStrip() {
        val conv = conversation(false).let { it.copy(turns = it.turns.map { t -> t.copy(blocks = t.blocks.takeLast(1)) }) }
        val rows = conversationRows(conv, WorkDetails.Standard, emptyMap())
        assertEquals(listOf("Header", "Text", "Outcome", "Footer"), rows.map { it.javaClass.simpleName })
        assertFalse(header(rows).hasProcess)
    }

    @Test fun processCountsClassifyCommandsSeparatelyFromOrdinaryTools() {
        assertEquals(SugarActivity.Command, ToolPresentation.info("bash").sugarActivity())
        assertEquals(SugarActivity.Command, ToolPresentation.info("adb_shell").sugarActivity())
        assertEquals(SugarActivity.Tool, ToolPresentation.info("browser_open").sugarActivity())
    }
}
