package io.github.jackwener.dsh.core.extensions

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionApprovalAckTest {
    @Test fun requiresTheExactServerAndSetting() = runBlocking {
        ExtensionsClient { _, request -> request }.askBeforeCall("mcp:local", true)
        for (reply in listOf(
            JsonObject(emptyMap()),
            buildJsonObject { put("key", "mcp:other"); put("enabled", true) },
            buildJsonObject { put("key", "mcp:local"); put("enabled", false) }
        )) {
            val failure = runCatching {
                ExtensionsClient { _, _ -> reply }.askBeforeCall("mcp:local", true)
            }.exceptionOrNull()
            assertTrue(failure is ExtException)
        }
    }
}
