package io.github.jackwener.dsh.core.remote

import android.content.Context
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

internal class PhoneModels(context: Context) {
    private val prefs = context.getSharedPreferences("remote-phone-models", Context.MODE_PRIVATE)
    private fun key(host: String, id: String) = "${host.length}:$host$id"
    fun choice(host: String, id: String): DesktopModel? = prefs.getString(key(host, id), null)?.let {
        Json.decodeFromString(DesktopModel.serializer(), it)
    }
    fun forget(host: String, id: String) { prefs.edit().remove(key(host, id)).apply() }
    fun save(host: String, id: String, model: DesktopModel) {
        prefs.edit().putString(key(host, id), Json.encodeToString(DesktopModel.serializer(), model.copy(efforts = emptyList()))).apply()
    }
}

private val phoneJson = Json { ignoreUnknownKeys = true }
internal suspend fun RemoteEngine.phoneCatalog(connection: RemoteState.Connected): DesktopReply {
    val peer = sdkIfReady() ?: throw DesktopFailure("offline")
    if (!connection.phoneModels || state.value != connection) throw DesktopFailure("offline")
    scheduleIdleShutdown()
    val response = withTimeoutOrNull(30000) { peer.request("phone/models", buildJsonObject {}) } ?: throw DesktopFailure("offline")
    if (sdkIfReady() !== peer) throw DesktopFailure("offline")
    val reply = phoneJson.decodeFromJsonElement<DesktopReply>(response)
    reply.error?.let { throw DesktopFailure(it) }
    return reply.copy(models = reply.models.filterNot { it.stale })
}

internal suspend fun confirmPhoneModel(id: String, choice: DesktopModel, call: suspend (String, JsonObject) -> JsonElement) {
    val response = withTimeoutOrNull(30000) {
        call("phone/select", buildJsonObject {
            put("sessionId", id); put("provider", choice.provider); put("model", choice.model); put("effort", choice.effort)
        })
    } ?: throw DesktopFailure("offline")
    val reply = phoneJson.decodeFromJsonElement<DesktopReply>(response)
    reply.error?.let { throw DesktopFailure(it) }
    val actual = reply.selected
    if (actual == null || actual.provider != choice.provider || actual.model != choice.model || actual.effort != choice.effort)
        throw DesktopFailure("model")
}

internal fun supportsPhoneModels(caps: JsonObject?) = caps?.get("sugarDotPhoneModels") == JsonPrimitive(1)
