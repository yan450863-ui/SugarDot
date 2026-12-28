package io.github.jackwener.dsh.core.mainchat

import org.junit.Assert.*
import org.junit.Test

class DreamMemoryTest {
    private fun entry(id: Int, text: String, layer: MemoryLayer, folder: String = "通用", locked: Boolean = false) =
        ChatRecord("r$id", RecordDraft(RecordKind.MEMORY, text, layer = layer, folder = folder, locked = locked), 0, id.toLong(), null)

    @Test fun undoDoesNotOverwriteLaterChanges() {
        val old = entry(1,"旧颜色",MemoryLayer.Surface)
        val new = entry(1,"新颜色",MemoryLayer.Surface)
        val other = entry(2,"别的",MemoryLayer.Deep)
        val change = MemoryChange("s",listOf(old),listOf(new),"已更新")
        assertEquals(setOf(old,other), change.restore(listOf(new,other))?.toSet())
        assertNull(change.restore(listOf(new.copy(updatedAt=123))))
        assertNull(change.restore(emptyList()))
    }
    @Test fun wholeRecordsAndUnicodeBudget() {
        val exact = entry(1, "🌱".repeat(1000), MemoryLayer.Deep, locked = true)
        val extra = entry(2, "完整条目", MemoryLayer.Deep)
        assertEquals(listOf(exact.draft.text), MemoryIndex(listOf(extra, exact)).prompt(3))
        val huge = exact.copy(draft = exact.draft.copy(text = exact.draft.text + "末尾"))
        assertEquals(listOf("完整条目"), MemoryIndex(listOf(extra, huge, extra)).prompt(3))
        val project = (1..8).map { i -> extra.copy(id = "p$i", draft = extra.draft.copy(
            projectId = "p", text = "$i" + "字".repeat(280) + "结束")) }
        val profile = MemoryIndex(project + extra, "p").prompt().single()
        assertTrue(profile.length <= 1000 && profile.endsWith("结束") && !profile.contains("完整条目"))
        assertEquals(3, profile.lines().count { it.endsWith("结束") })
    }

    @Test fun expiryIsEvaluatedOnEachRead() {
        val day = 86_400_000L
        for ((category, days) in mapOf("偏好" to 90, "兴趣" to 90, "任务" to 30, "近期关注" to 30)) {
            val row = ChatRecord("r", RecordDraft(RecordKind.MEMORY, "摄影", category = category), 1, 500, null)
            val index = MemoryIndex(listOf(row))
            assertEquals(listOf("摄影"), index.prompt(499 + days * day))
            assertTrue(index.prompt(500 + days * day).isEmpty())
            assertTrue(index.search("摄影", 0, 500 + days * day).single().contains("已过期"))
            assertFalse(row.copy(draft = row.draft.copy(locked = true)).memoryExpired(365 * day))
            assertFalse(row.copy(draft = row.draft.copy(projectId = "project")).memoryExpired(365 * day))
        }
    }

    @Test fun excludesPrivateAndOneOffRequests() {
        listOf("记住我喜欢绿色，仅此次", "I prefer tea, do not save", "请记住密码是abc", "我喜欢蓝色吗？",
            "不要记住我的偏好", "请记住验证码123456", "请记住这段引用").forEach { assertFalse(memoryStatement(it)) }
    }
}
