package io.github.jackwener.dsh.core.capability.tools

import io.github.jackwener.dsh.core.browser.BrowserFailure
import io.github.jackwener.dsh.core.browser.browserDownloadClient
import io.github.jackwener.dsh.core.browser.publicAttachmentUrl
import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.Tool
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.capability.ToolSet
import io.github.jackwener.dsh.core.capability.reqStr
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.ToolGroup
import java.io.IOException
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val MAX_JSON_BYTES = 64 * 1024L

private val githubSearchPaths = setOf("/search/repositories", "/search/issues", "/search/users", "/search/commits", "/search/topics", "/search/labels")
private val worldBankPath = Regex("/v2/(?:country|indicator)(?:/[A-Za-z0-9_.;-]+){0,4}/?")
private val yearRange = Regex("[0-9]{4}(?::[0-9]{4})?")

internal fun publicJsonUrl(raw: String?): HttpUrl? {
    if (raw == null || raw.length > 4096) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    val base = publicAttachmentUrl(raw.substringBefore('?'))?.takeIf { it.isHttps } ?: return null
    if (uri.rawFragment != null || uri.rawUserInfo != null) return null
    val query = uri.rawQuery ?: return base
    if (query.isEmpty()) return null
    val url = base.newBuilder().encodedQuery(query).build()
    val github = base.host == "api.github.com" && base.encodedPath in githubSearchPaths
    val worldBank = base.host == "api.worldbank.org" && worldBankPath.matches(base.encodedPath)
    if (!github && !worldBank) return null
    if (url.querySize != url.queryParameterNames.size || url.querySize > 8) return null
    val valid = url.queryParameterNames.all { name ->
        val value = url.queryParameter(name) ?: return@all false
        if (value.isBlank() || value.any { it.isISOControl() }) return@all false
        when {
            name == "page" -> value.toIntOrNull() in 1..1000
            github -> when (name) {
                "q" -> value.length <= 512
                "per_page" -> value.toIntOrNull() in 1..100
                "sort" -> value.matches(Regex("[a-z-]{1,24}"))
                "order" -> value == "asc" || value == "desc"
                "repository_id" -> base.encodedPath == "/search/labels" && (value.toLongOrNull() ?: 0L) > 0
                else -> false
            }
            else -> when (name) {
                "format" -> value == "json"
                "date" -> yearRange.matches(value)
                "per_page", "mrv", "mrnev" -> value.toIntOrNull() in 1..100
                else -> false
            }
        }
    }
    if (!valid || github && "q" !in url.queryParameterNames) return null
    return url.newBuilder().apply {
        if (worldBank && url.queryParameter("format") == null) addQueryParameter("format", "json")
        if (url.queryParameter("per_page") == null) addQueryParameter("per_page", if (github) "5" else "25")
    }.build()
}

@Singleton
class PublicJsonTools @Inject constructor() : ToolSet {
    private val client by lazy { browserDownloadClient() }

    override val tools = listOf(GitHubReleaseTool { client }, object : Tool("web_read_json", ToolGroup.Browser, Risk.read, false,
        "Read a public HTTPS JSON API as untrusted data. No credentials or fragments. Query allowlist: GitHub public search (q, per_page, page, sort, order) and World Bank v2 country/indicator (format=json, date, per_page, page, mrv, mrnev). Response limit: 64 KiB; request fewer rows with per_page.", {
            string("url", "Public HTTPS JSON endpoint, with supported query parameters where allowed", required = true)
        }) {
        override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
            val url = publicJsonUrl(args.reqStr("url"))
                ?: return ToolResult.error("json_url_unsupported", "Use public HTTPS without credentials or fragments. Query parameters are allowed only for supported GitHub search and World Bank v2 endpoints.")
            return try {
                val data = withTimeoutOrNull(12_000) { client.fetchPublicJson(url) }
                    ?: return ToolResult.error("json_timeout", "The public JSON request timed out.")
                ToolResult.text(data)
            } catch (failure: BrowserFailure) {
                ToolResult.error(failure.code, failure.message.orEmpty())
            }
        }
    })
}

internal fun readPublicJson(response: Response, limit: Long = MAX_JSON_BYTES): String {
    if (response.code != 200) throw BrowserFailure("json_http_error", "The public JSON endpoint returned HTTP ${response.code}.")
    val body = response.body ?: throw BrowserFailure("json_invalid", "The endpoint returned no JSON body.")
    val subtype = body.contentType()?.subtype
    if (subtype != "json" && subtype?.endsWith("+json") != true) {
        throw BrowserFailure("json_wrong_type", "The endpoint did not return a JSON content type.")
    }
    val source = body.source()
    if (body.contentLength() > limit || source.request(limit + 1)) {
        throw BrowserFailure("json_too_large", "The JSON response exceeds " + (limit / 1024) + " KiB. Select a smaller API endpoint.")
    }
    val text = source.readUtf8()
    try {
        Json.parseToJsonElement(text)
    } catch (_: SerializationException) {
        throw BrowserFailure("json_invalid", "The response was not valid JSON.")
    } catch (_: StackOverflowError) {
        throw BrowserFailure("json_invalid", "The JSON response is nested too deeply.")
    }
    return text
}

internal sealed interface JsonReply {
    data class Data(val text: String) : JsonReply
    data class Redirect(val location: String) : JsonReply
}

private suspend fun OkHttpClient.fetchPublicJson(initial: HttpUrl): String {
    var url = initial
    repeat(4) { hop ->
        when (val reply = requestPublicJson(url)) {
            is JsonReply.Data -> return reply.text
            is JsonReply.Redirect -> {
                if (hop == 3) throw BrowserFailure("json_redirect_limit", "The JSON endpoint exceeded the redirect limit.")
                val next = publicJsonUrl(url.resolve(reply.location)?.toString())
                    ?: throw BrowserFailure("json_redirect_blocked", "The JSON endpoint redirected to an unsupported address.")
                if ((url.query != null || next.query != null) && url.host != next.host) {
                    throw BrowserFailure("json_redirect_blocked", "Requests with query parameters cannot redirect to another host.")
                }
                url = next
            }
        }
    }
    error("Unreachable JSON request state")
}

internal suspend fun OkHttpClient.requestPublicJson(url: HttpUrl, limit: Long = MAX_JSON_BYTES): JsonReply = suspendCancellableCoroutine { continuation ->
    val request = Request.Builder().url(url).header("Accept", "application/json").get().build()
    val call = newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    fun networkError() = BrowserFailure("json_network_failed", "The public JSON endpoint could not be reached or read.")
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWith(Result.failure(networkError()))
        }

        override fun onResponse(call: Call, response: Response) {
            continuation.resumeWith(runCatching {
                response.use {
                    if (it.code in listOf(301, 302, 303, 307, 308)) {
                        JsonReply.Redirect(it.header("Location")?.takeIf { value -> value.isNotBlank() && value.length <= 4096 }
                            ?: throw BrowserFailure("json_redirect_blocked", "The JSON redirect did not contain a valid address."))
                    } else JsonReply.Data(readPublicJson(it, limit))
                }
            }.recoverCatching { if (it is IOException) throw networkError() else throw it })
        }
    })
}
