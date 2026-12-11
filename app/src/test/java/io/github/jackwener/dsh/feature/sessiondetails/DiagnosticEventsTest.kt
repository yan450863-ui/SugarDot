package io.github.jackwener.dsh.feature.sessiondetails

import io.github.jackwener.dsh.core.session.LoggedEvent
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DiagnosticEventsTest {
    @Test fun exportIncludesMeasuredDurationsAndOmitsPrivatePayloads() {
        fun event(time: Long, type: String, vararg data: Pair<String, JsonElement>) =
            LoggedEvent(time, type, time, JsonObject(mapOf(*data)))
        val step = "step" to JsonPrimitive(1)
        val call = "callId" to JsonPrimitive("private-call")
        val retry = "retryId" to JsonPrimitive("private-retry")
        val events = listOf(
            event(1, "user/message", "content" to JsonPrimitive("private chat")),
            event(10, "step/start", step),
            event(90, "assistant/message", step, "firstTokenTime" to JsonPrimitive(27)),
            event(100, "tool/call", call, "arguments" to JsonPrimitive("private arguments")),
            event(180, "tool/result", "message" to buildJsonObject { put("toolCallId", "private-call") }),
            event(192, "app/authorization-wait", "durationMs" to JsonPrimitive(12)),
            event(200, "llm/retry", retry), event(500, "llm/retry-started", retry),
            event(501, "tool/result")
        )
        val report = diagnosticEvents(events.reversed())
        assertEquals(events.size, report.size)
        val durations = report.map { it.jsonObject }.filter { "metric" in it }.associate {
            it.getValue("metric").jsonPrimitive.content to it.getValue("durationMs").jsonPrimitive.long
        }
        assertEquals(mapOf("模型首字" to 17L, "工具" to 80L, "授权等待" to 12L, "网络重试等待" to 300L), durations)
        assertFalse(report.toString().contains("private"))
        assertFalse("durationMs" in report.last().jsonObject)
        assertTrue(report.all { it.jsonObject.keys.all(setOf("seq", "type", "time", "metric", "durationMs")::contains) })
    }
}
