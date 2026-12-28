package io.github.jackwener.dsh.feature.runtime

import io.github.jackwener.dsh.core.engine.ProgrammingKit.State
import io.github.jackwener.dsh.core.engine.ProgrammingKit.Version
import io.github.jackwener.dsh.core.engine.ProgrammingKit.Versions
import io.github.jackwener.dsh.R
import org.junit.Assert.*
import org.junit.Test

class ProgrammingKitCardTest {
    @Test fun installBeforeFirstKitAndUpdateForInstalledKits() {
        val empty = ProgrammingKitCardState(true, Versions())
        assertEquals(R.string.module_install, empty.action)
        assertNull(empty.remove)
        assertNull(ProgrammingKitCardState(false, Versions(v2 = State.Installed)).active)
        for (versions in listOf(Versions(v1 = State.Installed), Versions(v2 = State.Installed))) {
            assertEquals(R.string.module_update, ProgrammingKitCardState(true, versions).action)
        }
    }

    @Test fun removalDescribesActualFallback() {
        val upgraded = ProgrammingKitCardState(true, Versions(State.Installed, State.Installed))
        assertEquals(Version.V2, upgraded.remove)
        assertEquals(R.string.module_keep_previous, upgraded.removalWarning)
        val standalone = ProgrammingKitCardState(true, Versions(v2 = State.Installed))
        assertEquals(R.string.module_keep_projects, standalone.removalWarning)
    }

    @Test fun incompleteUpgradeCanBeRepairedWithoutRemovingV1() {
        val card = ProgrammingKitCardState(true, Versions(State.Installed, State.Broken))
        assertEquals(Version.V1, card.active)
        assertTrue(card.damaged)
        assertEquals(R.string.module_update, card.action)
        assertEquals(Version.V2, card.remove)
    }
}
