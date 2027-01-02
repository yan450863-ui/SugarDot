package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.R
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
    @Test fun pickerWaitsForTwoDistinctTurnsAndIgnoresProgrammaticJumps() {
        val starts = lazy { listOf(1, 16, 19, 24) }
        val picker = TurnPickerState()
        picker.onMove(24, 1, false, starts)
        assertFalse(picker.visible)
        picker.onMove(1, 15, true, starts) // long answer and expanded tools
        picker.onMove(15, 16, true, starts)
        picker.onMove(16, 15, true, starts)
        assertFalse(picker.visible)
        picker.endScroll()
        picker.onMove(16, 19, true, starts)
        assertFalse(picker.visible)
        picker.onMove(19, 24, false, starts) // inertia continues the drag
        assertTrue(picker.visible)
    }

    @Test fun pickerCountsTurnsNotRowsAndHandlesShortChats() {
        val first = conversation(false).turns.single()
        val second = first.copy(key = "second", number = 2)
        val rows = conversationRows(Conversation(listOf(first, second)), mapOf(processExpansionKey(first) to true))
        val starts = lazy { turnStartIndices(rows, 1) }
        assertEquals(listOf(1, rows.indexOfFirst { it.turn == second } + 1), starts.value)
        val picker = TurnPickerState()
        picker.onMove(starts.value.last(), 1, true, starts)
        assertTrue(picker.visible)
        val reverse = TurnPickerState()
        reverse.onMove(9, 0, true, lazy { listOf(0, 4, 8) })
        assertTrue(reverse.visible)
    }

    @Test fun cachedDirectoriesFollowTheVisibleHistoryAcrossEditsAndTruncation() {
        val seed = conversation(false).turns.single()
        fun change(name: String) = Block.Notice("dir-$name", name, io.github.jackwener.dsh.core.session.WORKDIR_CHANGE)
        val first = seed.copy(key = "first", blocks = listOf(change("old"), change("a")) + seed.blocks)
        val second = seed.copy(key = "second", blocks = listOf(change("b")) + seed.blocks)
        val cache = ConversationRowCache()
        fun check(expected: String?, vararg prefix: Turn) {
            val rows = cache.project(Conversation(prefix.toList() + seed), emptyMap())
            assertEquals(expected, rows.filterIsInstance<ConversationRow.Text>().last { it.isReply }.directory)
            assertEquals(expected, rows.filterIsInstance<ConversationRow.Outcome>().last().directory)
        }
        check("b", first, second)
        check("a", first)
        check("a", first, second.copy(blocks = seed.blocks))
        check(null)
    }

    @Test fun streamingHistoryMatchesFreshProjectionAcrossChanges() {
        val seed = conversation(false).turns.single()
        val history = List(500) { seed.copy(key = "turn$it") }
        val cache = ConversationRowCache()
        fun checkRows(list: List<Turn>, expanded: Map<String, Boolean> = emptyMap()): List<ConversationRow> {
            val value = Conversation(turns = list)
            val actual = cache.project(value, expanded)
            assertEquals(conversationRows(value, expanded), actual)
            return actual
        }
        val original = checkRows(history)
        val live = seed.copy(key = "live", status = TurnStatus.Running)
        val next = checkRows(history + live)
        assertTrue(original.first() === next.first())
        checkRows(history + live.copy(blocks = emptyList()))
        checkRows(history, mapOf(processExpansionKey(history[10]) to true))
        checkRows(history.drop(15))
        checkRows(emptyList())
    }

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

    @Test fun commandGroupsExposeIssuesAndKeepIndividualStates() {
        val events = listOf(tool(1), tool(2), tool(3).copy(state = ToolState.Error),
            tool(4).copy(state = ToolState.Rejected), tool(5).copy(state = ToolState.Stopped),
            tool(6).copy(name = "file_delete"), tool(7).copy(name = "file_move"),
            tool(8).copy(state = ToolState.Running, endTime = null))
        val turn = conversation(true).turns.single().copy(blocks = events)
        val rows = conversationRows(Conversation(listOf(turn)), mapOf(processExpansionKey(turn) to true))
        assertTrue(header(rows).expanded)
        val groups = rows.filterIsInstance<ConversationRow.Group>()
        assertEquals(listOf(events.take(2), events.slice(5..6)), groups.map { it.tools })
        val steps = rows.filterIsInstance<ConversationRow.Step>().map { it.block }
        assertEquals(events.slice(2..4) + events.last(), steps)
        val opened = conversationRows(Conversation(listOf(turn)), groups.associate { it.expansionKey to true })
        assertEquals(events, opened.filterIsInstance<ConversationRow.Step>().map { it.block })
        assertEquals(events.last(), rows.filterIsInstance<ConversationRow.Step>().single { it.live }.block)
        assertEquals(ExecutionSummary(4, 1, 1, 1, 1), executionSummary(header(rows).process))
        assertEquals(rows.size, rows.map { it.key }.distinct().size)
    }

    @Test fun mixedWorkSharesOneRowAndUnrelatedCustomToolsStillRequireMatchingNames() {
        val tools = listOf("grep", "glob", "bash", "read", "file_read", "write", "custom_a", "custom_b", "custom_b", "grep")
            .mapIndexed { index, name -> tool(index).copy(name = name) }
        val turn = conversation(false).turns.single().copy(blocks = tools)
        val conv = Conversation(listOf(turn))
        val rows = conversationRows(conv, mapOf(processExpansionKey(turn) to true))
        val groups = rows.filterIsInstance<ConversationRow.Group>()
        assertEquals(listOf(tools.take(6), tools.slice(7..8)), groups.map { it.tools })
        assertTrue(groups.none { it.expanded })
        val singles = rows.filterIsInstance<ConversationRow.Step>()
        assertEquals(listOf(6, 9).map { tools[it] }, singles.map { it.block })
    }

    @Test fun mixedIntegrationKeepsItsAnchorAndRevealsTheOriginalOrder() {
        val tools = listOf("mcp__magpie_artifacts__publish", "bash", "web_search", "bash", "edit",
            "mcp__magpie_artifacts__publish", "web_search").mapIndexed { i, name -> tool(i).copy(name = name) }
        val turn = conversation(true).turns.single()
        fun rows(count: Int, choices: Map<String, Boolean> = emptyMap()) =
            conversationRows(Conversation(listOf(turn.copy(blocks = tools.take(count)))), choices)
        val anchor = rows(2).filterIsInstance<ConversationRow.Group>().single()
        val group = rows(tools.size).filterIsInstance<ConversationRow.Group>().single()
        assertEquals(anchor.key, group.key)
        assertEquals(tools, group.tools)
        assertEquals(tools, rows(tools.size, mapOf(group.key to true)).filterIsInstance<ConversationRow.Step>().map { it.block })
    }

    @Test fun aNewTurnStaysOpenAcrossSummariesAndOnlyClosesWithTheFinalReply() {
        val turn = conversation(true).turns.single().copy(blocks = emptyList())
        val cache = ConversationRowCache()
        fun rows(t: Turn) = cache.project(Conversation(listOf(t)), emptyMap())
        assertTrue(header(rows(turn)).expanded)
        val summary = Block.Text("s", "已检查文件", false)
        val next = tool(3).copy(state = ToolState.Running, endTime = null)
        val first = turn.copy(blocks = listOf(tool(1), tool(2), summary))
        val original = rows(first)
        val working = rows(first.copy(blocks = first.blocks + next))
        assertTrue(header(original).expanded)
        assertTrue(header(working).expanded)
        assertEquals(reply(original).key, working.filterIsInstance<ConversationRow.Text>().single().key)
        assertEquals(next, working.filterIsInstance<ConversationRow.Step>().single { it.live }.block)
        val last = first.copy(blocks = first.blocks + tool(3) + tool(4) + Block.Text("a", "已完成", false))
        val live = rows(last)
        assertTrue(header(live).expanded)
        assertEquals(2, live.filterIsInstance<ConversationRow.Group>().size)
        val done = rows(last.copy(status = TurnStatus.Completed))
        assertFalse(header(done).expanded)
        assertEquals(reply(live).key, reply(done).key)
        assertEquals(listOf("已完成"), done.filterIsInstance<ConversationRow.Text>().map { it.block.text })
    }

    @Test fun onlyIdleGapsOverFiveSecondsStartAnotherGroup() {
        val turn = conversation(true).turns.single()
        val tools = listOf(
            tool(1).copy(startTime = 1, endTime = 20_000),
            tool(2).copy(startTime = 2, endTime = 30),
            tool(3).copy(startTime = 25_000, endTime = 25_100),
            tool(4).copy(startTime = 30_101, endTime = 30_200),
            tool(5).copy(startTime = 30_201, endTime = 30_300),
        )
        fun groups(count: Int) = conversationRows(Conversation(listOf(turn.copy(blocks = tools.take(count)))),
            emptyMap()).filterIsInstance<ConversationRow.Group>()
        val first = groups(3).single()
        assertEquals(first.tools, groups(4).single().tools)
        assertEquals(listOf(tools.take(3), tools.drop(3)), groups(5).map { it.tools })
        assertEquals(first.key, groups(5).first().key)
    }

    @Test fun interruptedOrUnfinishedWorkDoesNotAutoClose() {
        val turn = conversation(false).turns.single()
        val waiting = turn.copy(outcome = io.github.jackwener.dsh.core.session.TurnOutcome("pending_work", 1))
        for (t in listOf(waiting, turn.copy(blocks = turn.blocks.dropLast(1)), turn.copy(status = TurnStatus.Stopped))) {
            assertTrue(header(conversationRows(Conversation(listOf(t)), emptyMap())).expanded)
        }
    }

    @Test fun editsAndWritesFoldUntilNarrationFailureOrAnActiveCall() {
        val edits = listOf("edit", "file_write", "write", "str_replace_editor").mapIndexed { i, name ->
            tool(i).copy(name = name, args = JsonObject(mapOf("path" to kotlinx.serialization.json.JsonPrimitive("协作.md"))))
        }
        val failure = edits.first().copy(key = "failure", state = ToolState.Error)
        val active = edits.last().copy(key = "active", state = ToolState.Running)
        val blocks = edits.take(2) + Block.Text("note", "检查", false) + edits.drop(2) + failure + active
        val turn = conversation(true).turns.single().copy(blocks = blocks)
        val rows = conversationRows(Conversation(listOf(turn)), emptyMap())
        assertEquals(listOf(edits.take(2), edits.drop(2)), rows.filterIsInstance<ConversationRow.Group>().map { it.tools })
        assertEquals(listOf(failure, active), rows.filterIsInstance<ConversationRow.Step>().filterNot { it.grouped }.map { it.block })
    }

    @Test fun previewStaysOpenAndHonorsManualChoiceThroughSettlement() {
        val turn = conversation(true).turns.single().copy(blocks = listOf(Block.Text("note", "进度", false), tool(1)))
        val preview = AssistantReplyPreview("a", 1, 2, publicSummary = "摘要")
        val base = Conversation(listOf(turn))
        val cache = ConversationRowCache()
        val before = cache.project(Projector.withAssistantPreview(base, preview), emptyMap())
        assertTrue(header(before).expanded)
        assertTrue(before.none { it is ConversationRow.ReplyDivider })
        val live = Projector.withAssistantPreview(base, preview.copy(text = "正文"))
        val done = Conversation(listOf(turn.copy(status = TurnStatus.Completed, blocks = turn.blocks +
            Block.Reasoning("summary", "摘要") + Block.Text("final", "正文", false))))
        for (conv in listOf(live, done)) {
            val automatic = cache.project(conv, emptyMap())
            assertEquals(conv == live, header(automatic).expanded)
            assertEquals(if (conv == live) listOf("进度", "正文") else listOf("正文"),
                automatic.filterIsInstance<ConversationRow.Text>().map { it.block.text })
            val folded = cache.project(conv, mapOf(processExpansionKey(turn) to false))
            assertFalse(header(folded).expanded)
            assertEquals(listOf("正文"), folded.filterIsInstance<ConversationRow.Text>().map { it.block.text })
            assertTrue(folded.none { it is ConversationRow.ReplyDivider || it is ConversationRow.Step })
            val open = cache.project(conv, mapOf(processExpansionKey(turn) to true))
            assertEquals(reply(folded).key, reply(open).key)
            assertEquals(listOf("进度", "正文"), open.filterIsInstance<ConversationRow.Text>().map { it.block.text })
            assertEquals(2, open.filterIsInstance<ConversationRow.Step>().size)
            assertEquals(conv == done, open[open.indexOf(reply(open)) - 1] is ConversationRow.ReplyDivider)
        }
    }

    @Test fun imageViewsShareOneGroupSeparateFromAdjacentReads() {
        val tools = listOf("read", "read_image", "view_image", "file_read")
            .mapIndexed { index, name -> tool(index).copy(name = name) }
        val turn = conversation(false).turns.single().copy(blocks = tools)
        val rows = conversationRows(Conversation(listOf(turn)), mapOf(processExpansionKey(turn) to true))
        val group = rows.filterIsInstance<ConversationRow.Group>().single()
        assertEquals(tools.slice(1..2), group.tools)
        assertTrue(group.tools.all { it.isImageView && ToolPresentation.info(it.name).icon == R.drawable.sugar_gallery })
        assertEquals(listOf(tools.first(), tools.last()), rows.filterIsInstance<ConversationRow.Step>().filterNot { it.grouped }.map { it.block })
        assertEquals(mapOf(ProcessKind.File to 2, ProcessKind.Image to 2), processCounts(tools))
    }

    @Test fun mixedRunsRespectNarrationNoticesAndLiveReasoning() {
        val blocks = listOf(tool(1), Block.Reasoning("r", "progress"), tool(2),
            Block.Text("p", "checking files", false), tool(3), tool(4), Block.Notice("n", "retry"),
            tool(5), Block.Reasoning("live", "reading"))
        val turn = conversation(true).turns.single().copy(blocks = blocks)
        val conv = Conversation(listOf(turn))
        val open = mapOf(processExpansionKey(turn) to true)
        val rows = conversationRows(conv, open)
        val groups = rows.filterIsInstance<ConversationRow.Group>()
        assertEquals(listOf(tool(3), tool(4)), groups.single().tools)
        assertEquals(listOf("k1", "r", "k2", "n", "k5", "live"),
            rows.filterIsInstance<ConversationRow.Step>().filterNot { it.grouped }.map { it.block.key })
        assertEquals("p", rows.filterIsInstance<ConversationRow.Text>().single().block.key)
        assertEquals("live", rows.filterIsInstance<ConversationRow.Step>().single { it.live }.block.key)
        val all = conversationRows(conv, open + (groups.single().key to true))
        assertEquals(blocks.filterNot { it is Block.Text }, all.filterIsInstance<ConversationRow.Step>().map { it.block })
    }

    @Test fun noInventedWorkFromAssistantProse() {
        val summary = executionSummary(listOf(Block.Text("text", "已完成 15 个任务", false), Block.Reasoning("r", "ok")))
        assertEquals(ExecutionSummary(0, 0, 0, 0, 0), summary)
        assertFalse(summary.hasIssues)
    }

    @Test fun countersSeparateSearchAndFilesAndOmitEmptyKinds() {
        val counts = processCounts(listOf(tool(1), tool(2).copy(name = "grep"), tool(3).copy(name = "read"),
            tool(4).copy(name = "web_search")))
        assertEquals(mapOf(ProcessKind.Command to 1, ProcessKind.Search to 2, ProcessKind.File to 1), counts)
    }

    private fun header(rows: List<ConversationRow>) = rows.filterIsInstance<ConversationRow.Header>().single()

    @Test fun liveBodyIsVisibleDuringRunAndFinalBodyReplacesIt() {
        val running = conversation(true)
        val beforeFinal = running.copy(turns = running.turns.map { it.copy(blocks = it.blocks.dropLast(1)) })
        val live = Projector.withAssistantPreview(beforeFinal, AssistantReplyPreview("attempt", 1, 0, "first part"))
        val partial = conversationRows(live, emptyMap()).filterIsInstance<ConversationRow.Text>().single()
        assertTrue(partial.block.streaming)
        assertEquals("first part", partial.block.text)
        val final = conversationRows(running, emptyMap()).filterIsInstance<ConversationRow.Text>().single()
        assertFalse(final.block.streaming)
        assertEquals("reply", final.block.text)
        assertEquals(beforeFinal, Projector.withAssistantPreview(beforeFinal, AssistantReplyPreview("stale", 2, 0, "other turn")))
    }

    @Test fun completedProcessIsFoldedAndReplyRemainsVisible() {
        val rows = conversationRows(conversation(false), emptyMap())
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
        val partialReply = reply(conversationRows(partial, emptyMap())).block
        assertEquals(TurnStatus.Stopped, partial.turns.single().status)
        assertEquals("first part", partialReply.text)
        assertTrue(partialReply.interrupted)
        assertFalse(partialReply.streaming)

        val settled = event(2, "assistant/message",
            """{"turn":1,"step":0,"message":{"content":[{"type":"text","text":"first part and the rest"}]}}""")
        val complete = Projector.conversation(listOf(start, settled, stopped), running = false)
        assertEquals("first part and the rest", reply(conversationRows(complete, emptyMap())).block.text)
    }

    @Test fun expandingAGroupCreatesSeparateLazyItemsAndPreservesKeys() {
        val conv = conversation(false)
        val open = mapOf(processExpansionKey(conv.turns.single()) to true)
        val folded = conversationRows(conv, open)
        val group = folded.filterIsInstance<ConversationRow.Group>().single()
        val opened = conversationRows(conv, open + (group.expansionKey to true))
        assertEquals(2, group.tools.size)
        assertEquals("reason", folded.filterIsInstance<ConversationRow.Step>().single().block.key)
        assertEquals(3, opened.filterIsInstance<ConversationRow.Step>().size)
        assertEquals(opened.filterIsInstance<ConversationRow.Step>().drop(1).map { it.key }.toSet(),
            opened.disclosureRows(group.expansionKey))
        assertEquals(opened.subList(1, opened.indexOf(reply(opened))).map { it.key }.toSet(),
            opened.disclosureRows(processExpansionKey(conv.turns.single())))
        assertEquals(folded.last().key, opened.last().key)
        assertEquals(reply(folded).key, reply(opened).key)
    }

    @Test fun foldedTurnsKeepFinalReplyAndFooter() {
        val rows = conversationRows(conversation(false), emptyMap())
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
        val headers = conversationRows(next, expansion).filterIsInstance<ConversationRow.Header>()
        assertEquals(listOf(true, false), headers.map { it.expanded })
    }

    @Test fun streamingSettlementRetainsSlotEvenWhenReasoningArrivesWithText() {
        val base = conversation(true)
        val turn = base.turns.single().copy(blocks = listOf(tool(1)))
        val live = Projector.withAssistantPreview(Conversation(listOf(turn)), AssistantReplyPreview("a", 1, 2, "hello"))
        val complete = turn.copy(status = TurnStatus.Completed, blocks = turn.blocks +
            listOf(Block.Reasoning("r2", "summary"), Block.Text("x99", "hello world", false)))
        val open = mapOf(processExpansionKey(turn) to true)
        val before = reply(conversationRows(live, open))
        val after = reply(conversationRows(Conversation(listOf(complete)), open))
        assertNotEquals(before.block.key, after.block.key)
        assertEquals(before.key, after.key)
        assertEquals("hello world", after.block.text)
    }

    @Test fun incompleteMarkdownIsBufferedOnlyUntilStable() {
        val table = "引言\n\n| 来源 | 说明 |\n|---|---|\n| a | 文件 |"
        assertEquals("引言", stableStreamPrefix(table))
        assertEquals(table, stableStreamPrefix(table + "\n\n"))
        assertEquals(table, stableStreamPrefix(table.replace("\n", "\r\n") + "\r\n\r\n").replace("\r", ""))
        assertEquals("查看", stableStreamPrefix("查看 [详情](https://ex"))
        assertEquals("查看 [详情](https://example.org)", stableStreamPrefix("查看 [详情](https://example.org)"))
        assertEquals("正文", stableStreamPrefix("正文\n\n##"))
        assertEquals("普通文本", stableStreamPrefix("普通文本"))
        assertEquals("", stableStreamPrefix("\n| x"))
    }

    @Test fun replyKeepsItsLazyKeyWhenTheTurnCompletes() {
        val inProgress = conversationRows(conversation(true), emptyMap())
        val completed = conversationRows(conversation(false), emptyMap())
        val draft = inProgress.filterIsInstance<ConversationRow.Text>().single()
        assertTrue(draft.isReply)
        assertEquals(draft.key, reply(completed).key)
        val extended = conversation(false).let { conv ->
            conv.copy(turns = conv.turns.map { it.copy(blocks = it.blocks + Block.Text("new-text", "new final reply", false)) })
        }
        val replies = conversationRows(extended, emptyMap()).filterIsInstance<ConversationRow.Text>()
        assertTrue(replies.all { it.isReply })
        assertEquals(listOf("reply", "new final reply"), replies.map { it.block.text })
        assertEquals(draft.key, replies.first().key)
        assertNotEquals(draft.key, replies.last().key)
    }

    @Test fun assistantMessageKeepsItsSlotAcrossToolStartAndDisclosure() {
        val turn = conversation(true).turns.single()
        val first = Block.Text("first", "Checking files", false)
        fun rows(blocks: List<Block>, open: Boolean = false) = conversationRows(
            Conversation(listOf(turn.copy(blocks = blocks))), if (open) mapOf(processExpansionKey(turn) to true) else emptyMap())
        val before = reply(rows(listOf(first)))
        val working = listOf(first, tool(1), tool(2))
        for (open in listOf(false, true)) {
            val during = rows(working, open)
            val message = during.filterIsInstance<ConversationRow.Text>().single()
            assertTrue(header(during).expanded)
            val group = during.filterIsInstance<ConversationRow.Group>().single()
            assertEquals(working.drop(1), group.tools)
            assertTrue(during.indexOf(message) < during.indexOf(group))
            assertEquals(before.key, message.key)
            assertFalse(message.isReply)
            val withAnswer = rows(working + Block.Text("answer", "Done", false), open)
            assertEquals(listOf("Checking files", "Done"),
                withAnswer.filterIsInstance<ConversationRow.Text>().map { it.block.text })
            assertFalse(withAnswer.any { it is ConversationRow.ReplyDivider })
            assertEquals("Done", reply(withAnswer).block.text)
        }
    }

    @Test fun runningProcessStaysOpenAndGroupsKeepTheirKeys() {
        val running = Conversation(listOf(conversation(true).turns.single().let { it.copy(blocks = it.blocks.dropLast(1)) }))
        val completed = conversation(false)
        val runningKey = processExpansionKey(running.turns.single())
        val defaults = conversationRows(running, emptyMap())
        assertTrue(header(defaults).expanded)
        val liveGroup = defaults.filterIsInstance<ConversationRow.Group>().single()
        assertFalse(liveGroup.expanded)
        assertEquals("reason", defaults.filterIsInstance<ConversationRow.Step>().single().block.key)
        assertTrue(defaults.none { it is ConversationRow.ReplyDivider || it is ConversationRow.Text })
        val foldedLive = conversationRows(running, mapOf(runningKey to false))
        val folded = conversationRows(completed, emptyMap())
        val groupKey = "${completed.turns.single().key}/group/k1"
        val reopened = conversationRows(completed, mapOf(runningKey to true, groupKey to true))
        assertEquals(header(folded).key, header(reopened).key)
        assertTrue(header(reopened).expanded)
        assertFalse(header(folded).expanded)
        assertFalse(header(foldedLive).expanded)
        assertTrue(foldedLive.none { it is ConversationRow.Step || it is ConversationRow.Group })
        val completedGroup = reopened.filterIsInstance<ConversationRow.Group>().single()
        assertTrue(completedGroup.expanded)
        assertTrue(reopened.any { it is ConversationRow.Step && it.block.key == "k1" })
        assertEquals(liveGroup.key, completedGroup.key)
        assertEquals(listOf("reason", "k1", "k2"), reopened.filterIsInstance<ConversationRow.Step>().map { it.block.key })
    }

    @Test fun openingAnIntegrationStillKeepsItsMethodCallsFolded() {
        val tools = (1..2).map { tool(it).copy(name = "mcp__ai_android__elements") }
        val conv = Conversation(listOf(conversation(true).turns.single().copy(blocks = tools)))
        val group = conversationRows(conv, emptyMap()).filterIsInstance<ConversationRow.Group>().single()
        val opened = mapOf(group.key to true)
        val rows = conversationRows(conv, opened)
        val method = rows.filterIsInstance<ConversationRow.Group>().single { it.method != null }
        assertFalse(method.expanded)
        assertFalse(rows.any { it is ConversationRow.Step })
        val calls = conversationRows(conv, opened + (method.key to true))
        assertEquals(tools, calls.filterIsInstance<ConversationRow.Step>().map { it.block })
    }

    @Test fun rapidCompletionsKeepProgressAndRunningToolsVisible() {
        val turn = conversation(true).turns.single()
        fun rows(blocks: List<Block>, expansion: Map<String, Boolean> = emptyMap()) =
            conversationRows(Conversation(listOf(turn.copy(blocks = blocks))), expansion)
        val tools = (1..4).map(::tool)
        val firstGroup = rows(tools.take(2))
        val joining = firstGroup.stageToolBatch(firstGroup.joiningTools())
        assertEquals(tools.take(2), joining.filterIsInstance<ConversationRow.Step>().map { it.block })
        assertFalse(firstGroup.any { it is ConversationRow.Step })
        val before = rows(tools.take(2) + tools.drop(2).map { it.copy(state = ToolState.Running) })
        val settled = before.joiningTools()
        val group = before.filterIsInstance<ConversationRow.Group>().single()
        val reply = Block.Text("body", "正文", false, streaming = true)
        val show = mapOf(processExpansionKey(turn) to true)
        assertTrue(header(rows(tools.take(3) + tools.last().copy(state = ToolState.Running) + reply)).expanded)
        assertTrue(header(rows(tools + reply)).expanded)
        for (count in 3..4) {
            val projected = rows(tools.take(count) + tools.drop(count).map { it.copy(state = ToolState.Running) } + reply, show)
            val staged = projected.stageToolBatch(projected.joiningTools() - settled)
            assertEquals(2, staged.filterIsInstance<ConversationRow.Group>().single().tools.size)
            assertEquals(before.filterIsInstance<ConversationRow.Step>().map { it.key }, staged.filterIsInstance<ConversationRow.Step>().map { it.key })
            assertEquals(reply, staged.filterIsInstance<ConversationRow.Text>().single().block)
        }
        val after = rows(tools + reply, show).stageToolBatch(emptySet())
        assertEquals(tools, after.filterIsInstance<ConversationRow.Group>().single().tools)
        assertEquals(reply, after.filterIsInstance<ConversationRow.Text>().single().block)
        assertFalse(after.filterIsInstance<ConversationRow.Group>().single().expanded)
        assertFalse(after.any { it is ConversationRow.Step })
        val opened = rows(tools + reply, show + (group.key to true))
        assertEquals(tools, opened.filterIsInstance<ConversationRow.Step>().map { it.block })
    }

    @Test fun liveOutputFoldsByJobAndKeepsDisclosureAsPollsFinish() {
        val turn = conversation(true).turns.single()
        fun poll(i: Int, id: String) = tool(i).copy(name = "linux_output",
            args = JsonObject(mapOf("job_id" to kotlinx.serialization.json.JsonPrimitive(id))))
        val finished = listOf(poll(1, "a"), poll(2, "a"))
        val next = poll(3, "a")
        fun rows(last: Block.Tool, expanded: Map<String, Boolean>) = conversationRows(
            Conversation(listOf(turn.copy(blocks = finished + last + poll(4, "b")))), expanded)
        val live = rows(next.copy(state = ToolState.Running, endTime = null), emptyMap())
        val group = live.filterIsInstance<ConversationRow.Group>().single()
        assertEquals(finished, group.tools)
        assertEquals(next.key, live.filterIsInstance<ConversationRow.Step>().single { it.live }.block.key)
        val updated = rows(next, mapOf(group.key to true)).filterIsInstance<ConversationRow.Group>().single()
        assertTrue(updated.expanded)
        assertEquals(finished + next, updated.tools)
    }

    @Test fun sameTurnSteerDoesNotAddAnEndHeaderToProse() {
        val turn = conversation(true).turns.single().copy(status = TurnStatus.Steered,
            blocks = listOf(Block.Text("a", "Checking", false)))
        val rows = conversationRows(Conversation(listOf(turn)), emptyMap())
        assertTrue(rows.none { it is ConversationRow.Header })
        assertEquals("Checking", reply(rows).block.text)
    }

    @Test fun answerAndSteerKeepOneHeaderWithTheOriginalMessages() {
        fun user(seq: Long) = io.github.jackwener.dsh.core.session.UserMsg(seq, seq * 100, "message $seq", 0, 0)
        val question = conversation(false).turns.single().copy(user = user(1), startTime = 100, endTime = 120,
            blocks = listOf(tool(1), Block.Text("ask", "which?", false)), usage = Usage(output = 50),
            outcome = io.github.jackwener.dsh.core.session.TurnOutcome("needs_user", 0))
        val answer = question.copy(key = "answer", number = 2, user = user(2), startTime = 200, endTime = 300,
            blocks = listOf(tool(2)), status = TurnStatus.Steered, outcome = null)
        val steer = answer.copy(key = "steer", user = user(3), startTime = 300, endTime = null,
            status = TurnStatus.Running, blocks = listOf(tool(3)))
        val cache = ConversationRowCache()
        val initial = cache.project(Conversation(listOf(question)), emptyMap())
        val live = cache.project(Conversation(listOf(question, answer, steer)), emptyMap())
        assertEquals(header(initial).key, header(live).key)
        assertEquals(listOf("k1", "k2", "k3"), header(live).process.map { it.key })
        assertEquals(listOf(0), turnStartIndices(live, 0))
        assertEquals(3, live.disclosureRows(processExpansionKey(question)).size)
        val done = steer.copy(status = TurnStatus.Completed, endTime = 350,
            blocks = steer.blocks + Block.Text("done", "finished", false))
        val history = Conversation(listOf(question, answer, done))
        val folded = cache.project(history, emptyMap())
        assertEquals(conversationRows(history, emptyMap()), folded)
        assertEquals(170L, header(folded).elapsed)
        assertEquals(150L, folded.filterIsInstance<ConversationRow.Footer>().single().metrics.usage.output)
        assertEquals(listOf(1L, 2L, 3L), folded.filterIsInstance<ConversationRow.User>().map { it.turn.user!!.seq })
        assertEquals(listOf("which?", "finished"), folded.filterIsInstance<ConversationRow.Text>().map { it.block.text })
        val next = cache.project(Conversation(history.turns + done.copy(key = "next", number = 3)), emptyMap())
        assertEquals(2, next.count { it is ConversationRow.Header })
        assertEquals(initial, cache.project(Conversation(listOf(question)), emptyMap()))
    }

    @Test fun finishedTurnExpandsProcessFromTheHeaderAboveTheReply() {
        val conv = conversation(false)
        val folded = conversationRows(conv, emptyMap())
        assertEquals(listOf("Header", "Text", "Outcome", "Footer"), folded.map { it.javaClass.simpleName })
        val status = header(folded)
        assertFalse(status.expanded)
        assertEquals(3, status.process.size)
        val open = conversationRows(conv, mapOf(processExpansionKey(conv.turns.single()) to true))
        val headerAt = open.indexOfFirst { it is ConversationRow.Header }
        val replyAt = open.indexOfFirst { it is ConversationRow.Text }
        assertTrue(open.withIndex().filter { it.value is ConversationRow.Step }.all { it.index in (headerAt + 1) until replyAt })
        assertTrue(open.last() is ConversationRow.Footer)
    }

    @Test fun completedReadsStayCompactAndRetainAll24Calls() {
        val events = mutableListOf<LoggedEvent>()
        fun event(type: String, json: String) {
            val seq = events.size + 1L
            events += LoggedEvent(seq, type, seq * 1000, RpcJson.parseToJsonElement(json) as JsonObject)
        }
        event("turn/start", """{"turn":1}""")
        event("assistant/message", """{"message":{"content":[{"type":"text","text":"Checking files"}]}}""")
        repeat(24) { i ->
            event("tool/call", """{"name":"read","callId":"call_0","arguments":"{}"}""")
            event("tool/result", """{"message":{"toolCallId":"call_0","content":[{"type":"text","text":"file $i"}]}}""")
        }
        event("assistant/message", """{"message":{"content":[{"type":"text","text":"Done"}]}}""")
        event("turn/end", """{"turn":1,"reason":{"kind":"completed"}}""")
        val conv = Projector.conversation(events, running = false)
        val cache = ConversationRowCache()
        val folded = cache.project(conv, emptyMap())
        assertEquals(24, header(folded).process.count { it is Block.Tool })
        assertFalse(folded.any { it is ConversationRow.Step || it is ConversationRow.Group })
        val open = mapOf(processExpansionKey(conv.turns.single()) to true)
        val group = cache.project(conv, open).filterIsInstance<ConversationRow.Group>().single()
        val rows = cache.project(conv, open + (group.key to true))
        val calls = rows.filterIsInstance<ConversationRow.Step>().map { it.block as Block.Tool }
        assertEquals(24, calls.size)
        assertEquals(rows.size, rows.map { it.key }.distinct().size)
        assertEquals(listOf("Checking files", "Done"), rows.filterIsInstance<ConversationRow.Text>().map { it.block.text })
        assertEquals(folded, cache.project(conv, emptyMap()))
    }

    @Test fun progressStaysBetweenRunsAndFoldingNeverShowsReasoning() {
        val blocks = listOf(Block.Reasoning("r", "private"), Block.Text("a", "Starting", false),
            tool(1), tool(2), Block.Text("b", "Checking", false), tool(3), tool(4), Block.Text("c", "Done", false))
        val live = conversation(true).turns.single().copy(blocks = blocks)
        val done = live.copy(status = TurnStatus.Completed, endTime = 1)
        fun rows(turn: Turn, expansion: Map<String, Boolean>) = conversationRows(Conversation(listOf(turn)), expansion)
        val running = rows(live, mapOf(processExpansionKey(live) to true))
        val liveGroups = running.filterIsInstance<ConversationRow.Group>()
        assertEquals(listOf(blocks.first()), running.filterIsInstance<ConversationRow.Step>().filterNot { it.grouped }.map { it.block })
        val doneGroups = rows(done, mapOf(processExpansionKey(done) to true)).filterIsInstance<ConversationRow.Group>()
        assertEquals(doneGroups.map { it.key }, liveGroups.map { it.key })
        assertEquals(listOf(listOf(tool(1), tool(2)), listOf(tool(3), tool(4))), doneGroups.map { it.tools })
        val opened = doneGroups.associate { it.expansionKey to true }
        for (turn in listOf(live, done)) {
            val all = rows(turn, opened + (processExpansionKey(turn) to true))
            assertEquals(blocks, all.mapNotNull {
                when (it) {
                    is ConversationRow.Text -> it.block
                    is ConversationRow.Step -> it.block
                    else -> null
                }
            })
        }
        val folded = rows(done, opened)
        assertEquals(blocks.dropLast(1), header(folded).process)
        assertFalse(folded.any { it is ConversationRow.Step || it is ConversationRow.Group })
        val text = folded.filterIsInstance<ConversationRow.Text>()
        assertEquals(listOf("Done"), text.map { it.block.text })
        assertEquals("Done", reply(folded).block.text)
        assertEquals(reply(running).key, reply(folded).key)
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
        val collapsedRows = conversationRows(conv, emptyMap())
        assertFalse(collapsedRows.any { it is ConversationRow.Step || it is ConversationRow.Group })
        val rows = conversationRows(conv, expanded)
        assertFalse(rows.any { it is ConversationRow.Group })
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
        val rows = conversationRows(Conversation(listOf(turn)), mapOf(processExpansionKey(turn) to true))
        val text = rows.filterIsInstance<ConversationRow.Text>().single()
        assertTrue(text.isReply)
        assertEquals("reply", text.block.text)
        val headerAt = rows.indexOfFirst { it is ConversationRow.Header }
        val compactAt = rows.indexOfFirst { it is ConversationRow.Step && it.block.key == "compact" }
        assertTrue(compactAt in (headerAt + 1) until rows.indexOf(text))
        assertEquals(rows.size, rows.map { it.key }.distinct().size)
    }

    @Test fun reasoningStopsBeingLiveWhenReplyStarts() {
        val turn = conversation(true).turns.single()
        fun rows(vararg blocks: Block) = conversationRows(Conversation(listOf(turn.copy(blocks = blocks.toList()))), emptyMap())
        val thought = Block.Reasoning("r", "thinking")
        val before = rows(thought)
        assertTrue(header(before).expanded)
        val step = before.filterIsInstance<ConversationRow.Step>().single()
        assertTrue(step.live)
        val answer = Block.Text("answer", "reply", false)
        assertTrue(header(rows(thought, answer)).expanded)
        val during = conversationRows(Conversation(listOf(turn.copy(blocks = listOf(thought, answer)))),
            mapOf(processExpansionKey(turn) to true))
        assertTrue(header(during).expanded)
        assertFalse(during.any { it is ConversationRow.Outcome })
        assertTrue(during.none { it is ConversationRow.ReplyDivider })
        val previous = during.filterIsInstance<ConversationRow.Step>().single()
        assertEquals(step.key, previous.key)
        assertFalse(previous.live)
        assertEquals(previous, during[during.indexOf(reply(during)) - 1])
        assertEquals("reply", reply(during).block.text)
    }

    @Test fun replyOnlyTurnHasNoStepStrip() {
        val conv = conversation(false).let { it.copy(turns = it.turns.map { t -> t.copy(blocks = t.blocks.takeLast(1)) }) }
        val rows = conversationRows(conv, emptyMap())
        assertEquals(listOf("Header", "Text", "Outcome", "Footer"), rows.map { it.javaClass.simpleName })
        assertFalse(header(rows).hasProcess)
        assertTrue(conversationRows(conv, mapOf(processExpansionKey(conv.turns.single()) to true))
            .none { it is ConversationRow.ReplyDivider })
    }

    @Test fun processCountsClassifyCommandsSeparatelyFromOrdinaryTools() {
        assertEquals(SugarActivity.Command, ToolPresentation.info("bash").sugarActivity())
        assertEquals(SugarActivity.Command, ToolPresentation.info("adb_shell").sugarActivity())
        assertEquals(SugarActivity.Tool, ToolPresentation.info("browser_open").sugarActivity())
    }

    @Test fun footerShowsOnlyCompleteMetricsAtNarrowWidths() {
        val widths = listOf(42, 31, 58, 34, 16)
        assertEquals(listOf(0, 1, 2, 3), footerSlots(widths, 4, 177))
        assertEquals(listOf(2, 3), footerSlots(widths, 4, 176))
        val withTime = listOf(42, 31, 58, 34, 35, 16)
        assertEquals(listOf(0, 1, 2, 3, 4), footerSlots(withTime, 4, 216))
        assertEquals(listOf(0, 1, 2, 3), footerSlots(withTime, 4, 215))
        assertEquals(listOf(2, 3), footerSlots(withTime, 4, 96))
        assertEquals(listOf(2, 3), footerSlots(widths, 4, 96))
        assertEquals(listOf(2), footerSlots(widths, 4, 95))
        assertEquals(listOf(4), footerSlots(widths, 4, 45))
        assertEquals(listOf(2), footerSlots(listOf(42, 31, 58, 16), 4, 96))
    }
}
