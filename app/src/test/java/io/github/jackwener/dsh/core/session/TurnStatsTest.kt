package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #58: cache hit rate next to token usage, and the todo dock folding away once the list is done. */
class TurnStatsTest {
    @Test fun cacheHitRateIsCacheReadOverTheWholePrompt() {
        // dsh's counts are disjoint: input = uncached + cacheRead + cacheWrite.
        assertEquals(0.75, Usage(uncached = 200, cacheRead = 750, cacheWrite = 50, output = 10).cacheHitRate!!, 1e-9)
        assertEquals(0.8, cacheHitRate(cacheRead = 800, input = 1000)!!, 1e-9)
    }

    @Test fun noCacheDataMeansNoRate() {
        assertNull(Usage(uncached = 1000, output = 10).cacheHitRate)
        assertNull(Usage().cacheHitRate)
        assertNull(cacheHitRate(cacheRead = 0, input = 1000))
        assertNull(cacheHitRate(cacheRead = 5, input = 0))
    }

    @Test fun aCacheWriteWithoutAReadCounterDoesNotProveZeroHits() {
        assertNull(Usage(uncached = 100, cacheWrite = 900).cacheHitRate)
    }

    @Test fun usageFromEngineJsonCarriesTheRate() {
        val u = Usage.of(RpcJson.parseToJsonElement("""{"inputTokens":100,"outputTokens":5,"cacheReadTokens":300}""") as JsonObject)!!
        assertEquals(0.75, u.cacheHitRate!!, 1e-9)
    }

    @Test fun reportedZeroIsDistinctFromAnOmittedCacheCounter() {
        val omitted = Usage.of(RpcJson.parseToJsonElement("""{"inputTokens":100}""") as JsonObject)!!
        val explicitZero = Usage.of(RpcJson.parseToJsonElement("""{"inputTokens":100,"cacheReadTokens":0}""") as JsonObject)!!
        assertNull(omitted.cacheHitRate)
        assertEquals(0.0, explicitZero.cacheHitRate!!, 1e-9)
        assertEquals(0.0, (omitted + explicitZero).cacheHitRate!!, 1e-9)
    }

    @Test fun partialAggregatesExcludeUnreportedPromptsFromTheDenominator() {
        val reported = Usage.of(RpcJson.parseToJsonElement("""{"inputTokens":60,"cacheReadTokens":40}""") as JsonObject)!!
        val unreported = Usage.of(RpcJson.parseToJsonElement("""{"inputTokens":900}""") as JsonObject)!!
        val total = reported + unreported + Usage(missingCacheReports = 1)
        assertEquals(1000L, total.input)
        assertEquals(100L, total.cacheReportedInput)
        assertEquals(2, total.missingCacheReports)
        assertEquals(0.4, total.cacheHitRate!!, 1e-9)
        assertTrue(total.cachePartial)
    }

    private fun items(vararg s: String) = s.mapIndexed { i, st -> TodoItem("t$i", st) }

    @Test fun todoDockShowsOpenListsAndFoldsFinishedOnes() {
        assertEquals(TodoDockMode.Hidden, todoDockMode(null, true))
        assertEquals(TodoDockMode.Hidden, todoDockMode(emptyList(), true))
        assertEquals(TodoDockMode.Open, todoDockMode(items("completed", "in_progress", "pending"), true))
        // Work left from an earlier turn stays visible.
        assertEquals(TodoDockMode.Open, todoDockMode(items("completed", "pending"), false))
        // Finished in this turn: one 全部完成 line; finished in an earlier turn: gone.
        assertEquals(TodoDockMode.AllDone, todoDockMode(items("completed", "completed"), true))
        assertEquals(TodoDockMode.Hidden, todoDockMode(items("completed", "completed"), false))
    }
}
