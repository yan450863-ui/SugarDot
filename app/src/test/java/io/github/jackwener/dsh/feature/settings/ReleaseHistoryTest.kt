package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ReleaseHistoryTest {
    @Test fun currentBuildHasExactlyOneEntryAtTheTop() {
        val versions = releaseNotes.map { it.version }
        assertEquals(BuildConfig.VERSION_NAME, versions.first())
        assertEquals(versions.distinct(), versions)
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
