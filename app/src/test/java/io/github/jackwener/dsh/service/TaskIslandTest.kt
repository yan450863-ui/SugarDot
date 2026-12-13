package io.github.jackwener.dsh.service

import io.github.jackwener.dsh.core.capability.ScreenRoute
import org.junit.Assert.assertEquals
import org.junit.Test

class TaskIslandTest {
    @Test fun waitingLabelsDoNotExposeTheConversation() {
        val labels = CapsuleStatus.Need.entries.map { need ->
            CapsuleStatus.NeedsYou(need, "private question").islandLabel { error("unexpected tool") }
        }
        assertEquals(setOf("糖点 · 请接手操作", "糖点 · 等待回复", "糖点 · 等待授权", "糖点 · 等待确认"), labels.toSet())
    }

    @Test fun thinkingAndOutcomesStayDistinct() {
        val thinking = CapsuleStatus.Working(null, ScreenRoute.Unknown)
        assertEquals("糖点 · 思考中", thinking.islandLabel { error("unexpected tool") })
        assertEquals(setOf("糖点 · 已完成", "糖点 · 已停止", "糖点 · 任务失败"),
            CapsuleStatus.End.entries.map { CapsuleStatus.Ended(it).islandLabel { error("unexpected tool") } }.toSet())
    }
}
