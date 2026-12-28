package io.github.jackwener.dsh.core.mainchat

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.MainActivity
import io.github.jackwener.dsh.core.session.MainConversation
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChatRecordsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val main = MainConversation.ID
    private val notice = app.getSystemService(NotificationManager::class.java)
    private val alarm = app.getSystemService(AlarmManager::class.java)
    @Test fun notebookIsScopedDeduplicatedAndIndependentOfMemory() = runBlocking {
        val personal = RecordDraft(RecordKind.NOTE, "下次核对排版")
        ChatRecords.save(app, main, personal)
        val a = personal.copy(notebookSession = "a")
        assertTrue(ChatRecords.save(app, main, a).inserted)
        assertFalse(ChatRecords.save(app, main, a.copy(fromChat = true)).inserted)
        val b = a.copy(notebookSession = "b", fromChat = true)
        assertTrue(ChatRecords.save(app, main, b).inserted)
        assertEquals(listOf(a), ChatRecords.notebookPage(app, "a", 0).map { it.draft })
        assertEquals(listOf(b), ChatRecords.notebookPage(app, "b", 0).map { it.draft })
        assertTrue(ChatRecords.notebookPage(app, "c", 0).isEmpty())
        assertTrue(ChatRecords.prompt(app, "排版").none { personal.text in it })
    }

    private fun plan(): RecordDraft {
        val future = ZonedDateTime.now().plusHours(1).withSecond(0).withNano(0)
        return RecordDraft(RecordKind.PLAN, "test reminder, private", future.toLocalDate(), future.toLocalTime(), future.zone)
    }

    @Test fun recallQuestionNeverBecomesAPreference() = runBlocking {
        app.getSharedPreferences("dream-memory", 0).edit().putBoolean("recall", true).putBoolean("write", true).putBoolean("review", true).apply()
        val prompt = "Which demo palette do I prefer. Name only. No tools."
        listOf(prompt, "我最喜欢哪种颜色。", "我偏好什么配色", "你还记得我喜欢蓝色吗。", "Do I prefer teal.",
            "请记住我偏好哪种配色。", "Remember what I prefer.").forEach {
            assertFalse(memoryStatement(it))
        }
        assertTrue(memoryStatement("我喜欢蓝色。"))
    }

    @Test fun chatToolProtectsManualFactsAndRefreshesConfirmedFacts() = runBlocking {
        app.getSharedPreferences("dream-memory", 0).edit().putBoolean("recall", true).putBoolean("write", true).apply()
        ChatRecords.save(app, main, RecordDraft(RecordKind.MEMORY, "字体：黑体", layer = MemoryLayer.Surface))
        suspend fun put(key: String, value: String) = ChatRecords.updateFromChat(app, "a", key, value, "偏好", "通用")
        assertTrue(runCatching { put("字体", "宋体") }.isFailure)
        assertTrue(runCatching { put("配色", "我喜欢哪种颜色。") }.isFailure)
        put("配色", "水蓝色")
        val change = ChatRecords.undoable.value!!
        put("配色", "水蓝色")
        val refreshed = ChatRecords.undoable.value!!
        assertTrue(refreshed.after.single().updatedAt > change.after.single().updatedAt)
        assertFalse(ChatRecords.undo(app, change))
        assertTrue(ChatRecords.undo(app, refreshed))
        assertTrue(ChatRecords.undo(app, change))
        assertEquals("字体：黑体", ChatRecords.list(app, main).single().draft.text)
    }

    @Test fun migrationRetainsOriginalAndDoesNotReimport() = runBlocking {
        val old = java.io.File(app.noBackupFilesDir, "dream-memory/entries.json")
        old.parentFile!!.mkdirs()
        val sample = """{"version":1,"records":[{"kind":"MEMORY","id":"r","text":"旧记录","zone":"UTC","pinned":false,"done":false,"created":1,"updated":2,"folder":"通用","layer":"Temporary"}]}"""
        old.writeText(sample)
        val row = ChatRecords.list(app, main).single()
        assertEquals(MemoryLayer.Archive, row.draft.layer)
        assertEquals(2L, row.updatedAt)
        assertTrue(java.io.File(old.parentFile, "profiles-v2.json").isFile)
        assertTrue(ChatRecords.remove(app, main, row.id, row))
        assertTrue(ChatRecords.list(app, main).isEmpty())
        assertEquals(sample, old.readText())
    }

    @Test fun missingOrDisabledPreferencesDoNotGrantAccessOnUpgrade() {
        val prefs = app.getSharedPreferences("dream-memory", 0)
        ChatRecords.initializeAccess(app, fresh = false)
        assertFalse(ChatRecords.readable(app))
        assertFalse(ChatRecords.writable(app))
        for (write in listOf(false, true)) {
            prefs.edit().putBoolean("recall", false).putBoolean("write", write).apply()
            ChatRecords.initializeAccess(app, fresh = true)
            assertFalse(ChatRecords.readable(app))
            assertFalse(ChatRecords.writable(app))
        }
    }

    @Test fun legacyReadOnlyRetainsRecallButRejectsWrites() = runBlocking {
        val prefs = app.getSharedPreferences("dream-memory", 0)
        prefs.edit().putBoolean("recall", true).apply()
        ChatRecords.save(app, main, RecordDraft(RecordKind.MEMORY, "配色：浅绿色", layer = MemoryLayer.Surface))
        for (explicit in listOf(false, true)) {
            if (explicit) prefs.edit().putBoolean("write", false).apply()
            ChatRecords.initializeAccess(app, fresh = false)
            assertTrue(ChatRecords.readable(app))
            assertFalse(ChatRecords.writable(app))
            assertTrue(ChatRecords.prompt(app, "你好").any { "浅绿色" in it })
            assertTrue(runCatching {
                ChatRecords.updateFromChat(app, "a", "字体", "黑体", "偏好", "通用")
            }.exceptionOrNull() is IllegalArgumentException)
        }
        ChatRecords.setAutomatic(app, false)
        assertTrue(ChatRecords.prompt(app, "你好").isEmpty())
    }

    @Test fun enabledAndFreshInstallKeepTheirChoiceAcrossRestart() {
        ChatRecords.initializeAccess(app, fresh = true)
        assertTrue(ChatRecords.writable(app))
        ChatRecords.initializeAccess(app, fresh = false)
        assertTrue(ChatRecords.writable(app))
        ChatRecords.setAutomatic(app, false)
        ChatRecords.initializeAccess(app, fresh = true)
        assertFalse(ChatRecords.readable(app))
    }

    @Test fun oldMemoryDirectoryIsNeverTreatedAsEmptyFirstInstall() {
        java.io.File(app.noBackupFilesDir, "dream-memory").mkdirs()
        ChatRecords.initializeAccess(app, fresh = true)
        assertFalse(ChatRecords.readable(app))
        assertFalse(ChatRecords.writable(app))
    }

    @Test fun projectIsolationAndStaleUpdates() = runBlocking {
        ChatRecords.initializeAccess(app, fresh = true)
        assertTrue(ChatRecords.readable(app))
        ChatRecords.updateFromChat(app, "a", "样式", "浅绿色", "偏好", "通用")
        suspend fun put(value: String, revision: Long? = null) = ChatRecords.updateFromChat(app, "b", "样式", value, "偏好", "通用", "alpha", revision)
        put("清新简洁")
        val old = ChatRecords.list(app, main).single { it.draft.projectId == "alpha" }
        assertEquals(listOf("样式：浅绿色"), ChatRecords.prompt(app, "你好"))
        assertTrue(ChatRecords.prompt(app, "你好", "alpha").single().let { "浅绿色" !in it && "清新简洁" in it })
        assertTrue(ChatRecords.searchMemory(app, "样式", "beta").isEmpty())
        assertTrue(runCatching { put("深色") }.isFailure)
        put("深色", old.updatedAt)
        assertTrue(runCatching { put("白色", old.updatedAt) }.isFailure)
        assertTrue(runCatching { ChatRecords.save(app, main, old.draft, old.id, expected = old) }.isFailure)
        assertTrue(ChatRecords.searchMemory(app, "深色", "alpha").single().contains("updatedAt="))
        app.getSharedPreferences("dream-memory", 0).edit().putBoolean("recall", false).apply()
        assertTrue(ChatRecords.prompt(app, "你好").isEmpty())
        assertTrue(runCatching { ChatRecords.searchMemory(app, "样式", "alpha") }.isFailure)
    }

    @Test fun oldMemoryNeverEntersDreamStore() = runBlocking {
        val old = java.io.File(app.noBackupFilesDir, "main-chat/records-v1.json")
        old.parentFile!!.mkdirs()
        val sample = """{"version":1,"records":[{"kind":"MEMORY","text":"旧条目"},{"kind":"NOTE","id":"note","text":"原笔记","zone":"UTC","pinned":false,"done":false,"created":1,"updated":1}]}"""
        old.writeText(sample)
        assertEquals("原笔记", ChatRecords.list(app, main).single().draft.text)
        ChatRecords.save(app, main, RecordDraft(RecordKind.MEMORY, "新条目"))
        ChatRecords.save(app, main, RecordDraft(RecordKind.NOTE, "新笔记"))
        assertEquals(setOf("原笔记", "新笔记", "新条目"), ChatRecords.list(app, main).map { it.draft.text }.toSet())
        assertEquals(sample, old.readText())
    }

    @Test fun memoriesAndNotesRemainSeparate() = runBlocking {
        val note = ChatRecords.save(app, main, RecordDraft(RecordKind.NOTE, "中文")).record
        val memory = ChatRecords.save(app, main, RecordDraft(RecordKind.MEMORY, "中文")).record
        assertFalse(note.id == memory.id)
        ChatRecords.save(app, main, memory.draft.copy(text = "使用中文"), id = memory.id)
        assertEquals(mapOf(RecordKind.NOTE to "中文", RecordKind.MEMORY to "使用中文"),
            ChatRecords.list(app, main).associate { it.draft.kind to it.draft.text })
    }

    @Test fun persistsExactWordingAndDedups() = runBlocking {
        val draft = RecordDraft(RecordKind.NOTE, "A\nB")
        val first = ChatRecords.save(app, main, draft, original = "记个笔记：A\nB")
        val repeated = ChatRecords.save(app, main, draft, original = "记个笔记：A\nB")
        assertTrue(first.inserted)
        assertFalse(repeated.inserted)
        assertEquals(first.record.id, repeated.record.id)
        val out = ChatRecords.list(app, main).single()
        assertEquals("记个笔记：A\nB", out.original)
        assertEquals("A\nB", out.draft.text)
        assertTrue(ChatRecords.remove(app, main, out.id, expected = out))
        assertTrue(ChatRecords.list(app, main).isEmpty())
    }

    @Test fun staleUndoCannotDeleteEditedData() = runBlocking {
        val previous = ChatRecords.save(app, main, RecordDraft(RecordKind.NOTE, "before")).record
        ChatRecords.save(app, main, previous.draft.copy(text = "after"), id = previous.id)
        assertFalse(ChatRecords.remove(app, main, previous.id, expected = previous))
        assertEquals("after", ChatRecords.list(app, main).single().draft.text)
    }

    @Test fun deniesOtherSessionsOnEveryPublicCrudPath() = runBlocking {
        val draft = RecordDraft(RecordKind.NOTE, "do not export")
        val first = ChatRecords.save(app, main, draft).record
        assertTrue(runCatching { ChatRecords.list(app, "other") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { ChatRecords.save(app, "other", draft) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { ChatRecords.remove(app, "other", first.id) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(first, ChatRecords.list(app, main).single())
    }

    @Test fun blockedNotificationsKeepPlanWithoutPretendingItWasScheduled() = runBlocking {
        shadowOf(notice).setNotificationsEnabled(false)
        val saved = ChatRecords.save(app, main, plan())
        assertEquals(ReminderState.BLOCKED, saved.reminder)
        assertEquals(saved.record, ChatRecords.list(app, main).single())
        assertNull(shadowOf(alarm).peekNextScheduledAlarm())
    }

    @Test fun replacementAndCompletionCancelPreviousAlarm() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(notice).setNotificationsEnabled(true)
        val draft = plan()
        val row = ChatRecords.save(app, main, draft).record
        val later = draft.copy(time = draft.time!!.plusMinutes(15), date = draft.date!!.plusDays(1))
        val out = ChatRecords.save(app, main, later, id = row.id)
        assertTrue(out.reminder in setOf(ReminderState.SCHEDULED, ReminderState.APPROXIMATE))
        assertEquals(later.reminderAt(), shadowOf(alarm).peekNextScheduledAlarm()?.triggerAtTime)
        ChatRecords.alarm(app, row.id, draft.reminderAt())
        assertEquals(later.reminderAt(), shadowOf(alarm).peekNextScheduledAlarm()?.triggerAtTime)
        ChatRecords.save(app, main, later.copy(done = true), id = row.id)
        assertNull(shadowOf(alarm).peekNextScheduledAlarm())
    }

    @Test fun alertIsGenericLinksToExactRecordAndIsNotRepeated() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(notice).setNotificationsEnabled(true)
        val draft = plan()
        val at = draft.reminderAt()!!
        val saved = ChatRecords.save(app, main, draft).record
        ChatRecords.alarm(app, saved.id, at, now = at + 1)
        val notification = shadowOf(notice).allNotifications.single()
        val tap = shadowOf(notification.contentIntent).savedIntent
        assertEquals(saved.id, tap.getStringExtra(ChatReminder.EXTRA_RECORD))
        assertFalse(tap.hasExtra(MainActivity.EXTRA_SESSION))
        assertFalse(notification.extras.toString().contains(draft.text))
        assertNotNull(ChatRecords.list(app, main).single().deliveredAt)
        notice.cancelAll()
        ChatRecords.alarm(app, null, null, now = at + 2)
        assertTrue(shadowOf(notice).allNotifications.isEmpty())
    }
}
