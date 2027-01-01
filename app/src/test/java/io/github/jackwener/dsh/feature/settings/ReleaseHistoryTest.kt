package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.core.update.Offer
import io.github.jackwener.dsh.core.update.UpdateManifest
import io.github.jackwener.dsh.core.update.fetchAppManifest
import io.github.jackwener.dsh.feature.update.releaseItems
import io.github.jackwener.dsh.feature.update.releaseVersions
import kotlinx.coroutines.runBlocking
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

    @Test fun newAndSkippedReleasesNeedNoBundledEntries() = runBlocking {
        val apk = "DSH-Android-Linux-5.0.0-standalone-arm64-v8a-release.apk"
        val repo = UpdateManifest.GITHUB_SOURCE.substringBefore("/releases/")
        val manifest = fetchAppManifest(minimumCode = 174) { url, _ ->
            assertEquals(UpdateManifest.GITHUB_SOURCE, url)
            """{"format":1,"packageName":"${UpdateManifest.SUGARDOT_PACKAGE}","versionCode":177,
                "versionName":"5.0.0","minSdk":29,"signerSha256":"${"b".repeat(64)}",
                "apk":{"name":"$apk","size":5678,"sha256":"${"a".repeat(64)}",
                    "urls":["$repo/releases/download/v5.0.0/$apk"]},
                "notes":{"zh":"**新功能**\n说明\n\n## 修复\n补丁说明"},
                "earlierChanges":[{"versionCode":175,"versionName":"4.9.0","notes":{"zh":"补丁"}},
                    {"versionCode":176,"versionName":"4.10.0","notes":{"zh":"跳过的版本"}}]}"""
        }
        assertEquals(Offer.Offer, Offer.of(manifest, installedCode = 174, sdk = 34, skippedCode = null))
        val online = manifest.changesSince(0, "zh").toMap()
        assertEquals(listOf("5.0.0", "4.10.0", "4.9.0", "4.2.1"),
            releaseVersions(manifest.versionName, online.keys, setOf("4.2.1")))
        assertEquals("跳过的版本", online["4.10.0"])
        assertEquals(listOf("新功能" to "说明", "修复" to "补丁说明"),
            releaseItems(online.getValue(manifest.versionName)))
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
