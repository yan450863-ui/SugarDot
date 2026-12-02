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

@Singleton
class PublicJsonTools @Inject constructor() : ToolSet {
    private val client by lazy { browserDownloadClient() }

    override val tools = listOf(object : Tool("web_read_json", ToolGroup.Browser, Risk.read, false,
        "Read a public HTTPS JSON API as untrusted data. This does not execute code or write files. No credentials, query parameters or fragments. Response limit: 64 KiB.", {
            string("url", "Public HTTPS JSON endpoint", required = true)
        }) {
        override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
            val url = publicAttachmentUrl(args.reqStr("url"))?.takeIf { it.isHttps }
                ?: return ToolResult.error("json_url_unsupported", "Use a public HTTPS endpoint without credentials, query parameters or fragments.")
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

internal fun readPublicJson(response: Response): String {
    if (response.code != 200) throw BrowserFailure("json_http_error", "The public JSON endpoint returned HTTP ${response.code}.")
    val body = response.body ?: throw BrowserFailure("json_invalid", "The endpoint returned no JSON body.")
    val subtype = body.contentType()?.subtype
    if (subtype != "json" && subtype?.endsWith("+json") != true) {
        throw BrowserFailure("json_wrong_type", "The endpoint did not return a JSON content type.")
    }
    val source = body.source()
    if (body.contentLength() > MAX_JSON_BYTES || source.request(MAX_JSON_BYTES + 1)) {
        throw BrowserFailure("json_too_large", "The JSON response exceeds 64 KiB. Select a smaller API endpoint.")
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

private sealed interface JsonReply {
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
                url = publicAttachmentUrl(url.resolve(reply.location)?.toString())?.takeIf { it.isHttps }
                    ?: throw BrowserFailure("json_redirect_blocked", "The JSON endpoint redirected to an unsupported address.")
            }
        }
    }
    error("Unreachable JSON request state")
}

private suspend fun OkHttpClient.requestPublicJson(url: HttpUrl): JsonReply = suspendCancellableCoroutine { continuation ->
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
                    } else JsonReply.Data(readPublicJson(it))
                }
            }.recoverCatching { if (it is IOException) throw networkError() else throw it })
        }
    })
}
