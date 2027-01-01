package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.session.Usage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put

@Serializable
internal data class DesktopRow(val id: String, val title: String, val project: String, val running: Boolean, val updated: Long, val assistant: String = "dsh", val projectId: String = "")

// The v2 multiplexer adds a source prefix. The Android header already names the source.
internal fun DesktopRow.withoutBridgePrefix(): DesktopRow = if (assistant == "dsh")
    copy(project = project.removePrefix("DSH · ")) else this

@Serializable
internal data class DesktopMessage(val seq: Long, val role: String, val text: String, val stats: DesktopStats? = null,
                                  val itemId: String? = null, val turnId: String? = null,
                                  val phase: String? = null, val tool: DesktopTool? = null, val attachments: List<DesktopFile> = emptyList())

@Serializable
internal data class DesktopTool(val kind: String, val status: String, val title: String = "",
    val detail: String = "", val output: String = "", val exit: Int? = null, val ms: Long? = null)

@Serializable
internal data class DesktopLive(val id: String, val turn: String, val item: String, val text: String, val phase: String? = null)

internal fun DesktopReply.withLive(frame: DesktopLive?): DesktopReply {
    if (!running || frame == null || frame.turn != liveTurn || frame.text.isBlank()) return this
    val index = messages.indexOfLast { it.itemId == frame.item }
    if (index >= 0) {
        val old = messages[index]
        if (old.role != "assistant" || old.turnId != null && old.turnId != frame.turn ||
            old.text.length >= frame.text.length) return this
        return copy(messages = messages.toMutableList().apply {
            this[index] = old.copy(text = frame.text, phase = old.phase ?: frame.phase)
        })
    }
    val last = messages.lastOrNull() ?: return this
    return copy(messages = messages + DesktopMessage(last.seq + 1, "assistant", frame.text,
        itemId = frame.item, turnId = frame.turn, phase = frame.phase))
}

@Serializable
internal data class DesktopUsage(
    val uncached: Long = 0, val output: Long = 0, val read: Long = 0, val write: Long = 0, val reasoning: Long = 0,
    val reportedInput: Long = 0, val missing: Int = 0, val writtenReports: Int = 0,
) {
    fun asUsage() = Usage(uncached, output, read, reasoning, write, cacheReported = reportedInput > 0,
        cacheWriteReported = writtenReports > 0, cacheReportedInput = reportedInput, missingCacheReports = missing)
}

@Serializable
internal data class DesktopStats(
    val usage: DesktopUsage, val start: Long? = null, val end: Long? = null, val latency: Long? = null,
    val timed: Long = 0, val ms: Long = 0, val estimated: Boolean = false, val partial: Boolean = false,
    val calls: Int = 0, val tools: Int = 0,
)

@Serializable
internal data class DesktopRouteIssue(val code: String? = null, val status: Int? = null,
    val retry: Int? = null, val limit: Int? = null, val started: Boolean = false)

@Serializable
internal data class DesktopMetrics(
    val usage: DesktopUsage = DesktopUsage(), val turns: Int? = null, val calls: Int? = null,
    val tools: Int? = null, val compactions: Int? = null, val tasks: Int? = null, val done: Int? = null,
    val contextTokens: Long? = null, val window: Long? = null, val estimated: Boolean = false,
    val parts: Map<String, Long> = emptyMap(),
    val days: List<DesktopDay> = emptyList(), val route: DesktopModel? = null, val result: String? = null,
    val issue: DesktopRouteIssue? = null, val turnStart: Long? = null, val turnEnd: Long? = null,
)

@Serializable
internal data class DesktopDay(val day: String, val input: Long, val output: Long, val calls: Long, val partial: Boolean = false)

@Serializable
internal data class DesktopPermissions(val current: String, val options: List<String> = emptyList(), val writable: Boolean = false,
                                      val codex: Boolean = false, val applied: String? = null, val requestAccess: Boolean = false, val persistent: Boolean = false)

@Serializable
internal data class DesktopFile(val name: String, val kind: String, val size: Long = 0, val path: String? = null)

@Serializable
internal data class DesktopDocument(val kind: String, val content: String, val truncated: Boolean = false)

@Serializable
internal data class DesktopEffort(val id: String, val name: String)

@Serializable
internal data class DesktopModel(
    val provider: String, val model: String, val name: String = model, val effort: String = "",
    val efforts: List<DesktopEffort> = emptyList(), val stale: Boolean = false,
    val providerName: String = "", val window: Long? = null, val defaultEffort: String = "",
)

@Serializable
internal data class DesktopApproval(
    val key: String, val kind: String, val detail: String, val cwd: String,
    val reason: String = "", val network: String = "", val grantRoot: String = "", val session: Boolean = false,
)

@Serializable
internal data class DesktopReply(
    val activeTools: List<DesktopTool> = emptyList(), val uploadAllowed: Boolean? = null,
    val uploadId: String? = null, val uploadPath: String? = null, val offset: Long? = null,
    val liveTurn: String? = null, val failure: String? = null,
    val attached: Boolean? = null, val interruptible: Boolean = false,
    val fullAllowed: Boolean? = null,
    val approval: DesktopApproval? = null,
    val error: String? = null, val dsh: Boolean = false, val codex: Boolean = false, val version: Int = 0,
    val sessions: List<DesktopRow> = emptyList(), val next: Int? = null, val id: String? = null,
    val messages: List<DesktopMessage> = emptyList(), val more: Boolean = false,
    val webBefore: Long? = null, val cursor: Long? = null, val running: Boolean = false, val accepted: Boolean = false,
    val models: List<DesktopModel> = emptyList(), val selected: DesktopModel? = null,
    val commands: List<String> = emptyList(),
    val summary: DesktopMetrics? = null,
    val permissions: DesktopPermissions? = null, val preview: String? = null, val folder: String? = null,
    val filesAllowed: Boolean? = null, val controlsAllowed: Boolean? = null,
    val downloads: Boolean = false, val drives: Boolean = false,
    val files: List<DesktopFile> = emptyList(), val document: DesktopDocument? = null, val limited: Boolean = false,
)

internal class DesktopFailure(val reason: String) : Exception(reason)

// Workspace and inbox support are negotiated separately from optional usage data.
internal fun JsonObjectBuilder.desktopReadFeatures(metrics: Boolean) {
    put("tools", 1)
    put("workspace", 1)
    if (metrics) {
        put("metrics", 1)
        put("zone", java.time.ZoneId.systemDefault().id)
    }
}

internal fun DesktopReply.uploadIssue(): String? = when {
    uploadAllowed == null -> "upload_unsupported"
    !uploadAllowed -> "inbox_denied"
    else -> null
}

internal class DesktopChat(private val engine: RemoteEngine, private val connection: RemoteState.Connected) {
    val assistants get() = connection.assistants
    suspend fun listen(id: String, receive: (DesktopLive) -> Unit) {
        engine.desktopLive.collect { (generation, data) ->
            if (generation == connection.generation && engine.state.value == connection) {
                val frame = runCatching { json.decodeFromJsonElement<DesktopLive>(data) }.getOrNull()
                if (frame?.id == id) receive(frame)
            }
        }
    }
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun request(action: String, id: String? = null, params: JsonObjectBuilder.() -> Unit = {}): DesktopReply =
        withContext(Dispatchers.IO) {
            if (connection.web) {
                val web = engine.webClient ?: throw DesktopFailure("offline")
                if (engine.state.value != connection) throw DesktopFailure("offline")
                engine.scheduleIdleShutdown()
                val result = try { web.dispatch(action, id, buildJsonObject(params)) }
                catch (e: DesktopFailure) {
                    if (e.reason == "locked") engine.webExpired(web)
                    throw e
                }
                if (engine.webClient !== web || engine.state.value != connection) throw DesktopFailure("offline")
                return@withContext result
            }
            val response = desktopRequest(action, id, params)
            val reply = json.decodeFromJsonElement<DesktopReply>(response)
            reply.error?.let { throw DesktopFailure(it) }
            reply
        }

    private suspend fun desktopRequest(action: String, id: String?, params: JsonObjectBuilder.() -> Unit): kotlinx.serialization.json.JsonObject {
        val peer = engine.sdkIfReady() ?: throw DesktopFailure("offline")
        if (!connection.desktop || engine.state.value != connection) throw DesktopFailure("offline")
        engine.scheduleIdleShutdown()
        val response = withTimeout(if (action in listOf("execute", "send", "attach")) 180_000L else 45_000L) {
            peer.request("desktop/$action", buildJsonObject {
                if (id != null) put("id", id)
                if (action == "read") desktopReadFeatures(connection.metrics)
                params()
            })
        }
        if (engine.sdkIfReady() !== peer) throw DesktopFailure("offline")
        return response.jsonObject
    }

    suspend fun download(id: String, path: String, output: java.io.OutputStream, previewOnly: Boolean = false, progress: (Long,Long) -> Unit) {
        val transfer = java.util.UUID.randomUUID().toString()
        val reader = LanTransfer { op, args ->
            desktopRequest(if (op == "lan/fetch") "fileFetch" else "fileNext", id) {
                put("transfer", transfer)
                if (previewOnly) put("previewOnly", 1)
                args.forEach { (name, value) -> put(name, value) }
            }
        }
        try {
            reader.readFile(path, output, if (previewOnly) 64L * 1024 * 1024 else Long.MAX_VALUE, progress)
        } catch (e: Exception) {
            withContext(kotlinx.coroutines.NonCancellable) {
                kotlinx.coroutines.withTimeoutOrNull(1500) {
                    runCatching { desktopRequest("fileCancel", id) { put("transfer", transfer); if (previewOnly) put("previewOnly", 1) } }
                }
            }
            throw e
        }
    }
}

/** The request identity survives a transport change, but never silently resends a prompt. */
internal data class DesktopUpload(val uri: String, val name: String, val size: Long, val receipt: String? = null,
                                  val path: String? = null, val image: Boolean = false)

internal data class DesktopDraft(val text: String = "", val requestId: String? = null, val file: DesktopUpload? = null) {
    fun attach(selection: DesktopUpload?) = copy(file = selection, requestId = null)
    fun edit(value: String) = if (value.trim() == text.trim()) copy(text = value) else copy(text = value, requestId = null)
    fun submitting() = if (requestId != null) this else copy(requestId = java.util.UUID.randomUUID().toString())
}

internal fun DesktopReply.mergePage(page: DesktopReply, older: Boolean): DesktopReply {
    if (older) return copy(messages = (page.messages + messages).distinctBy { it.seq }, more = page.more, webBefore = page.webBefore)
    val first = page.messages.firstOrNull()?.seq ?: return page
    // A busy desktop may have produced more than one page while the phone was away.
    // Never splice the old page onto a disjoint tail and hide the gap from the user.
    if (!page.more || messages.none { it.seq == first }) return page
    val prefix = messages.takeWhile { it.seq < first }
    return if (prefix.isEmpty()) page else page.copy(messages = prefix + page.messages, more = more, webBefore = webBefore)
}
