package io.github.jackwener.dsh.core.session

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.data.DshDatabase
import io.github.jackwener.dsh.core.data.EventEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Suppress("DEPRECATION") @SQLiteMode(SQLiteMode.Mode.LEGACY)
class SessionStatesTest {
    private val idle = SessionLive("id", exists = true)

    @Test fun onlyPersistedIdleHistoryCanBeReleased() {
        assertTrue(idle.canReloadHistory())
        listOf(idle.copy(exists = false), idle.copy(running = true), idle.copy(startingEngine = true),
            idle.copy(waitingForUnlock = true), idle.copy(waitingForNetwork = true),
            idle.copy(queue = listOf(QueuedMessage("q", "next"))), idle.copy(steers = listOf(SteerMessage("s", "now"))),
            idle.copy(restoredDraft = "unsent"), idle.withPending(PendingPermission("p", "id", "tool", null, "permission"))
        ).forEach { assertFalse(it.canReloadHistory()) }
    }

    @Test fun readerKeepsItsFlowAndLateChangesCannotReplaceAReopenedSession() {
        val states = SessionStates { false }
        val first = MutableStateFlow(idle)
        states["id"] = first
        first.value = idle.copy(running = true)
        states.refresh(first)
        assertSame(first, states.values.single())
        first.value = idle
        states.refresh(first)
        assertSame(first, states["id"])
        states.remove("id")
        assertNull(states["id"])
        val reopened = MutableStateFlow(idle)
        states["id"] = reopened
        states.refresh(first)
        assertSame(reopened, states["id"])
    }

    @Test fun historyReloadKeepsLocalEventsAndOriginalOrder() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, DshDatabase::class.java).build()
        try {
            val dao = db.sessions()
            dao.insertEvents(listOf(
                EventEntity("id", 2, "assistant/message", """{"text":"回复"}""", 20),
                EventEntity("other", 1, "turn/start", "{}", 5),
                EventEntity("id", -1, "app/notice", """{"text":"本地"}""", 20),
                EventEntity("id", 1, "user/message", """{"text":"提问"}""", 10)))
            val events = dao.readHistory("id")
            assertEquals(listOf(1L, -1L, 2L), events.map { it.seq })
            assertEquals(listOf("提问", "本地", "回复"), events.map { it.data.s("text") })
            assertEquals(events, dao.readHistory("id"))
            assertTrue(dao.readHistory("missing").isEmpty())
        } finally {
            db.close()
        }
    }
}
