package io.github.jackwener.dsh.core.feedback

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class GitHubFeedbackApiTest {
    @Test
    fun deviceFlowRespectsChallengeAndPollsWithoutClientSecret() {
        val clientId = "Iv23AaBbCcDdEeFf0123"
        val validToken = "ghu_01234567890123456789"
        val payloads = ArrayDeque(listOf(
            """{"device_code":"aBcdefghijk_123","user_code":"ANWB-ZEJH","verification_uri":"https://github.com/login/device","expires_in":900,"interval":5}""",
            """{"error":"authorization_pending"}""",
            """{"error":"slow_down"}""",
            """{"access_token":"$validToken","token_type":"bearer","expires_in":28800}""",
            """{"login":"real-user"}""",
        ))
        val api = fixture { request ->
            val body = request.body?.let { Buffer().apply { it.writeTo(this) }.readUtf8() }
            if (body != null) {
                assertEquals("github.com", request.url.host)
                assertEquals("POST", request.method)
                assertTrue(body.contains("client_id=$clientId"))
                assertFalse(body.contains("client_secret"))
                assertNull(request.header("Authorization"))
            } else {
                assertEquals("https://api.github.com/user", request.url.toString())
                assertEquals("Bearer $validToken", request.header("Authorization"))
            }
            200 to payloads.removeFirst()
        }
        val challenge = api.begin(clientId)
        assertEquals("ANWB-ZEJH", challenge.userCode)
        assertEquals(5, challenge.interval)
        assertEquals(GitHubFeedbackApi.Poll.Waiting, api.poll(clientId, challenge))
        assertEquals(GitHubFeedbackApi.Poll.Slow, api.poll(clientId, challenge))
        val grant = api.poll(clientId, challenge) as GitHubFeedbackApi.Poll.Authorized
        assertEquals(28800, grant.expiresIn)
        assertEquals("real-user", api.account(grant.token))
        assertTrue(payloads.isEmpty())
    }

    @Test
    fun submitRequires201AndVerifiedFixedRepositoryReceipt() {
        val draft = requireNotNull(OptimizationDraft.from("Suggestion", "Specific improvement"))
        val expected = """{"number":42,"state":"open","html_url":"https://github.com/yan450863-ui/SugarDot/issues/42"}"""
        val api = fixture { request ->
            assertEquals("POST", request.method)
            assertEquals("https://api.github.com/repos/yan450863-ui/SugarDot/issues", request.url.toString())
            assertEquals("Bearer ghu_test", request.header("Authorization"))
            val body = checkNotNull(request.body)
            assertTrue(body.isOneShot())
            val payload = Buffer().also { body.writeTo(it) }.readUtf8()
            assertEquals("""{"title":"Suggestion","body":"Specific improvement"}""", payload)
            201 to expected
        }
        assertEquals(GitHubIssueReceipt(42, GitHubIssueReceipt.State.OPEN), api.submit("ghu_test", draft))
        assertThrows(GitHubFeedbackApi.Rejected::class.java) { fixture { 200 to expected }.submit("ghu_test", draft) }
        assertThrows(IllegalStateException::class.java) {
            fixture { 201 to expected.replace("/SugarDot/", "/Other/") }.submit("ghu_test", draft)
        }
    }

    @Test
    fun trackingRejectsPrsAndForeignUrlsWithoutCredentials() {
        assertEquals(42, GitHubFeedback.parseIssue("https://github.com/yan450863-ui/SugarDot/issues/42"))
        assertEquals(42, GitHubFeedback.parseIssue(" 42 "))
        assertNull(GitHubFeedback.parseIssue("https://github.com/yan450863-ui/SugarDot/pull/42"))
        assertNull(GitHubFeedback.parseIssue("https://github.com.example.net/yan450863-ui/SugarDot/issues/42"))
        assertNull(GitHubFeedback.parseIssue("https://github.com/yan450863-ui/SugarDot/issues/42?private=data"))
        val api = fixture { request ->
            assertEquals("GET", request.method)
            assertNull(request.header("Authorization"))
            200 to """{"number":42,"state":"closed","html_url":"https://github.com/yan450863-ui/SugarDot/issues/42","pull_request":{}}"""
        }
        assertThrows(IllegalStateException::class.java) { api.issue(42) }
    }

    @Test
    fun refusesRedirectsWithoutRepeatingSubmission() {
        var calls = 0
        val api = fixture {
            calls++
            302 to "{}"
        }
        val draft = requireNotNull(OptimizationDraft.from("Suggestion", "Details"))
        assertThrows(GitHubFeedbackApi.Rejected::class.java) { api.submit("ghu_test", draft) }
        assertEquals(1, calls)
    }

    private fun fixture(reply: (Request) -> Pair<Int, String>): GitHubFeedbackApi = GitHubFeedbackApi(OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            val (code, body) = reply(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Fixture")
                .apply { if (code == 302) header("Location", "https://example.invalid/elsewhere") }
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())
}
