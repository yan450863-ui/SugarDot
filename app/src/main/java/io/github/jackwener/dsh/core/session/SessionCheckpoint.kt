package io.github.jackwener.dsh.core.session

import android.content.Context
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
internal data class SessionCheckpoint(
    val draft: String? = null,
    val queued: List<String> = emptyList(),
    val steers: List<CheckpointSteer> = emptyList(),
    val partial: CheckpointReply? = null,
) {
    fun restoredDraft(events: List<LoggedEvent>): String? =
        (listOfNotNull(draft) + steers.filter { steer ->
            steer.messageId == null || events.none { it.type == "user/message" && it.data.s("id") == steer.messageId }
        }.map { it.text } + queued).filter(String::isNotBlank).joinToString("\n\n").ifBlank { null }

    companion object {
        fun of(live: SessionLive) = SessionCheckpoint(live.restoredDraft, live.queue.map { it.text },
            live.steers.map { CheckpointSteer(it.text, it.messageId) },
            live.assistantPreview?.takeIf { it.text.isNotBlank() }?.let { CheckpointReply(it.turn, it.step, it.text) })
    }
}

@Serializable
internal data class CheckpointSteer(val text: String, val messageId: String?)

@Serializable
internal data class CheckpointReply(val turn: Int, val step: Int, val text: String) {
    fun settled(events: List<LoggedEvent>) = events.any {
        (it.type in setOf("assistant/message", "assistant/attempt", "app/stopped", "app/recovered")) &&
            it.data.i("turn") == turn && it.data.i("step") == step
    }
}

/** A bounded-frequency checkpoint of transient state. The event log remains authoritative. */
@Singleton
class SessionCheckpoints @Inject constructor(@ApplicationContext context: Context) {
    private val directory = File(context.filesDir, "session-checkpoints")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val pending = ConcurrentHashMap<String, SessionCheckpoint>()
    private val mutex = Mutex()
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch {
            for (signal in changes) {
                delay(500)
                mutex.withLock {
                    pending.keys.toList().forEach { id ->
                        val snapshot = pending.remove(id) ?: return@forEach
                        try { write(id, snapshot) }
                        catch (error: Exception) {
                            pending.putIfAbsent(id, snapshot)
                            android.util.Log.w("SessionCheckpoint", "checkpoint unavailable: ${error.javaClass.simpleName}")
                        }
                    }
                }
            }
        }
    }

    internal fun capture(live: SessionLive) {
        pending[live.sessionId] = SessionCheckpoint.of(live)
        changes.trySend(Unit)
    }

    internal suspend fun read(id: String): SessionCheckpoint? = withContext(Dispatchers.IO) {
        mutex.withLock {
            pending[id] ?: runCatching {
                file(id).openRead().bufferedReader().use { json.decodeFromString<SessionCheckpoint>(it.readText()) }
            }.getOrNull()
        }
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock { pending.remove(id); file(id).delete() }
    }

    private fun file(id: String) = AtomicFile(File(directory, WorkspaceFiles.digest(id.toByteArray()) + ".json"))

    private fun write(id: String, checkpoint: SessionCheckpoint) {
        check(directory.isDirectory || directory.mkdirs())
        val target = file(id)
        if (checkpoint == SessionCheckpoint()) { target.delete(); return }
        val output = target.startWrite()
        try {
            output.write(json.encodeToString(checkpoint).toByteArray())
            target.finishWrite(output)
        } catch (error: Throwable) {
            target.failWrite(output)
            throw error
        }
    }
}
