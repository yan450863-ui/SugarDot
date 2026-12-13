package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.diagnostics.DiagnosticsExport
import io.github.jackwener.dsh.core.engine.EngineMetrics
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionStoreMetricsTest {
    private val metrics = EngineMetrics().apply { recordStartup(2, 125) }
    private val reply = LoggedEvent(7, "assistant/message", 0, Json.parseToJsonElement(
        """{"message":{"content":"private reply"},"usage":{"inputTokens":60,"cacheReadTokens":40}}"""
    ).jsonObject)

    @Test fun onlyNewLocalAssistantMessagesCount() {
        reply.recordEngineUsage(metrics, 2, local = true, appended = true)
        reply.recordEngineUsage(metrics, 2, local = true, appended = false)
        reply.recordEngineUsage(metrics, 2, local = false, appended = true)
        reply.recordEngineUsage(metrics, 1, local = true, appended = true)
        reply.copy(type = "assistant/attempt").recordEngineUsage(metrics, 2, local = true, appended = true)
        val replacement = reply.copy(data = JsonObject(reply.data + (SURFACE_OP_KEY to JsonPrimitive("replace"))))
        replacement.recordEngineUsage(metrics, 2, local = true, appended = true)
        assertEquals(Usage(uncached = 60, cacheRead = 40), metrics.snapshot().usage)
    }

    @Test fun exportKeepsMeasuredCountersAndExcludesUnreportedInputAndReplyText() {
        reply.recordEngineUsage(metrics, 2, local = true, appended = true)
        reply.copy(seq = 8, data = JsonObject(emptyMap())).recordEngineUsage(metrics, 2, local = true, appended = true)
        val unreported = Json.parseToJsonElement("""{"usage":{"inputTokens":900}}""").jsonObject
        reply.copy(seq = 9, data = unreported).recordEngineUsage(metrics, 2, local = true, appended = true)
        val output = DiagnosticsExport.text(metrics.snapshot().summary(), null)
        assertTrue(output.contains("cache_read_tokens=40 cache_reported_input_tokens=100"))
        assertTrue(output.contains("cache_hit_pct=40.00 cache_missing_reports=2"))
        assertFalse(output.contains("private reply"))
    }
}
