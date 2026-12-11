package io.github.jackwener.dsh.core.extensions

import okhttp3.FormBody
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentsAnywhereOAuthTest {
    private val server = "https://api.example.test"
    private val web = "https://web.example.test"
    private val redirect = "dsh-android://agents-anywhere/oauth"
    private val resource = checkNotNull(AgentsAnywhereOAuth.resource(server))

    private fun mockClient(registration: String = "$server/oauth/register", token: String = "$server/oauth/token", answer: (Request) -> String = { error("Unexpected token exchange") }) =
        AgentsAnywhereOAuth(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals(resource.host, request.url.host)
            val json = when (request.url.encodedPath) {
                "/.well-known/oauth-protected-resource" -> """{"resource":"$server/mcp","authorization_servers":["$server"]}"""
                "/.well-known/oauth-authorization-server" -> """{"issuer":"$server","authorization_endpoint":"$web/oauth/authorize","token_endpoint":"$token","registration_endpoint":"$registration"}"""
                "/oauth/register" -> {
                    assertEquals("POST", request.method)
                    val body = Buffer().apply { checkNotNull(request.body).writeTo(this) }.readUtf8()
                    assertTrue(body.contains(redirect))
                    """{"client_id":"synthetic-client"}"""
                }
                "/oauth/token" -> answer(request)
                else -> error("Unexpected route")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(json.toResponseBody("application/json".toMediaType())).build()
        }.build())

    @Test fun normalizesHttpsEndpoint() {
        assertEquals("$server/mcp", AgentsAnywhereOAuth.resource(" $server/mcp/ ").toString())
        listOf("http://api.example.test", "$server/workspace", "$server/mcp?key=1", "$server/#x", "https://u:p@api.example.test").forEach {
            assertNull(AgentsAnywhereOAuth.resource(it))
        }
    }

    @Test fun generatesPkceUsingOfficialVector() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            AgentsAnywhereOAuth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test fun discoversRegistersAndExchangesOnTheControlServer() {
        var form: Map<String, String> = emptyMap()
        val oauth = mockClient { request ->
            val body = request.body as FormBody
            form = (0 until body.size).associate { body.name(it) to body.value(it) }
            """{"access_token":"aamcp_synthetic","token_type":"Bearer","expires_in":3600,"scope":"devices:read sessions:read"}"""
        }
        val flow = oauth.begin(resource, redirect, allowTasks = false)
        val browser = flow.authorizationUrl
        assertEquals("web.example.test", browser.host)
        assertEquals(flow.state, browser.queryParameter("state"))
        assertEquals("S256", browser.queryParameter("code_challenge_method"))
        assertEquals(AgentsAnywhereOAuth.challenge(flow.verifier), browser.queryParameter("code_challenge"))
        assertFalse(browser.toString().contains(flow.verifier))
        assertEquals("devices:read sessions:read", browser.queryParameter("scope"))
        val grant = oauth.exchange(flow, "synthetic-code")
        assertEquals("authorization_code", form["grant_type"])
        assertEquals("synthetic-client", form["client_id"])
        assertEquals(redirect, form["redirect_uri"])
        assertEquals(flow.verifier, form["code_verifier"])
        assertEquals("synthetic-code", form["code"])
        assertEquals(3600L, grant.expiresIn)
        assertEquals(setOf("list_devices", "list_sessions", "read_session"), grant.tools)
    }

    @Test fun refusesOffOriginRegistrationOrTokenExchange() {
        assertThrows(IllegalStateException::class.java) {
            mockClient(registration = "$web/oauth/register").begin(resource, redirect, allowTasks = false)
        }
        assertThrows(IllegalStateException::class.java) {
            mockClient(token = "$web/oauth/token").begin(resource, redirect, allowTasks = false)
        }
    }

    @Test fun taskOptInDoesNotGrantApprovalScope() {
        val oauth = mockClient { """{"access_token":"aamcp_synthetic","token_type":"Bearer","expires_in":3600,"scope":"devices:read approvals:answer"}""" }
        val flow = oauth.begin(resource, redirect, allowTasks = true)
        assertEquals("devices:read sessions:read sessions:write", flow.authorizationUrl.queryParameter("scope"))
        assertThrows(IllegalStateException::class.java) { oauth.exchange(flow, "synthetic-code") }
    }
}
