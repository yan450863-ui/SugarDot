package io.github.jackwener.dsh.core.mainchat

import org.junit.Assert.*
import org.junit.Test

class DreamMemoryTest {
    private fun entry(id: Int, text: String, layer: MemoryLayer, folder: String = "通用", locked: Boolean = false) =
        ChatRecord("r$id", RecordDraft(RecordKind.MEMORY, text, layer = layer, folder = folder, locked = locked), 0, id.toLong(), null)

    @Test fun defaultAndCustomThreshold() {
        assertEquals(40000, DreamBudget().trigger)
        assertEquals(1000, DreamBudget().surface)
        val b = DreamBudget(10000, 500, 60)
        val rows = (1..6).map { entry(it, "甲".repeat(992), MemoryLayer.Temporary) }
        assertEquals(0, balanceMemory(rows.dropLast(2), b).compressed)
        val result = balanceMemory(rows, b)
        assertEquals(6000, result.before)
        assertTrue(result.after < b.trigger)
        assertEquals(rows.first().draft.text, result.rows.first().original)
    }
    @Test fun earlyConsolidationDoesNotTruncateOrTouchLocks() {
        val rows = (1..6).map { entry(it, "第${it}项" + "长内容".repeat(150), MemoryLayer.Temporary, locked = it == 1) }
        val result = balanceMemory(rows, DreamBudget())
        assertEquals(5, result.compressed)
        assertEquals(rows.first(), result.rows.first())
        assertEquals(rows.map { it.draft.text }, result.rows.map { it.draft.text })
        assertTrue(result.rows.drop(1).all { it.draft.layer == MemoryLayer.Deep })
    }
    @Test fun captureAndRecall() {
        assertEquals(MemoryLayer.Surface, localMemory("请记住我偏好简洁的界面")?.layer)
        assertEquals(MemoryLayer.Temporary, localMemory("项目进度已完成设计")?.layer)
        listOf("请记住密码是abc", "我喜欢蓝色吗？", "不要记住我的偏好", "请记住验证码123456", "请记住这段引用", "请记住我的邮箱a@b.cn").forEach { assertNull(localMemory(it)) }
        val index = MemoryIndex(listOf(entry(1,"我偏好简洁的界面",MemoryLayer.Deep),entry(2,"打包工作已经完成",MemoryLayer.Temporary)))
        assertTrue(index.prompt("设计设置页面", DreamBudget()).single().contains("简洁"))
        assertTrue(index.prompt("打包了吗", DreamBudget()).single().contains("临时"))
    }
    @Test fun undoDoesNotOverwriteLaterChanges() {
        val old = entry(1,"旧颜色",MemoryLayer.Surface)
        val new = entry(1,"新颜色",MemoryLayer.Surface)
        val other = entry(2,"别的",MemoryLayer.Deep)
        val change = MemoryChange("s",listOf(old),listOf(new),"已更新")
        assertEquals(setOf(old,other), change.restore(listOf(new,other))?.toSet())
        assertNull(change.restore(listOf(new.copy(updatedAt=123))))
        assertNull(change.restore(emptyList()))
    }
    @Test fun surfaceOverflowAndLock() {
        val rows = (1..3).map { entry(it, "$it".repeat(450), MemoryLayer.Surface, locked = it == 1) }
        val b = DreamBudget(surface = 350)
        val result = balanceMemory(rows, b).rows
        assertEquals(rows.first(), result.first())
        assertEquals(MemoryLayer.Deep, result[1].draft.layer)
        assertEquals(MemoryLayer.Surface, result.last().draft.layer)
        assertTrue(result.memorySize(MemoryLayer.Surface) <= b.surface)
    }
    @Test fun directoryPriorityAndIsolation() {
        val rows = listOf(entry(1,"当前进度",MemoryLayer.Surface), entry(2,"灰色",MemoryLayer.Deep,"SugarDot"),
            entry(3,"临时内容",MemoryLayer.Temporary,"SugarDot"),
            entry(5,"其他",MemoryLayer.Deep,"其他项目"))
        val index = MemoryIndex(rows)
        assertEquals(listOf("表层\n当前进度"), index.prompt("你好", DreamBudget()))
        val notes = index.prompt("sugardot", DreamBudget())
        assertEquals(2, notes.size)
        assertTrue(notes.last().endsWith("灰色"))
        assertFalse(memoryConflict(rows[1].draft.copy(text="颜色：红"),rows.last().draft.copy(text="颜色：绿")))
    }
    @Test fun archiveOnlyAfterCompaction() {
        val rows = (1..70).map { entry(it, "甲".repeat(92), MemoryLayer.Deep, locked = it == 1) }
        val result = balanceMemory(rows, DreamBudget(10000, 500, 60))
        assertEquals(rows.first(), result.rows.first())
        assertEquals(MemoryLayer.Archive, result.rows[1].draft.layer)
        assertTrue(MemoryIndex(result.rows.drop(1).take(1)).prompt("甲甲", DreamBudget()).isEmpty())
    }
    @Test fun compactDeepBeforeArchiving() {
        val rows = (1..7).map { entry(it, "甲".repeat(992), MemoryLayer.Deep, locked = it == 1) }
        val r = balanceMemory(rows, DreamBudget(10000, 500, 60))
        assertEquals(rows.first(), r.rows.first())
        assertTrue(r.rows.all { it.draft.layer == MemoryLayer.Deep })
        assertEquals(rows.map { it.draft.text }, r.rows.map { it.original ?: it.draft.text })
        assertTrue(r.after < 6000)
    }
}
