package io.github.jackwener.dsh.core.remote

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Never persist a launch URL, QR or raw RPC response. */
internal class WebInvite private constructor(val root: HttpUrl, val qr: Boolean, val ticket: String) {
    companion object {
        fun parse(input: String): WebInvite? {
            val raw = input.trim()
            if (raw.length !in 1..4096 || !raw.startsWith("https://", true) && !raw.startsWith("http://", true) ||
                raw.any { it.isISOControl() || it.isWhitespace() || it == '\\' }) return null
            val url = raw.toHttpUrlOrNull() ?: return null
            val qr = url.query == "login=qr"
            if (url.querySize != 1 || !qr && url.fragment != null) return null
            val ticket = (if (qr) url.fragment else url.queryParameter("token")) ?: return null
            if (!ticket.matches(Regex("[A-Za-z0-9_-]{43}"))) return null
            val root = url.newBuilder().query(null).fragment(null).build()
            if (!validRoot(root)) return null
            return WebInvite(root, qr, ticket)
        }
        fun validRoot(url: HttpUrl): Boolean {
            if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null ||
                !url.encodedPath.endsWith('/') || url.pathSegments.any { '/' in it || '\\' in it || it.any(Char::isISOControl) }) return false
            // Public IPv6 URLs are a documented DSH Web use case. Cleartext HTTP is allowed only
            // after the pairing UI shows a one-time transport warning.
            return url.scheme == "http" || url.isHttps
        }
    }
}

internal class DshWeb private constructor(val root: HttpUrl, private val cookie: Cookie) {
    private val http = client()
    @Volatile private var closed = false
    fun close() { closed = true; http.dispatcher.cancelAll(); http.connectionPool.evictAll() }
    fun storedLogin() = root.toString() + "\n" + cookie.toString()
    companion object {
        private fun client() = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(24, TimeUnit.SECONDS)
            // Even Retry-After: 0 must not reissue a login, session creation or prompt.
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build() else response
            }.build()

        private suspend fun <T> Call.consume(read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: java.io.IOException) {
                    continuation.resumeWith(Result.failure(e))
                }
                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching { response.use(read) })
                }
            })
        }
        private fun request(url: HttpUrl) = Request.Builder().url(url)
            .header("Origin", url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().removeSuffix("/"))
            .header("Cache-Control", "no-store")
        fun restore(address: String, login: String?): DshWeb {
            val root = address.toHttpUrlOrNull() ?: throw DesktopFailure("locked")
            if (!WebInvite.validRoot(root) || login == null || login.substringBefore('\n') != address) throw DesktopFailure("locked")
            val cookie = Cookie.parse(root, login.substringAfter('\n', "")) ?: throw DesktopFailure("locked")
            if (!cookie.httpOnly || !cookie.matches(root) || cookie.expiresAt <= System.currentTimeMillis()) throw DesktopFailure("locked")
            return DshWeb(root, cookie)
        }
        suspend fun pair(invite: WebInvite): DshWeb = withContext(Dispatchers.IO) {
            val root = invite.root
            val login = if (invite.qr) request(root.newBuilder().addQueryParameter("login", "qr").build())
                .post(invite.ticket.toRequestBody("text/plain".toMediaType()))
            else request(root.newBuilder().addQueryParameter("token", invite.ticket).build())
            val cookie = client().newCall(login.build()).consume { response ->
                if (response.code in listOf(400,401,403,410)) throw DesktopFailure("locked")
                if (invite.qr && response.code != 204 || !invite.qr && response.code !in listOf(302,303)) throw DesktopFailure("unsupported")
                Cookie.parseAll(root, response.headers).singleOrNull { it.httpOnly && it.matches(root) && it.expiresAt > System.currentTimeMillis() }
                    ?: throw DesktopFailure("locked")
            }
            currentCoroutineContext().ensureActive()
            DshWeb(root, cookie).also { client ->
                try { client.list() } catch (failure: Exception) { client.close(); throw failure }
            }
        }
    }
    private suspend fun rpc(method: String, input: JsonObject): JsonObject {
        currentCoroutineContext().ensureActive()
        if (closed) throw DesktopFailure("offline")
        if (cookie.expiresAt <= System.currentTimeMillis()) throw DesktopFailure("locked")
        val endpoint = "session/" + method
        val id = UUID.randomUUID().toString()
        val body = buildJsonObject {
            put("type", "client-request"); put("rpcId", id); put("method", endpoint)
            putJsonObject("payload") { putJsonObject("args") { put(if (method == "list") "_request" else "request", input) } }
        }
        val url = root.newBuilder().addPathSegments("api/" + endpoint).build()
        val call = http.newCall(request(url).header("Cookie", cookie.name + "=" + cookie.value)
            .post(body.toString().toRequestBody(("application/" + "json").toMediaType())).build())
        val envelope = call.consume { response ->
            if (response.code in listOf(401,403) || response.isRedirect) throw DesktopFailure("locked")
            if (!response.isSuccessful) throw java.io.IOException("DSH Web")
            val source = response.body?.source() ?: throw DesktopFailure("unsupported")
            if (source.request(12L * 1024 * 1024 + 1)) throw DesktopFailure("too_large")
            Json.parseToJsonElement(source.readUtf8()).jsonObject
        }
        currentCoroutineContext().ensureActive()
        if (closed) throw DesktopFailure("offline")
        if (envelope.str("type") != "server-response" || envelope.str("rpcId") != id) throw java.io.IOException("DSH Web response")
        val result = envelope["result"]?.jsonObject ?: throw DesktopFailure("unsupported")
        if (result["ok"] != JsonPrimitive(true)) {
            val code = (result["error"] as? JsonObject)?.str("code").orEmpty()
            throw DesktopFailure(when {
                code.contains("denied") || code.contains("not-found") || code.contains("hidden") -> "hidden"
                code.contains("busy") -> "busy"
                code.contains("model") || code.contains("provider") -> "model"
                else -> "unsupported"
            })
        }
        return result["value"] as? JsonObject ?: throw DesktopFailure("unsupported")
    }

    suspend fun list(): List<DesktopRow> = webRows(rpc("list", buildJsonObject {}))
    suspend fun dispatch(action: String, id: String?, params: JsonObject): DesktopReply {
        if (action == "list") return DesktopReply(sessions = list())
        if (action == "create") return DesktopReply(id = rpc("create", buildJsonObject {}).str("sessionId") ?: throw DesktopFailure("uncertain"))
        val row = list().firstOrNull { it.id == id } ?: throw DesktopFailure("hidden")
        return when (action) {
            "status", "read" -> {
                val page = rpc("events", buildJsonObject {
                    putJsonObject("address") { put("kind", "session"); put("sessionId", row.id) }
                    put("maxMessages", if (action == "status") 1 else 40)
                    params["before"]?.let { put("beforeSeq", it) }
                })
                val cursor = page["cursor"]?.jsonPrimitive?.longOrNull ?: throw DesktopFailure("unsupported")
                if (action == "status") DesktopReply(running = row.running, cursor = cursor)
                else webHistory(page, row.running, cursor)
            }
            "interrupt" -> {
                if (!row.running) return DesktopReply(accepted = false)
                val result = rpc("cancel", buildJsonObject { put("sessionId", row.id) })
                if (result["accepted"] != JsonPrimitive(true)) throw DesktopFailure("uncertain")
                DesktopReply(accepted = true)
            }
            "send" -> {
                if (row.running) throw DesktopFailure("busy")
                val text = params.str("text")?.takeIf { it.isNotBlank() && it.length <= 32000 } ?: throw DesktopFailure("unsupported")
                val requestId = params.str("requestId") ?: throw DesktopFailure("unsupported")
                val result = rpc("prompt", buildJsonObject {
                    put("sessionId", row.id); put("requestId", requestId); put("mode", "queue")
                    putJsonArray("content") { addJsonObject { put("type", "text"); put("text", text) } }
                })
                if (result["accepted"] != JsonPrimitive(true)) throw DesktopFailure("uncertain")
                DesktopReply(accepted = true)
            }
            else -> throw DesktopFailure("unsupported")
        }
    }
}

private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
internal fun webRows(value: JsonObject): List<DesktopRow> {
    val items = value["items"] as? JsonArray ?: throw DesktopFailure("unsupported")
    return items.mapNotNull { item ->
        val row = item.jsonObject
        if (row.str("origin") in setOf("side", "subagent") || row.str("parentSessionId") != null || row.str("archived") == "true") return@mapNotNull null
        val id = row.str("sessionId")?.takeIf { it.isNotBlank() } ?: throw DesktopFailure("unsupported")
        val projections = (row["projections"] as? JsonObject)?.get("values") as? JsonObject
        DesktopRow(id, (projections?.str("title") ?: row.str("title")).orEmpty().take(200), row.str("cwd") ?: "DSH Web",
            row.str("running") == "true", row.str("updatedAt")?.toLongOrNull() ?: 0)
    }
}

internal fun webHistory(page: JsonObject, running: Boolean, cursor: Long): DesktopReply {
    val records = page["records"] as? JsonArray ?: throw DesktopFailure("unsupported")
    if (records.size > 50_000) throw DesktopFailure("too_large")
    val first = records.firstNotNullOfOrNull { (it.jsonObject["event"] as? JsonObject)?.str("seq")?.toLongOrNull() }
    val messages = records.mapNotNull { record ->
        val event = record.jsonObject["event"] as? JsonObject ?: return@mapNotNull null
        if (event["surfaceOp"] is JsonObject) return@mapNotNull null
        val seq = event.str("seq")?.toLongOrNull() ?: return@mapNotNull null
        val data = event["data"] as? JsonObject ?: return@mapNotNull null
        val role = when (event.str("type")) {
            "user/message" -> if ((data["source"] as? JsonObject)?.str("kind") == "user") "user" else return@mapNotNull null
            "assistant/message" -> "assistant"
            else -> return@mapNotNull null
        }
        val blocks = (if (role == "user") data else data["message"] as? JsonObject)?.get("content") as? JsonArray ?: return@mapNotNull null
        val text = blocks.joinToString("") { block ->
            val part = block.jsonObject
            when (part.str("type")) {
                "text" -> part.str("text").orEmpty()
                "image", "file" -> "[" + part.str("type") + "]"
                else -> ""
            }
        }
        if (text.isBlank()) null else DesktopMessage(seq, role, text)
    }
    return DesktopReply(messages = messages, running = running, cursor = cursor, webBefore = first,
        more = first != null && first > 0 && page["hasMore"] == JsonPrimitive(true))
}
