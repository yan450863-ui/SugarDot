package io.github.jackwener.dsh.core.ecosystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JianBrowserSnapshotPolicyTest {
    @Test fun transportTimeoutKeepsGrantButExplicitPermissionFailureDropsIt() {
        for (status in listOf(null, "BUSY", "LOADING", "INTERNAL")) assertFalse(jianSnapshotDropsControl(status))
        for (status in listOf("PERMISSION", "STALE", "DISABLED")) assertTrue(jianSnapshotDropsControl(status))
    }

    @Test fun repeatedReadReusesOnlyTheExactActiveUrl() {
        assertTrue(jianCanReuseReadUrl("https://example.test/a", "https://example.test/a", 10, 9))
        assertFalse(jianCanReuseReadUrl("https://example.test/a", "https://example.test/a", 10, 10))
        assertFalse(jianCanReuseReadUrl("https://example.test/b", "https://example.test/a", 10, 9))
        assertFalse(jianCanReuseReadUrl("https://example.test/a", null, 10, 9))
    }

    @Test fun emptyTargetDiagnosticNeverInventsClickIdsOrTrustsUnknownStrings() {
        assertEquals("available", jianSnapshotTargetState(null, true))
        assertEquals("viewport_unavailable", jianSnapshotTargetState("viewport_unavailable", false))
        assertEquals("document_not_ready", jianSnapshotTargetState("document_not_ready", false))
        assertEquals("no_clickable_targets", jianSnapshotTargetState(null, false))
        assertEquals("no_clickable_targets", jianSnapshotTargetState("untrusted", false))
    }
}
