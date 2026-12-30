package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.feature.conversation.canManageHistory
import org.junit.Assert.*
import org.junit.Test
import io.github.jackwener.dsh.core.engine.LinuxExtension
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class StorageManagementTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun dataDetailsSeparateToolsAndExcludeWorkspaces() = runBlocking {
        fun sample(path: String, size: Int) {
            val file = temp.root.resolve(path)
            file.parentFile.mkdirs()
            file.writeBytes(ByteArray(size))
        }
        sample("linux-v2/runtime/opt/sugar-android-2/bin/tool", 11)
        sample("linux-v2/runtime/opt/node/bin/node", 20)
        sample("shots/1/image", 7)
        sample("dsh-home/attachments/v1/file", 4)
        sample("logs/engine.log", 9)
        sample("SugarDot/用户项目/file", 45)
        assertEquals(LinuxExtension.Storage(20, 11, 11, 9), LinuxExtension.storage(temp.root))
    }

    @Test fun cacheIsCountedOnce() {
        val space = AppSpace(100L, 230L, 30L)
        assertEquals(330L, space.total)
        assertEquals(200L, space.userData)
        assertEquals(space.total, space.app + space.userData + space.cache)
    }

    @Test fun archivedAndRestoredTitlesFollowTheSelectedTab() {
        val first = SessionEntity("1", "Demo", 1, 1)
        val second = first.copy(id = "2", archived = true)
        val rows = listOf(first, second, first.copy(id = "3", title = "other"))
        assertEquals(listOf(first), historyRows(rows, false, " DEMO "))
        assertEquals(listOf(second), historyRows(rows, true, ""))
        assertEquals(listOf("1", "2"), historyRows(listOf(first, second.copy(archived = false)), false, "").map { it.id })
    }

    @Test fun selectAllOnlyIncludesIdleMatchesFromTheCurrentList() {
        val first = SessionEntity("1", "Demo", 1, 1)
        val rows = listOf(first, first.copy(id = "2", running = true), first.copy(id = "3"),
            first.copy(id = "4", archived = true), first.copy(id = "5", title = "Other"))
        val visible = historyRows(rows, false, "demo")
        assertEquals(listOf(first), availableHistory(visible, mapOf("3" to RowStatus.Approval)))
        assertTrue(availableHistory(visible, mapOf("1" to RowStatus.Running, "3" to RowStatus.Question)).isEmpty())
    }

    @Test fun onlyIdleSessionsAllowHistoryActions() {
        val row = SessionEntity("1", "Demo", 1, 1)
        assertTrue(row.canManageHistory(RowStatus.Idle))
        assertFalse(row.copy(running = true).canManageHistory(RowStatus.Idle))
        for (state in listOf(RowStatus.Running, RowStatus.Approval, RowStatus.Question)) assertFalse(row.canManageHistory(state))
    }
}
