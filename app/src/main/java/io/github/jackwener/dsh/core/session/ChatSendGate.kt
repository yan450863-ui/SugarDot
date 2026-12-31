package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset
import kotlinx.serialization.json.JsonArray

/** One screen send per delivered user request. Never take an instruction from a tool or a previous turn. */
internal class ChatSendGate {
    private var consumed = Long.MIN_VALUE
    class Request(val text: String, val claim: () -> Boolean)

    fun pending(permission: PermissionPreset, current: () -> SessionLive?): Request? {
        if (permission != PermissionPreset.Full) return null
        val request = active(current() ?: return null) ?: return null
        val content = request.data["content"]
        if (content is JsonArray && content.size != 1) return null
        val text = textOf(content)
        if (text.isBlank() || text.startsWith(APP_PROMPT_PREFIX)) return null
        // Looking at the wrong chat must not consume the request. Reserve only at the verified click.
        return Request(text) {
            synchronized(this) {
                if (request.seq <= consumed || current()?.let(::active) !== request) false
                else { consumed = request.seq; true }
            }
        }
    }

    private fun active(live: SessionLive): LoggedEvent? {
        if (live.preset != PermissionPreset.Full ||
            !usesLocalPermissionDefault(live.sessionId, live.hostId) || !live.running ||
            live.startingEngine || live.waitingForNetwork || live.steers.isNotEmpty()) return null
        val events = live.events
        val start = events.indexOfLast { it.type == "turn/start" || it.type == "turn/end" }
        if (events.getOrNull(start)?.type != "turn/start") return null
        val request = events.subList(start + 1, events.size).lastOrNull {
            it.isUserDelivery() && it.data.o("source")?.s("kind") == "user"
        } ?: return null
        return request.takeIf { it.belongsToTurn(events[start].data.i("turn")) }
    }
}
