package io.github.jackwener.dsh.core.magpie

import io.github.jackwener.dsh.core.provider.VerifyFailure
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class MagpieModelCheckTest {
    @Test fun `a generation without the requested tool is reported separately`() {
        val reply = JSONObject("""{"choices":[{"message":{"content":"synthetic reply"}}]}""")
        val failure = magpieModelCheck(reply)
        assertTrue(failure is VerifyFailure.NoToolCall)
        assertEquals("synthetic reply", (failure as VerifyFailure.NoToolCall).reply)
    }

    @Test fun `only the requested tool confirms capability`() {
        assertNull(magpieModelCheck(JSONObject("""{"choices":[{"message":{"tool_calls":[{"function":{"name":"dsh_connection_check","arguments":"{}"}}]}}]}""")))
        assertTrue(magpieModelCheck(JSONObject("""{"choices":[{"message":{"tool_calls":[{"function":{"name":"unrelated"}}]}}]}""")) is VerifyFailure.NoToolCall)
        assertTrue(magpieModelCheck(JSONObject("""{"error":{"message":"unavailable"}}""")) is VerifyFailure.Server)
    }

    @Test fun `upstream error details are redacted before they reach settings`() {
        val error = MagpieHttpException(401, "Authorization: Bearer synthetic-secret-token-abcdefghijklmnopqrstuvwxyz")
        assertTrue(error.message!!.contains("401"))
        assertFalse(error.message!!.contains("synthetic-secret-token"))
    }
}
