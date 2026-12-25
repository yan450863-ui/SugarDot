package io.github.jackwener.dsh.core.mainchat

import org.junit.Assert.*
import org.junit.Test

class DreamMemoryTest {
    private fun entry(id: Int, text: String, layer: MemoryLayer, folder: String = "通用", locked: Boolean = false) =
        ChatRecord("r$id", RecordDraft(RecordKind.MEMORY, text, layer = layer, folder = folder, locked = locked), 0, id.toLong(), null)

    @Test fun surfaceProtectsLockedFactsAndRejectsSingleTurn() {
        val locked=entry(1,"我喜欢绿色",MemoryLayer.Surface,locked=true)
        val latest=entry(2,"新".repeat(240),MemoryLayer.Surface)
        assertEquals(listOf("表层\n我喜欢绿色"),MemoryIndex(listOf(latest,locked)).prompt("你好",DreamBudget(surface=250)))
        assertNull(localMemory("记住我喜欢绿色，仅此次"))
        assertNull(memoryReviewCandidate("I prefer tea, do not save"))
    }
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
    @Test fun oneOffRequestsStayOutOfMemory() {
        listOf("我喜欢简短回答，但只限本次", "请记住只限今天用英语", "我偏好详细解释，这次就好", "I prefer short answers just for this chat").forEach {
            assertFalse(it, memoryStatement(it))
            assertNull(localMemory(it))
            assertNull(memoryReviewCandidate(it))
        }
        assertEquals(MemoryLayer.Surface, localMemory("以后请默认使用中文回答")?.layer)
    }
    @Test fun suppressNoiseWithoutLosingSpecificRecall() {
        val index = MemoryIndex(listOf(entry(1,"我们已经完成打包",MemoryLayer.Deep)))
        assertTrue(index.prompt("我们已经吃饭了",DreamBudget()).isEmpty())
        assertTrue(index.prompt("打包了吗",DreamBudget()).single().contains("打包"))
    }
    @Test fun doNotEchoSurfaceFactsTwice() {
        val index = MemoryIndex(listOf(entry(1,"我喜欢蓝色",MemoryLayer.Surface),entry(2,"我喜欢蓝色",MemoryLayer.Deep),entry(3,"我喜欢蓝色",MemoryLayer.Surface)))
        assertEquals(listOf("表层\n我喜欢蓝色"),index.prompt("蓝色",DreamBudget()))
    }
    @Test fun staleAutoNotesNeedSpecificEvidenceEvenOnCachedIndex() {
        val now = 1_800_000_000_000L
        val item = entry(1,"打包已完成",MemoryLayer.Temporary)
        val row = item.copy(updatedAt=now, draft=item.draft.copy(fromChat=true))
        val index = MemoryIndex(listOf(row))
        val later = now + 31 * 86_400_000L
        assertEquals(1,index.prompt("打包了吗",DreamBudget(),now).size)
        assertTrue(index.prompt("打包了吗",DreamBudget(),later).isEmpty())
        assertEquals(1,index.prompt("打包",DreamBudget(),later).size)
        assertEquals(1,MemoryIndex(listOf(row.copy(draft=row.draft.copy(locked=true)))).prompt("打包了吗",DreamBudget(),later).size)
    }
    @Test fun specificMatchOutranksRecentWeakHit() {
        val old = entry(1,"蓝色按钮",MemoryLayer.Deep)
        val recent = entry(2,"蓝色背景",MemoryLayer.Deep)
        assertTrue(MemoryIndex(listOf(old,recent)).prompt("蓝色按钮",DreamBudget()).first().contains("按钮"))
    }
    @Test fun correctionsAreNarrowAndScoped() {
        assertTrue(preferenceReversal("以后请默认使用中文回答", "默认用英文回复"))
        assertFalse(preferenceReversal("默认用英文回复", "默认用英语回复"))
        assertFalse(preferenceReversal("默认用中文回答", "默认用英文回复邮件"))
        assertEquals("偏好", localMemory("我现在不喜欢咖啡")?.category)
        assertTrue(preferenceReversal("我喜欢咖啡", "我现在不喜欢咖啡"))
        assertNull(localMemory("我喜欢中文，只在当前对话使用"))
        val a = entry(1,"色彩：蓝",MemoryLayer.Deep).draft.copy(projectId="a")
        assertFalse(memoryConflict(a,a.copy(projectId="b",text="色彩：红")))
        assertTrue(memoryConflict(a,a.copy(text="色彩：红")))
    }
}