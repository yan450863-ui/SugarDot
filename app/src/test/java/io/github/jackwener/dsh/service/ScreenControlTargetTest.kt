package io.github.jackwener.dsh.service

import io.github.jackwener.dsh.core.capability.LiveCall
import io.github.jackwener.dsh.core.session.RowStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenControlTargetTest {
    @Test fun backgroundChildActionUsesTheRootSessionForStop() {
        val action = LiveCall("parent/child", "screen_tap", mainScreen = false, acts = true, engineManaged = true)
        val ongoing = mapOf("parent" to RowStatus.Running)
        assertEquals(ScreenControlTarget("parent", background = true, dangerous = false),
            screenControlTarget(listOf(action), ongoing, preferred = null))
        assertNull(screenControlTarget(listOf(action), mapOf("parent" to RowStatus.Approval), preferred = "parent"))
    }

    @Test fun readsAndCallsOutsideTheStoppableEngineDoNotClaimControl() {
        val automated = LiveCall("auto", "screen_tap", mainScreen = true, acts = true)
        val reading = LiveCall("user", "screen_read", mainScreen = true, acts = false, engineManaged = true)
        val roots = mapOf("auto" to RowStatus.Running, "user" to RowStatus.Running)
        assertNull(screenControlTarget(listOf(automated, reading), roots, preferred = null))
    }

    @Test fun backgroundActionsCannotReclaimTheIndicatorAfterTheUserTakesOver() {
        val action = LiveCall("parent/child", "screen_tap", mainScreen = false, acts = true, engineManaged = true)
        val running = mapOf("parent" to RowStatus.Running)
        assertNull(screenControlTarget(listOf(action), running, preferred = "parent", userTakeovers = setOf("parent")))
    }
}
