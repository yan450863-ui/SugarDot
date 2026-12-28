package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.data.SessionEntity
import org.junit.Assert.assertThrows
import org.junit.Test

class SessionMoveTest {
    private val row = SessionEntity("chat", "保留历史", 1L, 2L)
    private val idle = SessionLive(row.id, exists = true)

    @Test fun idleLocalChatDoesNotNeedToBeOpenedToMove() {
        requireMovableSession(row, null)
        requireMovableSession(row, idle.copy(restoredDraft = "保留草稿"))
    }

    @Test fun refusesMissingRemoteChildAutomationAndRunningRows() {
        listOf(null, row.copy(hostId = "host"), row.copy(parentId = "parent"), row.copy(id = "root/child"),
            row.copy(ruleId = 3L), row.copy(id = "auto_3_run"), row.copy(running = true)).forEach { candidate ->
            assertThrows(IllegalStateException::class.java) { requireMovableSession(candidate, null) }
        }
    }

    @Test fun liveActivityBlocksMoveEvenIfDatabaseStillReportsIdle() {
        listOf(idle.copy(hostId = "host"), idle.copy(running = true), idle.copy(startingEngine = true),
            idle.copy(waitingForNetwork = true), idle.copy(waitingForUnlock = true),
            idle.copy(queue = listOf(QueuedMessage("q", "排队"))), idle.copy(steers = listOf(SteerMessage("s", "补充"))),
            idle.withPending(PendingPermission("p", row.id, "tool", null, "文件"))).forEach { live ->
            assertThrows(IllegalStateException::class.java) { requireMovableSession(row, live) }
        }
    }
}
