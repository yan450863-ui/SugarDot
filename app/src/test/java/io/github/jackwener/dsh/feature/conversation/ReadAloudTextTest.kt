package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudTextTest {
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
        assertEquals("优先直连。", speechPlainText(replyTextForCopy(reply)))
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
