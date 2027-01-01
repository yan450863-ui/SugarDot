package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.feature.update.releaseItems
import io.github.jackwener.dsh.feature.update.releaseVersions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ReleaseHistoryTest {
    @Test fun currentBuildHasExactlyOneEntryAtTheTop() {
        val bundled = releaseNotes.map { it.version }
        assertEquals(bundled.distinct(), bundled)
        val versions = releaseVersions(BuildConfig.VERSION_NAME, emptySet(), bundled.toSet())
        assertEquals(BuildConfig.VERSION_NAME, versions.first())
        assertEquals(versions.distinct(), versions)
    }

    @Test fun onlineGapsDoNotJumpAheadOfTheNewestRelease() {
        val bundled = setOf("4.2.1", "4.2.0", "4.1.11", "4.0.11", "4.0.9")
        val online = setOf("4.2.1", "4.0.10", "4.0.11")
        assertEquals(listOf("4.2.1", "4.2.0", "4.1.11", "4.0.11", "4.0.10", "4.0.9"),
            releaseVersions("4.2.1", online, bundled))
    }

    @Test fun newAndSkippedReleasesNeedNoBundledEntries() {
        assertEquals(listOf("5.0.0", "4.10.0", "4.9.0", "4.2.1"),
            releaseVersions("5.0.0", setOf("5.0.0", "4.9.0", "4.10.0"), setOf("4.2.1")))
        assertEquals(listOf("新功能" to "说明", "修复" to "补丁说明"),
            releaseItems("**新功能**\n说明\n\n## 修复\n补丁说明"))
    }

    @Test fun recentReleasesHaveTheirOwnNotesInDescendingOrder() {
        val versions = (15 downTo 10).map { "3.1.$it" }
        val recent = releaseNotes.filter { it.version in versions }
        assertEquals(versions, recent.map { it.version })
        assertEquals(recent.size, recent.map { it.note }.distinct().size)
        val dates = recent.map { LocalDate.parse(requireNotNull(it.date)) }
        assertTrue(dates.zipWithNext().all { (a, b) -> a >= b })
    }
}
