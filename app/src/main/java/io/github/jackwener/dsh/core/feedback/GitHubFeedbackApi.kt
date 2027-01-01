package io.github.jackwener.dsh.core.feedback

import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink

/** Fixed destinations; no caller-supplied hosts and no automatic retries on issue creation. */
internal class GitHubFeedbackApi(http: OkHttpClient = OkHttpClient()) {
    private val client = http.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(15, TimeUnit.SECONDS).build()

    class Challenge(val deviceCode: String, val userCode: String, val expiresIn: Int, val interval: Int)
    sealed interface Poll {
        data object Waiting : Poll
        data object Slow : Poll
        data object Expired : Poll
        data object Denied : Poll
        class Authorized(val token: String, val expiresIn: Int,
            val renewal: String? = null, val renewalSeconds: Int = 0) : Poll
    }

    class Rejected(val status: Int) : Exception("GitHub rejected request ($status)")

    fun begin(clientId: String): Challenge {
        val response = json(oauth(DEVICE_ENDPOINT, "client_id" to clientId, "scope" to "offline_access"))
        check(response.text("verification_uri") == DEVICE_PAGE)
        return Challenge(
            deviceCode = checkNotNull(response.text("device_code")?.takeIf { deviceCodePattern.matches(it) }),
            userCode = checkNotNull(response.text("user_code")?.takeIf { userCodePattern.matches(it) }),
            expiresIn = checkNotNull(response.number("expires_in")?.takeIf { it in 1..1800 }),
            interval = checkNotNull(response.number("interval")?.takeIf { it in 1..120 }),
        )
    }

    fun poll(clientId: String, challenge: Challenge): Poll {
        val response = json(oauth(TOKEN_ENDPOINT, "client_id" to clientId, "device_code" to challenge.deviceCode,
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"))
        return when (response.text("error")) {
            "authorization_pending" -> Poll.Waiting
            "slow_down" -> Poll.Slow
            "expired_token" -> Poll.Expired
            "access_denied" -> Poll.Denied
            null -> authorization(response)
            else -> error("GitHub device authorization failed")
        }
    }

    private fun authorization(response: JsonObject): Poll.Authorized {
        check(response.text("token_type").equals("bearer", ignoreCase = true))
        val token = checkNotNull(response.text("access_token")?.takeIf { tokenPattern.matches(it) })
        val expires = checkNotNull(response.number("expires_in")?.takeIf { it in 1..86400 })
        val renewal = response.text("refresh_token")?.takeIf { renewalPattern.matches(it) }
        val lifetime = response.number("refresh_token_expires_in")?.takeIf { it > 0 } ?: 0
        return Poll.Authorized(token, expires, renewal?.takeIf { lifetime > 0 }, lifetime)
    }

    // Device authorization rotates both values in a single request. Never retry a lost response.
    fun renew(clientId: String, renewal: String): Poll.Authorized {
        require(renewalPattern.matches(renewal))
        val request = oauth(TOKEN_ENDPOINT, "client_id" to clientId, "grant_type" to "refresh_token",
            "refresh_token" to renewal)
        return exchange(request)
    }

    fun webCode(clientId: String, code: String, verifier: String) = exchange(oauth(GitHubWebLogin.TOKEN,
        "client_id" to clientId, "code" to code, "code_verifier" to verifier)).also { check(it.renewal != null) }

    fun webRenew(clientId: String, renewal: String): Poll.Authorized {
        require(renewalPattern.matches(renewal))
        return exchange(oauth(GitHubWebLogin.TOKEN, "client_id" to clientId, "refresh_token" to renewal))
            .also { check(it.renewal != null) }
    }

    private fun exchange(request: Request): Poll.Authorized {
        val form = checkNotNull(request.body)
        val response = json(request.newBuilder().post(object : RequestBody() {
            override fun isOneShot() = true
            override fun contentType() = form.contentType()
            override fun contentLength() = form.contentLength()
            override fun writeTo(sink: BufferedSink) = form.writeTo(sink)
        }).build())
        return when (response.text("error")) {
            null -> authorization(response)
            "bad_refresh_token", "invalid_grant", "expired_token" -> throw Rejected(401)
            else -> error("GitHub did not confirm renewal")
        }
    }

    fun avatar(login: String): android.graphics.Bitmap? {
        require(loginPattern.matches(login))
        val request = Request.Builder().url("https://avatars.githubusercontent.com/$login?size=96").build()
        return client.newCall(request).execute().use {
            val source = it.body?.source() ?: return null
            if (!it.isSuccessful || source.request(MAX_RESPONSE_BYTES + 1)) return null
            android.graphics.BitmapFactory.decodeStream(source.inputStream())
        }
    }

    fun account(token: String): String = checkNotNull(json(api("$API/user", token)).text("login")
        ?.takeIf { loginPattern.matches(it) })

    fun submit(token: String, draft: OptimizationDraft): GitHubIssueReceipt {
        val payload = buildJsonObject { put("title", draft.title); put("body", draft.body) }
        val encoded = payload.toString().toRequestBody(JSON_MEDIA)
        // Prevent OkHttp from replaying this POST even for HTTP 503 Retry-After: 0.
        val body = object : RequestBody() {
            override fun contentType() = encoded.contentType()
            override fun contentLength() = encoded.contentLength()
            override fun writeTo(sink: BufferedSink) = encoded.writeTo(sink)
            override fun isOneShot() = true
        }
        val request = apiBuilder(ISSUES, token).post(body).build()
        return parseReceipt(json(request, expectedStatus = 201))
    }

    fun issue(number: Int): GitHubIssueReceipt {
        require(number > 0)
        return parseReceipt(json(api("$ISSUES/$number"))).also { check(it.number == number) }
    }

    private fun parseReceipt(response: JsonObject): GitHubIssueReceipt {
        check(response["pull_request"] == null)
        val number = checkNotNull(response.number("number")?.takeIf { it > 0 })
        val state = when (response.text("state")) {
            "open" -> GitHubIssueReceipt.State.OPEN
            "closed" -> GitHubIssueReceipt.State.CLOSED
            else -> error("Unknown GitHub issue state")
        }
        val receipt = GitHubIssueReceipt(number, state)
        check(response.text("html_url") == receipt.url)
        return receipt
    }

    private fun oauth(url: String, vararg fields: Pair<String, String>): Request = Request.Builder().url(url)
        .header("Accept", "application/json")
        .post(FormBody.Builder().apply { fields.forEach { (name, value) -> add(name, value) } }.build()).build()

    private fun api(url: String, token: String? = null): Request = apiBuilder(url, token).build()

    private fun apiBuilder(url: String, token: String?): Request.Builder = Request.Builder().url(url)
        .header("Accept", "application/vnd.github+json").header("X-GitHub-Api-Version", "2022-11-28")
        .apply { if (token != null) header("Authorization", "Bearer $token") }

    private fun json(request: Request, expectedStatus: Int = 200): JsonObject = client.newCall(request).execute().use { response ->
        if (response.code != expectedStatus) throw Rejected(response.code)
        val body = checkNotNull(response.body).source()
        check(!body.request(MAX_RESPONSE_BYTES + 1))
        Json.parseToJsonElement(body.readUtf8()) as JsonObject
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

    companion object {
        const val SIGN_IN_PAGE = "https://github.com/login"
        const val DEVICE_PAGE = "https://github.com/login/device"
        private const val DEVICE_ENDPOINT = "https://github.com/login/device/code"
        private const val TOKEN_ENDPOINT = "https://github.com/login/oauth/access_token"
        private const val API = "https://api.github.com"
        private const val ISSUES = "$API/repos/yan450863-ui/SugarDot/issues"
        private const val MAX_RESPONSE_BYTES = 262_144L
        private val JSON_MEDIA = "application/json".toMediaType()
        private val deviceCodePattern = Regex("[A-Za-z0-9_-]{8,128}")
        private val userCodePattern = Regex("[A-Z0-9]{4}-[A-Z0-9]{4}")
        internal val tokenPattern = Regex("ghu_[A-Za-z0-9]{16,512}")
        internal val renewalPattern = Regex("ghr_[A-Za-z0-9_]{16,512}")
        internal val loginPattern = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})")
    }
}

internal data class GitHubIssueReceipt(val number: Int, val state: State) {
    enum class State { OPEN, CLOSED }
    val url: String get() = "https://github.com/yan450863-ui/SugarDot/issues/$number"
}
