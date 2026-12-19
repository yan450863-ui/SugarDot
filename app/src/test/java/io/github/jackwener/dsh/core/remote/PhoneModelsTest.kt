package io.github.jackwener.dsh.core.remote

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PhoneModelsTest {
    private val model = DesktopModel("vendor", "test", effort = "high")
    @Test fun phoneSupportIndependentOfDesktopSharing() {
        assertFalse(supportsPhoneModels(null))
        assertFalse(supportsPhoneModels(buildJsonObject { put("sugarDotDesktop", 1) }))
        assertTrue(supportsPhoneModels(buildJsonObject { put("sugarDotPhoneModels", 1) }))
    }
    @Test fun rawIdAndEffortOnBothConnections() = runBlocking {
        repeat(2) {
            confirmPhoneModel("mobile-1", model) { method, body ->
                assertEquals("phone/select", method)
                assertEquals(Json.parseToJsonElement("""{"sessionId":"mobile-1","provider":"vendor","model":"test","effort":"high"}"""), body)
                Json.parseToJsonElement("""{"selected":{"provider":"vendor","model":"test","effort":"high"}}""")
            }
        }
    }
    @Test fun rejectMissingOrWrongSelection() = runBlocking {
        for (reply in listOf("{}", """{"error":"busy"}""", """{"selected":{"provider":"vendor","model":"test","effort":"low"}}""")) {
            try {
                confirmPhoneModel("mobile-1", model) { _, _ -> Json.parseToJsonElement(reply) }
                fail("unexpected acceptance")
            } catch (_: DesktopFailure) { }
        }
    }
    @Test fun preserveAssistantAndCodexId() {
        val result = Json.decodeFromString(DesktopReply.serializer(), """{"sessions":[{"id":"codex:x","assistant":"codex","title":"T","project":"P","running":false,"updated":1}]}""")
        assertEquals("codex:x", result.sessions.single().id)
        assertEquals("codex", result.sessions.single().assistant)
    }
}
