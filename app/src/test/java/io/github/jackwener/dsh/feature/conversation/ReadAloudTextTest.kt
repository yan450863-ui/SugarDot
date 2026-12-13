package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnStatus
import io.github.jackwener.dsh.core.session.Usage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudTextTest {
    @Test fun speaksOnlyAnswerWhenReasoningIsEmbeddedInMarkdown() {
        assertEquals("今天晴。", speechPlainText("<think>测试占位</think>今天晴。"))
        assertEquals("今天晴。", speechPlainText("<thinking>\n测试占位\n</thinking>\n**今天晴。**"))
        assertEquals("今天晴。", speechPlainText("测试占位</think>今天晴。"))
        assertEquals("", speechPlainText("<think>测试占位"))
        assertEquals("结果。", speechPlainText("<THINK>甲<thinking>乙</thinking>丙</THINK>结果。<analysis>丁"))
        assertEquals("结果。", speechPlainText("<|channel|>analysis<|message|>甲<|end|><|channel|>final<|message|>结果。"))
        assertEquals("结果。", speechPlainText("<|begin_of_thought|>甲<|end_of_thought|>结果。"))
    }

    @Test fun speechUsesOnlyTheFinalReplyAfterToolsAndSkipsEmptyOrUnsettledTurns() {
        val work = listOf(Block.Text("before", "我来查询。", false),
            Block.Tool("t", "c", "lookup", "{}", null, ToolState.Done, "工具返回", null, null, 0, 1),
            Block.Reasoning("r", "思考内容"))
        val turn = Turn("turn", 1, null, work, 0, 1, TurnStatus.Completed, null, Usage())
        assertEquals("", replySpeech(turn))
        val done = turn.copy(blocks = work + listOf(Block.Text("a", "<think>占位", false),
            Block.Text("b", "另一段占位</think>**今天晴。**", false), Block.Text("c", "明天多云。", false),
            Block.Notice("n", "系统通知")))
        assertEquals("今天晴。\n明天多云。", replySpeech(done))
        assertEquals("", replySpeech(done.copy(status = TurnStatus.Running)))
        assertEquals("", replySpeech(turn.copy(blocks = work + Block.Text("d", "草稿", false, true))))
    }

    @Test fun codeSamplesCannotHideFollowingProseAndMalformedCardsStaySilent() {
        val prose = "标签 `<think>` 的用法。\n\n```xml\n<think>示例\n```\n\n正文。"
        assertTrue(speechPlainText(prose).endsWith("正文。"))
        assertFalse(speechPlainText(prose).contains("示例"))
        val raw = "```sugardot-visual\n{bad payload}\n```"
        assertEquals("", speechPlainText(raw))
        assertTrue(replyTextForCopy(raw).contains("bad payload"))
    }

    @Test fun readsProseAndLinkLabelsButNotCodeOrDestinations() {
        val reply = "## **结论**\n\n点击[入口](https://example.org/path)，选择 `设置`。\n\n```bash\necho private-demo\n```\n\n结束。"
        val spoken = speechPlainText(reply)
        assertTrue(spoken.contains("结论"))
        assertTrue(spoken.contains("入口"))
        assertTrue(spoken.contains("设置"))
        assertTrue(spoken.endsWith("结束。"))
        for (syntax in listOf("##", "**", "`", "https://", "private-demo", "bash")) assertFalse(spoken.contains(syntax))
    }

    @Test fun readsCanvasFallbackWithoutItsProtocol() {
        val reply = "```sugardot-visual\n{\"version\":1,\"type\":\"canvas\",\"region\":\"route-a\",\"fallback\":\"优先直连。\"}\n```"
        assertEquals("优先直连。", speechPlainText(reply))
    }

    @Test fun skipsFencedAndIndentedCodeEvenWithoutProse() {
        assertEquals("", speechPlainText("~~~~json\n{\"secret\":123}\n~~~~\n\n    hidden()"))
    }

    @Test fun chunksChineseAndKeepsSurrogatePairsTogether() {
        val reply = "你好。第二段。" + "甲🙂乙".repeat(30)
        val segments = speechChunks(reply, 9)
        assertEquals(reply, segments.joinToString(""))
        assertTrue(segments.all { it.length <= 9 && !it.first().isLowSurrogate() && !it.last().isHighSurrogate() })
        assertEquals("zh", speechLocale(reply).language)
    }
}
