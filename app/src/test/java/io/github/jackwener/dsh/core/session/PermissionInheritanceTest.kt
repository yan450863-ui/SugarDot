package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset.Ask
import io.github.jackwener.dsh.core.model.PermissionPreset.Full
import io.github.jackwener.dsh.core.model.PermissionPreset.ReadOnly
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionInheritanceTest {
    @Test fun followsLiveDefaultOnlyWithoutOverride() {
        assertEquals(Ask, effectivePermission(null, Ask))
        assertEquals(Full, effectivePermission(null, Full))
        assertEquals(ReadOnly, effectivePermission(null, ReadOnly))
        assertEquals(ReadOnly, effectivePermission(ReadOnly, Full))
        assertEquals(Full, effectivePermission(Full, ReadOnly))
    }

    @Test fun firstMessageDoesNotTurnInheritedDefaultIntoOverride() {
        assertNull(persistedPermission(null, Full, inherits = true))
        assertEquals(ReadOnly.id, persistedPermission(ReadOnly, ReadOnly, inherits = true))
        assertEquals(Full.id, persistedPermission(null, Full, inherits = false))
    }

    @Test fun remoteAutomationAndChildAreNotLiveFollowers() {
        assertTrue(usesLocalPermissionDefault("chat", null))
        assertFalse(usesLocalPermissionDefault("chat", "desktop"))
        assertFalse(usesLocalPermissionDefault("auto_12_chat", null))
        assertFalse(usesLocalPermissionDefault("chat/child", null))
    }
}
