package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.session.SessionTask
import io.github.jackwener.dsh.core.session.TaskPhase
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class TaskDrawerHistoryTest {
    private fun history(): TaskDrawerHistory {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("task-drawer-history", 0).edit().clear().commit()
        return TaskDrawerHistory(context)
    }

    private fun task(id: String, phase: TaskPhase, seq: Long) = SessionTask(
        SessionEntity(id, "Same title", 1L, 2L, unread = true), phase, 2L, endSequence = seq,
    )

    @Test fun currentChatNeverRedirectsEvenWithNewTurnsOrStaleUnreadFlag() {
        val history = history()
        for (phase in TaskPhase.entries) {
            for (seq in 1L..3L) {
                val tasks = listOf(task("current", phase, seq))
                assertFalse(history.hasNews(emptyList(), tasks, "current"))
                assertTrue(history.hasNews(emptyList(), tasks, "other"))
            }
        }
    }

    @Test fun otherChatStillRedirectsOncePerUnseenResult() {
        val history = history()
        val tasks = listOf(task("current", TaskPhase.Failed, 1L), task("other", TaskPhase.Complete, 2L))
        assertTrue(history.hasNews(emptyList(), tasks, "current"))
        history.markViewed(emptyList(), tasks)
        val next = listOf(task("current", TaskPhase.Failed, 3L), tasks.last())
        assertFalse(history.hasNews(emptyList(), next, "current"))
        assertTrue(history.hasNews(emptyList(), next, "other"))
    }
}
