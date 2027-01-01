package io.github.jackwener.dsh.core.privacy

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class PrivacyStatisticsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun aggregatesCurrentShardsByProviderAndDestinationAcrossReads() {
        val directory = directory()
        val epoch = generation(directory)
        writeShard(directory, epoch, 1, row(checked = 1, masked = 1, values = 3), row(provider = "openai", disabled = 1))
        writeShard(directory, epoch, 2, row(checked = 1, unchanged = 1, failed = 2), row(kind = "search", checked = 1, masked = 1, values = 2))

        val expected = listOf(
            PrivacyStatsRow(PrivacyStatsKey(PrivacyDestination.Model, "magpie"), 2, 1, 3, 1, 0, 2),
            PrivacyStatsRow(PrivacyStatsKey(PrivacyDestination.Model, "openai"), 0, 0, 0, 0, 1, 0),
            PrivacyStatsRow(PrivacyStatsKey(PrivacyDestination.Search, "magpie"), 1, 1, 2, 0, 0, 0),
        )
        assertEquals(expected, PrivacyStatistics.read(context))
        assertEquals(directory, directory())
        assertEquals(epoch, generation(directory))
        assertEquals(expected, PrivacyStatistics.read(context))
    }

    @Test
    fun resetChangesGenerationAndIgnoresLateWritesToOldGeneration() {
        val directory = directory()
        val old = generation(directory)
        assertTrue(old.matches(Regex("[a-f0-9]{32}")))
        val oldShard = writeShard(directory, old, 1, row(disabled = 2))
        PrivacyStatistics.clear(context)
        val current = generation(directory)
        assertNotEquals(old, current)
        assertFalse(oldShard.exists())

        writeShard(directory, old, 2, row(disabled = 99))
        assertTrue(PrivacyStatistics.read(context).isEmpty())
        writeShard(directory, current, 3, row(disabled = 1))
        assertEquals(1L, PrivacyStatistics.read(context).single().disabled)
    }

    @Test
    fun combinesNativeDeepSeekRoutesWithoutCombiningPresetOrSearch() {
        val directory = directory()
        val epoch = generation(directory)
        writeShard(directory, epoch, 1,
            row(provider = "deepseek-official", checked = 1, unchanged = 1),
            row(provider = "deepseek-account", checked = 1, masked = 1, values = 2),
            row(provider = "x-deepseek", disabled = 1),
            row(kind = "search", provider = "deepseek", disabled = 2),
        )
        assertEquals(listOf(
            PrivacyStatsRow(PrivacyStatsKey(PrivacyDestination.Model, "deepseek-native"), 2, 1, 2, 1, 0, 0),
            PrivacyStatsRow(PrivacyStatsKey(PrivacyDestination.Model, "x-deepseek"), 0, 0, 0, 0, 1, 0),
            PrivacyStatsRow(PrivacyStatsKey(PrivacyDestination.Search, "deepseek"), 0, 0, 0, 0, 2, 0),
        ), PrivacyStatistics.read(context))
    }

    @Test
    fun ignoresMalformedShardsAndDoesNotCoerceCounterValues() {
        val directory = directory()
        val epoch = generation(directory)
        val shard = writeShard(directory, epoch, 1, row(checked = 1, unchanged = 1))
        shard.writeText("{\"rows\":")
        writeShard(directory, epoch, 2, row(kind = "url", disabled = 1), row(provider = "https://example.test", disabled = 1),
            row(disabled = 1).put("checked", "0"), row(failed = -1), row(checked = 2))
        writeShard(directory, epoch, 3, row(disabled = 9), row(disabled = 9))
        writeShard(directory, epoch, 4, row(failed = 1))

        assertEquals(PrivacyStatsRow(PrivacyStatsKey(PrivacyDestination.Model, "magpie"), 0, 0, 0, 0, 0, 1),
            PrivacyStatistics.read(context).single())
    }

    @Test
    fun mergesMeasuredRequestsWithoutCountingLegacyOrInvalidSamples() {
        val directory = directory()
        val epoch = generation(directory)
        fun sample() = row(checked = 1, masked = 1, values = 3).put("measured", 1).put("micros", 1420)
            .put("tokens", 3).put("reused", 2).put("lookups", 2).put("hits", 1).put("scans", 1)
        writeShard(directory, epoch, 1, sample())
        writeShard(directory, epoch, 2, sample().put("fallbacks", 1))
        writeShard(directory, epoch, 3, row(checked = 1, unchanged = 1))
        writeShard(directory, epoch, 4, sample().put("hits", 3))
        writeShard(directory, epoch, 5, sample().put("micros", Long.MAX_VALUE))
        assertEquals(PrivacyStatsRow(PrivacyStatsKey(PrivacyDestination.Model, "magpie"),
            5, 4, 12, 1, 0, 0, 2, 2840, 6, 4, 4, 2, 2, 1), PrivacyStatistics.read(context).single())
    }

    private fun directory() = File(PrivacyStatistics.environment(context).getValue("DSH_PRIVACY_STATS_DIR"))

    private fun generation(directory: File) = File(directory, "epoch").readText()

    private fun writeShard(directory: File, epoch: String, id: Int, vararg rows: JSONObject): File =
        File(directory, "counts-$epoch-${id.toString(16).padStart(32, '0')}.json").apply {
            writeText(JSONObject().put("version", 1).put("epoch", epoch).put("rows", JSONArray(rows.toList())).toString())
        }

    private fun row(
        kind: String = "model", provider: String = "magpie", checked: Int = 0, masked: Int = 0,
        values: Int = 0, unchanged: Int = 0, disabled: Int = 0, failed: Int = 0,
    ): JSONObject = JSONObject().put("kind", kind).put("providerId", provider).put("checked", checked)
        .put("maskedRequests", masked).put("maskedValues", values).put("unchanged", unchanged)
        .put("disabled", disabled).put("failed", failed)
}
