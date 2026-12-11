package io.github.jackwener.dsh.core.extensions

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

internal class AgentsAnywhereOAuth(client: OkHttpClient = OkHttpClient()) {
    private val http = client.newBuilder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(15, TimeUnit.SECONDS).build()

    class Flow(
        val resource: HttpUrl,
        val authorizationUrl: HttpUrl,
        val tokenEndpoint: HttpUrl,
        val clientId: String,
        val redirect: String,
        val verifier: String,
        val state: String,
        val scopes: Set<String>,
    )

    class Grant(val token: String, val expiresIn: Long, val tools: Set<String>)

    fun begin(resource: HttpUrl, redirect: String, allowTasks: Boolean): Flow {
        val scopes = if (allowTasks) TOOLS_BY_SCOPE.keys else setOf("devices:read", "sessions:read")
        val protected = json(Request.Builder().url(resource.at("/.well-known/oauth-protected-resource")).build())
        check(https(protected.text("resource")) == resource)
        val issuers = protected["authorization_servers"] as? JsonArray
        val issuer = https((issuers?.singleOrNull() as? JsonPrimitive)?.contentOrNull)
        check(issuer == resource.at("/"))
        val metadata = json(Request.Builder().url(issuer.at("/.well-known/oauth-authorization-server")).build())
        check(https(metadata.text("issuer")) == issuer)
        val tokenEndpoint = https(metadata.text("token_endpoint"))
        val registration = https(metadata.text("registration_endpoint"))
        check(tokenEndpoint == issuer.at("/oauth/token") && registration == issuer.at("/oauth/register"))
        val authorization = https(metadata.text("authorization_endpoint"))
        check(authorization.encodedPath == "/oauth/authorize" && authorization.query == null)
        val body = buildJsonObject {
            put("client_name", "Sugar (DSH Android)")
            put("redirect_uris", JsonArray(listOf(JsonPrimitive(redirect))))
        }
        val registered = json(Request.Builder().url(registration)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build())
        val clientId = checkNotNull(registered.text("client_id")?.takeIf { it.isNotBlank() && it.length <= 256 })
        val state = randomValue()
        val verifier = randomValue()
        val url = authorization.newBuilder()
            .addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("redirect_uri", redirect)
            .addQueryParameter("code_challenge", challenge(verifier))
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("scope", scopes.joinToString(" "))
            .addQueryParameter("state", state)
            .build()
        return Flow(resource, url, tokenEndpoint, clientId, redirect, verifier, state, scopes)
    }

    fun exchange(flow: Flow, code: String): Grant {
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code").add("client_id", flow.clientId)
            .add("code", code).add("redirect_uri", flow.redirect).add("code_verifier", flow.verifier).build()
        val body = json(Request.Builder().url(flow.tokenEndpoint).post(form).build())
        val token = checkNotNull(body.text("access_token")?.takeIf { TOKEN.matches(it) })
        check(body.text("token_type").equals("Bearer", ignoreCase = true))
        val effectiveScopes = body.text("scope").orEmpty().split(' ').filter(String::isNotBlank).toSet()
        check(effectiveScopes.isNotEmpty() && flow.scopes.containsAll(effectiveScopes))
        val expiresIn = checkNotNull((body["expires_in"] as? JsonPrimitive)?.longOrNull?.takeIf { it in 1..Int.MAX_VALUE.toLong() })
        return Grant(token, expiresIn, effectiveScopes.flatMap { TOOLS_BY_SCOPE.getValue(it) }.toSet())
    }

    private fun json(request: Request): JsonObject = http.newCall(request).execute().use { response ->
        check(response.isSuccessful)
        val body = checkNotNull(response.body).source()
        check(!body.request(65_537))
        Json.parseToJsonElement(body.readUtf8()) as JsonObject
    }

    companion object {
        private val random = SecureRandom()
        private val TOKEN = Regex("[A-Za-z0-9._~+/=-]{1,4096}")
        private val TOOLS_BY_SCOPE = mapOf(
            "devices:read" to setOf("list_devices"),
            "sessions:read" to setOf("list_sessions", "read_session"),
            "sessions:write" to setOf("create_session", "send_message", "stop_session"),
        )

        fun resource(input: String): HttpUrl? = runCatching {
            val url = https(input.trim())
            check(url.query == null && url.encodedPath in setOf("/", "/mcp", "/mcp/"))
            url.at("/mcp")
        }.getOrNull()

        fun challenge(verifier: String): String = encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        private fun randomValue() = encode(ByteArray(32).also(random::nextBytes))
        private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        private fun https(raw: String?): HttpUrl {
            val text = checkNotNull(raw)
            val uri = URI(text)
            val url = checkNotNull(text.toHttpUrlOrNull())
            check(url.isHttps && uri.rawAuthority?.contains('@') == false && uri.rawFragment == null && url.query == null)
            return url
        }

        private fun HttpUrl.at(path: String) = newBuilder().encodedPath(path).build()
        private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }
}
