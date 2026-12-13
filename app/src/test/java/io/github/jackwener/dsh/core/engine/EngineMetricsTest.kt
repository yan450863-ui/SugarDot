package io.github.jackwener.dsh.core.engine

import io.github.jackwener.dsh.core.session.Usage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class EngineMetricsTest {
    private val clock = TestTimeSource()
    private val metrics = EngineMetrics(clock)

    @Test fun firstAcceptedSendIncludesColdStartAndSurvivesRepeatedReady() {
        metrics.beginSend()
        clock += 10.milliseconds
        val accepted = metrics.beginSend()
        clock += 128.milliseconds
        metrics.recordStartup(1, 128)
        assertNull(metrics.snapshot().firstSendMillis)
        clock += 7.milliseconds
        accepted(1)
        metrics.recordStartup(1, 999)
        metrics.beginSend()(1)
        val snapshot = metrics.snapshot()
        assertEquals(128L, snapshot.startupMillis)
        assertEquals(135L, snapshot.firstSendMillis)
    }

    @Test fun linuxCountsOnlyReadyLaunchesAndKeepsSeparateOverlappingTimers() {
        metrics.recordStartup(1, 30)
        metrics.beginLinuxStart()
        val slow = metrics.beginLinuxStart()
        clock += 8.milliseconds
        val fast = metrics.beginLinuxStart()
        clock += 3.milliseconds
        fast()
        clock += 14.milliseconds
        fast()
        slow()
        clock += 500.milliseconds
        val snapshot = metrics.snapshot()
        assertEquals(2L, snapshot.linuxStarts)
        assertEquals(3L, snapshot.firstLinuxStartMillis)
        assertEquals(25L, snapshot.lastLinuxStartMillis)
    }

    @Test fun restartDropsPreviousCountersAndLateCallbacks() {
        metrics.recordStartup(1, -1)
        assertNull(metrics.snapshot().startupMillis)
        metrics.recordStartup(1, 45)
        metrics.recordUsage(1, Usage(cacheRead = 12))
        metrics.beginSend()(1)
        metrics.beginLinuxStart()()
        val oldSend = metrics.beginSend()
        val oldTool = metrics.beginLinuxStart()
        metrics.recordStartup(2, 0)
        metrics.recordStartup(1, 90)
        oldSend(1)
        oldTool()
        metrics.recordUsage(1, Usage(cacheRead = 8))
        assertEquals(EngineMetrics.Snapshot(2, 0), metrics.snapshot())
    }

    @Test fun omittedCountersAndExplicitZeroHaveDifferentDenominators() {
        metrics.recordStartup(1, 12)
        metrics.recordUsage(1, null)
        metrics.recordUsage(1, Usage.of(Json.parseToJsonElement("""{"inputTokens":900,"cacheWriteTokens":100}""").jsonObject))
        assertTrue(metrics.snapshot().summary().contains("cache_hit_pct=na"))
        metrics.recordUsage(1, Usage.of(Json.parseToJsonElement("""{"inputTokens":50,"cacheReadTokens":0}""").jsonObject))
        assertTrue(metrics.snapshot().summary().contains("cache_hit_pct=0.00"))
        metrics.recordUsage(1, Usage(uncached = 80, cacheRead = 60, cacheWrite = 10))
        val total = metrics.snapshot().usage
        assertEquals(200L, total.cacheReportedInput)
        assertEquals(2, total.missingCacheReports)
        assertTrue(total.cachePartial)
        assertEquals(0.3, total.cacheHitRate!!, 1e-9)
    }

    @Test fun brokenOrOverflowingCountersDoNotCorruptTheRate() {
        metrics.recordStartup(1, 12)
        metrics.recordUsage(1, Usage(uncached = 8, cacheRead = 2))
        metrics.recordUsage(1, Usage(cacheRead = 3, cacheReportedInput = 1))
        metrics.recordUsage(1, Usage(cacheRead = Long.MAX_VALUE))
        val total = metrics.snapshot().usage
        assertEquals(2, total.missingCacheReports)
        assertEquals(0.2, total.cacheHitRate!!, 1e-9)
    }

    @Test fun summaryOnlyEmitsNumericFieldsAndNoPayloadOrFailureText() {
        metrics.recordStartup(3, 21)
        val report = Json.parseToJsonElement("""{"inputTokens":2,"cacheReadTokens":1,"prompt":"private content"}""")
        metrics.recordUsage(3, Usage.of(report.jsonObject))
        val summary = metrics.snapshot { EngineMetrics.Memory(12000, 34000) }.summary()
        assertEquals("engine_gen=3 startup_ms=21 first_send_ms=na linux_starts=0 linux_first_ms=na linux_last_ms=na " +
            "app_pss_kib=12000 engine_pss_kib=34000 cache_read_tokens=1 cache_reported_input_tokens=3 " +
            "cache_hit_pct=33.33 cache_missing_reports=0", summary)
        val denied = metrics.snapshot { throw SecurityException("private detail") }.summary()
        assertFalse(denied.contains("private"))
        assertTrue(denied.contains("app_pss_kib=na engine_pss_kib=na"))
        assertTrue(metrics.snapshot { EngineMetrics.Memory(7000, 0) }.summary().contains("app_pss_kib=7000 engine_pss_kib=na"))
    }

    @Test fun memorySampleCannotCrossGenerationBoundary() {
        metrics.recordStartup(1, 32)
        val snapshot = metrics.snapshot {
            metrics.recordStartup(2, 24)
            EngineMetrics.Memory(1000, 2000)
        }
        assertEquals(EngineMetrics.Snapshot(2, 24), snapshot)
    }

    @Test fun concurrentCallbacksDoNotLoseUsageOrCountOneLaunchTwice() {
        metrics.recordStartup(1, 30)
        val ready = metrics.beginLinuxStart()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val workers = List(4) {
                pool.submit {
                    ready()
                    repeat(100) { metrics.recordUsage(1, Usage(uncached = 3, cacheRead = 1)) }
                }
            }
            workers.forEach { it.get(5, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        val snapshot = metrics.snapshot()
        assertEquals(1L, snapshot.linuxStarts)
        assertEquals(400L, snapshot.usage.cacheRead)
        assertEquals(1600L, snapshot.usage.cacheReportedInput)
    }
}
