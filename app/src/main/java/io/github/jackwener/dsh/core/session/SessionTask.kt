package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.data.EventEntity
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject

enum class TaskPhase { Running, Waiting, Offline, Complete, Interrupted, Failed }

data class SessionTask(val session: SessionEntity, val phase: TaskPhase, val updatedAt: Long, val endSequence: Long? = null,
    val paused: Boolean = false, val queued: Int = 0, val agents: Int = 0, val startedAt: Long? = null,
    val turn: Long? = null)

internal fun EventEntity.isPausedTask() = type == "app/stopped" && runCatching {
    (RpcJson.parseToJsonElement(json) as JsonObject)["paused"] == kotlinx.serialization.json.JsonPrimitive(true)
}.getOrDefault(false)

internal fun taskPhase(live: SessionLive): TaskPhase? = when (sessionActivity(live).kind) {
    SessionActivityKind.Idle -> null
    SessionActivityKind.Offline -> TaskPhase.Offline
    SessionActivityKind.Unlock, SessionActivityKind.Takeover, SessionActivityKind.Approval, SessionActivityKind.Question -> TaskPhase.Waiting
    else -> TaskPhase.Running
}

internal fun EventEntity.taskData() = runCatching { RpcJson.parseToJsonElement(json) as JsonObject }.getOrNull()

internal fun taskPhase(event: EventEntity, data: JsonObject? = event.taskData()): TaskPhase {
    return when (event.type) {
        "app/stopped" -> TaskPhase.Interrupted
        "app/error" -> if (data?.s("kind") == "engine_lost") TaskPhase.Interrupted else TaskPhase.Failed
        "turn/end" -> when (data?.o("reason")?.s("kind")) {
            "completed" -> TaskPhase.Complete
            "error" -> TaskPhase.Failed
            else -> TaskPhase.Interrupted
        }
        else -> TaskPhase.Interrupted
    }
}
