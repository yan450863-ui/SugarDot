package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.R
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

    @Test fun cacheBreakdownKeepsRetryPackagesSeparateFromPreviews() {
        val cache = temp.newFolder("cache")
        temp.newFolder("cache", "node24-android-cache", "v24").resolve("module").writeBytes(ByteArray(12))
        temp.newFolder("cache", "linux-v2-download").resolve("pending").writeBytes(ByteArray(30))
        cache.resolve("selected-update.apk").writeBytes(ByteArray(8))
        temp.newFolder("cache", "tmp").resolve("draft").writeBytes(ByteArray(7))
        temp.newFolder("cache", "public-previews-v1").resolve("open").writeBytes(ByteArray(5))
        temp.newFolder("cache", "quick-drafts").resolve("draft").writeBytes(ByteArray(4))
        cache.resolve("sd-preview-1.tmp").writeBytes(ByteArray(9))
        val code = temp.newFolder("code_cache")
        code.resolve("compiled").writeBytes(ByteArray(6))
        val sizes = cacheBreakdown(cache, code, 5, 89)
        assertEquals(mapOf(R.string.storage_cache_engine to 12L, R.string.storage_cache_install to 38L,
            R.string.storage_cache_temp to 7L, R.string.storage_cache_images to 5L,
            R.string.storage_cache_files to 13L, R.string.storage_cache_code to 6L,
            R.string.storage_cache_other to 8L), sizes)
        assertFalse(cacheBreakdown(cache, code, 5, 0).containsKey(R.string.storage_cache_other))
    }

    @Test fun cancellationStopsInsideNestedCacheDirectory() {
        val cache = temp.newFolder("cache")
        val nested = temp.newFolder("cache", "tmp", "nested")
        repeat(10) { nested.resolve("item$it").writeText("test") }
        val code = temp.newFolder("code")
        var visits = 0
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            cacheBreakdown(cache, code, 0, null) {
                if (++visits == 5) throw java.util.concurrent.CancellationException()
            }
        }
        assertEquals(5, visits)
        assertEquals(40L, cacheBreakdown(cache, code, 0, null)[R.string.storage_cache_temp])
    }

    @Test fun archiveNeverShowsLocalActiveRemoteOrRestoredTitles() {
        val saved = SessionEntity("1", "Demo", 1, 1, archived = true)
        val rows = listOf(saved, saved.copy(id = "2", archived = false), saved.copy(id = "3", hostId = "other"))
        assertEquals(listOf(saved), archivedHistory(rows, ""))
        assertEquals(listOf(saved), archivedHistory(rows, " DEMO "))
        assertTrue(archivedHistory(rows.map { it.copy(archived = false) }, "demo").isEmpty())
    }

    @Test fun selectAllOnlyIncludesIdleArchivedMatches() {
        val first = SessionEntity("1", "Demo", 1, 1, archived = true)
        val rows = listOf(first, first.copy(id = "2", running = true), first.copy(id = "3"),
            first.copy(id = "4", archived = false), first.copy(id = "5", title = "Other"))
        val visible = archivedHistory(rows, "demo")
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
