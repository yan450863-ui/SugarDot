package io.github.jackwener.dsh.feature.runtime

import io.github.jackwener.dsh.core.engine.ProgrammingKit.State
import io.github.jackwener.dsh.core.engine.ProgrammingKit.Version
import io.github.jackwener.dsh.core.engine.ProgrammingKit.Versions
import org.junit.Assert.*
import org.junit.Test

class ProgrammingKitCardTest {
    @Test fun onePickerOffersBothArchivesOnlyAfterLinuxIsReady() {
        val unavailable = ProgrammingKitCardState(false, Versions())
        assertNull(unavailable.importLabel)
        assertNull(unavailable.remove)
        val empty = ProgrammingKitCardState(true, Versions())
        assertNotNull(empty.importLabel)
        assertTrue(empty.detail.contains("SugarDot-Android-Java-1.zip"))
        assertTrue(empty.detail.contains("SugarDot-Android-2.zip"))
        assertNull(empty.remove)
    }

    @Test fun upgradeIsOptionalAndRemovalDescribesTheActualFallback() {
        val current = ProgrammingKitCardState(true, Versions(v1 = State.Installed))
        assertEquals("升级至 V2", current.importLabel)
        assertEquals(Version.V1, current.remove)
        val upgraded = ProgrammingKitCardState(true, Versions(State.Installed, State.Installed))
        assertNull(upgraded.importLabel)
        assertEquals(Version.V2, upgraded.remove)
        assertTrue(upgraded.removalWarning.contains("继续使用 V1"))
        val standalone = ProgrammingKitCardState(true, Versions(v2 = State.Installed))
        assertEquals(Version.V2, standalone.remove)
        assertFalse(standalone.removalWarning.contains("继续使用 V1"))
    }

    @Test fun incompleteUpgradeOnlyOffersToRemoveV2() {
        val card = ProgrammingKitCardState(true, Versions(State.Installed, State.Broken))
        assertTrue(card.status.contains("V1 使用中"))
        assertTrue(card.detail.contains("V2 文件不完整"))
        assertNull(card.importLabel)
        assertEquals(Version.V2, card.remove)
    }
}
