package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.ecosystem.JianSpace
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionQueueTest {
    private val first = QueuedMessage("a", "same", JianSpace.AI)
    private val second = QueuedMessage("b", "same")
    private val flow = MutableStateFlow(SessionLive("s", queue = listOf(first, second)))

    @Test fun sendNowDuringIdleHandsPriorityToTheSingleAutomaticSender() {
        assertNull(flow.takeQueued(second.id, sendNow = true))
        assertEquals(second, flow.takeNextWhenIdle())
        assertEquals(listOf(first), flow.value.queue)
    }

    @Test fun deletingTheHeadStillLetsTheNextMessageRun() {
        assertEquals(first, flow.takeQueued(first.id, sendNow = false))
        assertEquals(second, flow.takeNextWhenIdle())
        assertNull(flow.takeNextWhenIdle())
    }

    @Test fun sendNowWhileRunningTakesTheMessageOnlyOnce() {
        flow.value = flow.value.copy(running = true)
        assertEquals(first, flow.takeQueued(first.id, sendNow = true))
        assertNull(flow.takeQueued(first.id, sendNow = true))
        assertEquals(listOf(second), flow.value.queue)
    }

    @Test fun duplicateTapAfterAutomaticDispatchIsIgnored() {
        assertEquals(first, flow.takeNextWhenIdle())
        assertNull(flow.takeQueued(first.id, sendNow = true))
        assertNull(flow.takeQueued(first.id, sendNow = false))
        assertEquals(listOf(second), flow.value.queue)
    }

    @Test fun refusalAfterStopDoesNotDispatchTheRestoredDraft() {
        flow.value = SessionLive("s", running = true).withSteer(SteerMessage("c", "draft")).idle()
        assertFalse(flow.retryRefusedSteer("c"))
        assertEquals("draft", flow.value.restoredDraft)
    }

    @Test fun refusalBeforeFinishQueuesOnceAndAfterFinishRetriesOnce() {
        flow.value = flow.value.copy(running = true).withSteer(SteerMessage("c", "draft"))
        assertFalse(flow.retryRefusedSteer("c"))
        assertFalse(flow.retryRefusedSteer("c"))
        flow.value = flow.value.copy(running = false).withSteer(SteerMessage("d", "next"))
        assertTrue(flow.retryRefusedSteer("d"))
        assertFalse(flow.retryRefusedSteer("d"))
        assertEquals("c", flow.takeNextWhenIdle()?.id)
        assertEquals(listOf(first, second), flow.value.queue)
    }

    @Test fun newRunBlocksStaleFinishButAllowsManualSelectionById() {
        flow.value = flow.value.copy(running = true)
        assertNull(flow.takeNextWhenIdle())
        assertEquals(second, flow.takeQueued(second.id, sendNow = true))
        assertNull(flow.takeQueued(second.id, sendNow = true))
        assertEquals(listOf(first), flow.value.queue)
    }

    @Test fun stopRestoresTheQueueAndLateSendDoesNotRemainQueued() {
        flow.value = SessionLive("s", running = true)
        assertTrue(flow.enqueueWhileRunning(first))
        flow.value = flow.value.idle()
        assertFalse(flow.enqueueWhileRunning(second))
        assertNull(flow.takeQueued(first.id, sendNow = true))
        assertEquals(first.text, flow.value.restoredDraft)
        assertTrue(flow.value.queue.isEmpty())
    }
}
