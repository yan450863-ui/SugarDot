package io.github.jackwener.dsh.service

import android.app.ApplicationExitInfo.REASON_USER_REQUESTED
import org.junit.Assert.*
import org.junit.Test

class AccessibilityRecoveryTest {
    private val recovery = AccessibilityRecovery
    private val swipe = "stop app due to SwipeUpClean"

    @Test fun requiresLastConnectedProcessAndSwipe() {
        assertTrue(recovery.wasSwipe(84, 84, REASON_USER_REQUESTED, swipe))
        assertFalse(recovery.wasSwipe(84, 82, REASON_USER_REQUESTED, swipe))
        assertFalse(recovery.wasSwipe(0, 0, REASON_USER_REQUESTED, swipe))
        assertFalse(recovery.wasSwipe(84, 84, REASON_USER_REQUESTED, "stop app due to force stop"))
        assertFalse(recovery.wasSwipe(84, 84, REASON_USER_REQUESTED, null))
        assertFalse(recovery.wasSwipe(84, 84, 16, swipe))
    }

    @Test fun keepsOtherServicesAndSkipsAlreadyEnabled() {
        val own = "app/other.namespace.Service"
        assertEquals(own, recovery.restoredList(null, own))
        assertEquals("a/.A:b/.B:$own", recovery.restoredList(":a/.A::b/.B:", own))
        assertNull(recovery.restoredList("a/.A:$own:b/.B", own))
    }
}
