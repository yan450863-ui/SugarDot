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
            assertNull(memoryCandidate(it))
        }
        assertEquals(0, ChatRecords.capture(app, "test", listOf(MemoryFact(prompt, "偏好", MemoryLayer.Surface)), model = true))
        assertTrue(ChatRecords.list(app, main).isEmpty())
        assertNotNull(localMemory("我喜欢蓝色。"))
        assertNotNull(localMemory("I prefer JuniperSail for demo palettes."))
        assertNull(memoryReviewCandidate("只回复 LAN-4029-OK，不调用工具。"))
        assertNotNull(memoryReviewCandidate("这次项目有了新进度。"))
    }

    @Test fun chatToolProtectsManualFactsAndIgnoresUnchangedWrites() = runBlocking {
        app.getSharedPreferences("dream-memory", 0).edit().putBoolean("recall", true).putBoolean("write", true).apply()
        ChatRecords.save(app, main, RecordDraft(RecordKind.MEMORY, "字体：黑体", layer = MemoryLayer.Surface))
        suspend fun put(key: String, value: String) = ChatRecords.updateFromChat(app, "a", key, value, MemoryLayer.Surface, "偏好", "通用")
        assertTrue(runCatching { put("字体", "宋体") }.isFailure)
        assertTrue(runCatching { put("配色", "我喜欢哪种颜色。") }.isFailure)
        put("配色", "水蓝色")
        val change = ChatRecords.undoable.value!!
        put("配色", "水蓝色")
        assertSame(change, ChatRecords.undoable.value)
        assertTrue(ChatRecords.undo(app, change))
        assertEquals("字体：黑体", ChatRecords.list(app, main).single().draft.text)
    }

    @Test fun duplicateDreamQuotesLeaveOneDeepFactAndUndoRestoresBothOriginals() = runBlocking {
        app.getSharedPreferences("dream-memory", 0).edit().putBoolean("recall", true).putBoolean("write", true).putBoolean("review", true).apply()
        val facts = listOf("项目进度周一已完成设计", "项目进度周二已完成设计").map { localMemory(it)!! }
        assertEquals(2, ChatRecords.capture(app, "a", facts))
        val source = ChatRecords.pendingDream(app)
        assertEquals(2, ChatRecords.applyDream(app, "a", source, mapOf(0 to "已完成设计", 1 to "已完成设计")))
        val layers = ChatRecords.list(app, main).map { it.draft.layer }
        assertEquals(setOf(MemoryLayer.Deep, MemoryLayer.Archive), layers.toSet())
        assertTrue(ChatRecords.undo(app, ChatRecords.undoable.value!!))
        assertEquals(source.toSet(), ChatRecords.pendingDream(app).toSet())
    }

    @Test fun projectIsolationIncludesToolWritesScratchAndRecallCache() = runBlocking {
        app.getSharedPreferences("dream-memory", 0).edit().putBoolean("recall", true).putBoolean("write", true).apply()
        val facts = listOf(localMemory("我喜欢绿色界面")!!, localMemory("项目进度已经完成设计")!!)
        assertEquals(2, ChatRecords.capture(app, "a", facts, projectId = "alpha"))
        ChatRecords.updateFromChat(app, "a", "样式", "清新简洁", MemoryLayer.Surface, "偏好", "通用", "alpha")
        assertEquals(1, ChatRecords.pendingDream(app, "alpha").size)
        assertTrue(ChatRecords.pendingDream(app, "beta").isEmpty())
        assertTrue(ChatRecords.prompt(app, "设计", "alpha").joinToString().contains("清新简洁"))
        assertTrue(ChatRecords.prompt(app, "设计", "beta").isEmpty())
        assertTrue(ChatRecords.prompt(app, "设计").isEmpty())
        assertEquals(2, ChatRecords.capture(app, "b", facts, projectId = "beta"))
    }

    @Test fun reversePreferenceAndUndoManualDream() = runBlocking {
        app.getSharedPreferences("dream-memory", 0).edit().putBoolean("recall", true).putBoolean("write", true).apply()
        suspend fun remember(text: String) = ChatRecords.capture(app, "a", listOf(localMemory(text)!!))
        remember("我喜欢深色界面")
        assertEquals(1, remember("我不再喜欢深色界面"))
        assertEquals("我不再喜欢深色界面", ChatRecords.list(app, main).single().draft.text)
        assertTrue(ChatRecords.undo(app, ChatRecords.undoable.value!!))
        assertEquals("我喜欢深色界面", ChatRecords.list(app, main).single().draft.text)
        remember("项目进度已经完成设计")
        ChatRecords.dream(app, true)
        assertTrue(ChatRecords.pendingDream(app).isEmpty())
        assertTrue(ChatRecords.undo(app, ChatRecords.undoable.value!!))
        assertEquals(1, ChatRecords.pendingDream(app).size)
    }

    @Test fun captureThenRecallAndUndo() = runBlocking {
        val prefs = app.getSharedPreferences("dream-memory", 0)
        val facts = listOf(checkNotNull(localMemory("请记住我喜欢简洁的界面")))
        assertEquals(0, ChatRecords.capture(app, "test", facts))
        prefs.edit().putBoolean("recall", true).putBoolean("write", true).apply()
        assertEquals(0, ChatRecords.capture(app, "test", facts, model = true))
        assertEquals(1, ChatRecords.capture(app, "test", facts))
        assertEquals(0, ChatRecords.capture(app, "test", facts))
        assertTrue(ChatRecords.prompt(app, "你好").single().contains("简洁的界面"))
        assertTrue(ChatRecords.undo(app, checkNotNull(ChatRecords.notice.value)))
        assertTrue(ChatRecords.prompt(app, "你好").isEmpty())
    }

    @Test fun modelCannotChangeEditedScratchNote() = runBlocking {
        app.getSharedPreferences("dream-memory", 0).edit().putBoolean("recall", true).putBoolean("write", true).putBoolean("review", true).apply()
        val fact = checkNotNull(localMemory("项目进度已经完成设计"))
        ChatRecords.capture(app, "test", listOf(fact))
        val batch = ChatRecords.pendingDream(app)
        val row = batch.single()
        ChatRecords.save(app, main, row.draft.copy(text = "最新进度"), row.id)
        assertEquals(0, ChatRecords.applyDream(app,"test",batch,mapOf(0 to "已经完成设计")))
        assertEquals("最新进度",ChatRecords.list(app, main).single().draft.text)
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
