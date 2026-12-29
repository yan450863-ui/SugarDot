package io.github.jackwener.dsh.core.remote

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

/** One explicit endpoint per local chat. Never switch workspace or accept a remote thread from the model. */
internal class PeerLinks(private val remotes: RemoteEngines) {
    internal class Link(val host: RemoteHost, val agent: String, val mode: String, val room: String = UUID.randomUUID().toString()) {
        val title get() = "${host.displayName} · $agent"
        var phoneTools = false
            internal set
        val seen = ConcurrentHashMap.newKeySet<String>()
    }
    private val active = MutableStateFlow<Map<String, Link>>(emptyMap())
    val links = active.asStateFlow()
    private val locks = Array(16) { Mutex() }
    private fun lock(id: String) = locks[id.hashCode() and 15]
    private val pending = ConcurrentHashMap<String, Link>()
    private suspend fun rpc(link: Link, op: String, args: JsonObject = JsonObject(emptyMap()), connect: Boolean = false): JsonObject? {
        val engine = remotes.engine(link.host.id)
        if (!engine.matchesPeer(link.host)) return null
        return try {
            withTimeoutOrNull(45000L) {
                val peer = if (connect) engine.sdk() else engine.sdkIfReady() ?: return@withTimeoutOrNull null
                val state = engine.state.value as? RemoteState.Connected ?: return@withTimeoutOrNull null
                if (!state.desktop) return@withTimeoutOrNull null
                val result = peer.request("desktop/coop", buildJsonObject {
                    put("mode", link.mode); put("room", link.room); put("agent", link.agent); put("op", op)
                    if (op == "link" && link.mode == "mcp") put("phoneTools",1)
                    val keys = if (op == "phone_check" || op == "phone_done") listOf("claim","request","state","text")
                        else listOf("pin", "after", "request", "text", "task")
                    for (key in keys) args[key]?.let { put(key, it) }
                })
                (result as? JsonObject)?.takeIf { engine.sdkIfReady() === peer }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        finally { engine.scheduleIdleShutdown() }
    }
    suspend fun link(id: String, host: RemoteHost, agent: String, pin: String): Boolean = lock(id).withLock {
        if (!host.desktopBridge || (host.coopOnly && pin.isEmpty()) || id in active.value || !agent.matches(Regex("[A-Za-z0-9_-]{1,32}"))) return@withLock false
        val link = Link(host, agent, if (pin.isEmpty()) "native" else "mcp")
        pending[id] = link
        try {
            val r = rpc(link, "link", buildJsonObject { if (pin.isNotEmpty()) put("pin", pin) }, true)
            if (r?.get("linked") != JsonPrimitive(true) || pending[id] !== link) return@withLock false
            link.phoneTools = link.mode == "mcp" && r["phoneTools"] == JsonPrimitive(1)
            active.update { it + (id to link) }
            true
        } finally { pending.remove(id, link) }
    }
    fun forgetHost(hostId: String) {
        pending.forEach { (id, link) -> if (link.host.id == hostId) pending.remove(id, link) }
        active.update { links -> links.filterValues { it.host.id != hostId } }
    }
    fun forget(id: String): Link? {
        pending.remove(id)
        val old = active.value[id] ?: return null
        active.update { if (it[id] === old) it - id else it }
        return old
    }
    suspend fun inspect(id: String, link: Link): String = lock(id).withLock {
        if (active.value[id] !== link) return@withLock "本次协作已断开"
        val info = rpc(link, "info") ?: return@withLock "连接不可用，请重新绑定"
        when {
            info["linked"] != JsonPrimitive(true) -> "授权不可用，请断开后重新绑定"
            link.mode == "mcp" && info["client"] == JsonNull -> "手机已绑定，等待 MCP 客户端"
            else -> "协作通道可用，任务进度请在对话中查询"
        }
    }
    suspend fun close(id: String) { forget(id)?.let { rpc(it, "close") } }
    suspend fun exchange(id: String, link: Link, op: String, args: JsonObject): String? = lock(id).withLock {
        if (active.value[id] !== link || op !in setOf("info","read","task","send","cancel")) return@withLock null
        val response = rpc(link, op, args) ?: return@withLock null
        if (active.value[id] !== link) return@withLock null
        buildJsonObject {
            put("peer", link.title); put("mode", link.mode); put("untrustedPeerData", response)
        }.toString()
    }
    suspend fun nextPhoneCall(id: String, link: Link): PeerCall? {
        if (!link.phoneTools || active.value[id] !== link || link.seen.size >= 64) return null
        val result = rpc(link,"phone_next") ?: return null
        if (result["error"] == JsonPrimitive("offline") || result["error"] == JsonPrimitive("locked")) {
            active.update { if (it[id] === link) it - id else it }
            return null
        }
        if (result["pending"] != JsonPrimitive(true) || active.value[id] !== link) return null
        val call = runCatching { Json.decodeFromJsonElement<PeerCall>(result).checked() }.getOrNull() ?: return null
        return call.takeIf { link.seen.add(it.request) }
    }
    suspend fun verifyCall(id: String, link: Link, call: PeerCall): Boolean =
        active.value[id] === link && rpc(link,"phone_check",call.response())?.get("active") == JsonPrimitive(true) &&
            active.value[id] === link
    suspend fun finishCall(id: String, link: Link, call: PeerCall, result: PeerResult) {
        if (active.value[id] === link) rpc(link,"phone_done",call.response(result))
    }
}
