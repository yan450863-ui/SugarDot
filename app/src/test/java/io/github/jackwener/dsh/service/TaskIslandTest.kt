package io.github.jackwener.dsh.service

import io.github.jackwener.dsh.core.capability.ScreenRoute
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.session.LoggedEvent
import io.github.jackwener.dsh.core.session.SessionLive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class TaskIslandTest {
    @Test fun waitingLabelsDoNotExposeTheConversation() {
        val labels = CapsuleStatus.Need.entries.map { need ->
            CapsuleStatus.NeedsYou(need, "private question").islandLabel()
        }
        assertEquals(setOf(R.string.float_takeover, R.string.float_question, R.string.float_access, R.string.float_approval), labels.toSet())
    }

    @Test fun thinkingAndOutcomesStayDistinct() {
        val thinking = CapsuleStatus.Working(null, ScreenRoute.Unknown)
        assertEquals(R.string.float_think, thinking.islandLabel())
        assertEquals(setOf(R.string.float_done, R.string.float_stop, R.string.float_fail),
            CapsuleStatus.End.entries.map { CapsuleStatus.Ended(it).islandLabel() }.toSet())
    }

    @Test fun onlyOneCollapsedEntry() {
        assertEquals(FloatingEntry.Ball, floatingEntry(true, false, Settings().taskIsland, R.string.float_idle))
        assertEquals(null, floatingEntry(true, false, true, R.string.float_idle))
        for (label in listOf(R.string.float_execute, R.string.float_approval, R.string.sidebar_paused, R.string.float_done)) {
            assertEquals(FloatingEntry.Island, floatingEntry(true, false, true, label))
            assertEquals(FloatingEntry.Ball, floatingEntry(true, false, false, label))
        }
        for (island in listOf(true, false)) {
            assertEquals(null, floatingEntry(true, true, island, R.string.float_execute))
            assertEquals(null, floatingEntry(false, false, island, R.string.float_execute))
        }
    }

    @Test fun reopeningAnOldConversationDoesNotReplayItsResult() {
        val start = LoggedEvent(1, "turn/start", 1, buildJsonObject { put("turn", 1) })
        val end = LoggedEvent(2, "turn/end", 2, buildJsonObject { put("turn", 1); put("reason", buildJsonObject { put("kind", "completed") }) })
        val live = SessionLive("one", events = listOf(start, end))
        assertEquals(R.string.float_idle, live.floatLabel(ScreenRoute.Unknown))
        assertEquals(R.string.float_done, live.copy(events = listOf(start, end.copy(time = System.currentTimeMillis()))).floatLabel(ScreenRoute.Unknown))
    }

    @Test fun resumeRequiresConfirmedPause() {
        val stopped = LoggedEvent(1, "app/stopped", 1, buildJsonObject { put("paused", true) })
        val live = SessionLive("one", events = listOf(stopped))
        assertEquals(FloatAction.Pause, live.copy(running = true).floatAction(null))
        assertEquals(FloatAction.Resume, live.floatAction(null))
        assertEquals(null, live.copy(events = listOf(stopped.copy(data = buildJsonObject {}))).floatAction(null))
        assertEquals(null, live.copy(hostId = "remote").floatAction(null))
    }
}
