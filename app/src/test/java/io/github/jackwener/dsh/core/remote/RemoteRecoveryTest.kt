package io.github.jackwener.dsh.core.remote

import org.junit.Assert.*
import org.junit.Test

class RemoteRecoveryTest {
    private val host = RemoteHost("a", "desktop", "localhost", user = "test", kind = RemoteKind.DshNext,
        hostKey = "saved", hostKeyFingerprint = "trusted", shareApiKey = false)

    @Test fun onlyRestoreTheSelectedSuccessfulPairing() {
        assertEquals("a", restoreTarget("a", "a", listOf(host)))
        assertNull(restoreTarget(null, "a", listOf(host)))
        assertNull(restoreTarget("a", null, listOf(host)))
        assertNull(restoreTarget("a", "b", listOf(host)))
        assertNull(restoreTarget("a", "a", emptyList()))
        assertFalse(host.copy(kind = RemoteKind.Ssh).canRestoreDsh())
        assertFalse(host.copy(hostKey = null).canRestoreDsh())
        assertFalse(host.copy(hostKeyFingerprint = null).canRestoreDsh())
    }

    @Test fun reselectLivePairingAfterProjectLabelRefresh() {
        val stored = host.copy(lastProject = "project")
        assertFalse(host.matchesSelection(null, listOf(stored)))
        assertFalse(host.matchesSelection("b", listOf(stored)))
        assertTrue(host.matchesSelection("a", listOf(stored)))
        assertFalse(host.matchesSelection("a", listOf(stored.copy(host = "another"))))
        assertFalse(host.matchesSelection("a", listOf(stored.copy(user = "new-pairing"))))
        assertFalse(host.matchesSelection("a", listOf(stored.copy(hostKey = "changed"))))
        assertFalse(host.matchesSelection("a", emptyList()))
    }

    @Test fun lateAndExpectedClosuresAreIgnored() {
        assertTrue(currentLoss(3, 3, 2, true))
        assertFalse(currentLoss(2, 3, -1, true))
        assertFalse(currentLoss(3, 3, 3, true))
        assertFalse(currentLoss(3, 3, -1, false))
    }

    @Test fun onlyNetworkFailuresCanRetry() {
        for (kind in RemoteException.Kind.entries) {
            val failure = RemoteState.Failed(RemoteException(kind, "test"))
            assertEquals(kind.name, kind.name in setOf("Offline", "Dns", "Timeout", "Refused", "Unreachable", "Disconnected", "RelayNetwork"), failure.mayReconnect())
        }
    }

    @Test fun oldRetryCannotUndoDisconnect() {
        assertTrue(recoveryAllowed(1, 1, false, true, RemoteState.Idle))
        assertFalse(recoveryAllowed(1, 2, false, true, RemoteState.Idle))
        assertFalse(recoveryAllowed(2, 2, true, true, RemoteState.Idle))
        assertFalse(recoveryAllowed(1, 1, false, false, RemoteState.Idle))
    }
}
