package io.github.jackwener.dsh.core.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put

@Serializable
internal data class DesktopRow(val id: String, val title: String, val project: String, val running: Boolean, val updated: Long, val assistant: String = "dsh")

@Serializable
internal data class DesktopMessage(val seq: Long, val role: String, val text: String)

@Serializable
internal data class DesktopEffort(val id: String, val name: String)

@Serializable
internal data class DesktopModel(
    val provider: String, val model: String, val name: String = model, val effort: String = "",
    val efforts: List<DesktopEffort> = emptyList(), val stale: Boolean = false,
)

@Serializable
internal data class DesktopReply(
    val error: String? = null, val dsh: Boolean = false, val codex: Boolean = false, val version: Int = 0,
    val sessions: List<DesktopRow> = emptyList(), val next: Int? = null, val id: String? = null,
    val messages: List<DesktopMessage> = emptyList(), val more: Boolean = false,
    val cursor: Long? = null, val running: Boolean = false, val accepted: Boolean = false,
    val models: List<DesktopModel> = emptyList(), val selected: DesktopModel? = null,
    val commands: List<String> = emptyList(),
)

internal class DesktopFailure(val reason: String) : Exception(reason)

internal class DesktopChat(private val engine: RemoteEngine, private val connection: RemoteState.Connected) {
    val assistants get() = connection.assistants
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun request(action: String, id: String? = null, params: JsonObjectBuilder.() -> Unit = {}): DesktopReply =
        withContext(Dispatchers.IO) {
            val peer = engine.sdkIfReady() ?: throw DesktopFailure("offline")
            if (!connection.desktop || engine.state.value != connection) throw DesktopFailure("offline")
            engine.scheduleIdleShutdown()
            val response = withTimeout(if (action == "execute") 180_000L else 45_000L) {
                peer.request("desktop/$action", buildJsonObject {
                    if (id != null) put("id", id)
                    params()
                })
            }
            if (engine.sdkIfReady() !== peer) throw DesktopFailure("offline")
            val reply = json.decodeFromJsonElement<DesktopReply>(response)
            reply.error?.let { throw DesktopFailure(it) }
            reply
        }
}
