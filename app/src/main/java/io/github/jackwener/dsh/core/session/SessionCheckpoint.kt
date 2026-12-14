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
    // Only SDK events have non-negative, generation-adjusted sequence numbers. Null is a pre-4.0
    // checkpoint: without a boundary a historical message with identical text proves nothing.
    val throughSeq: Long? = null,
) {
    fun restoredDraft(events: List<LoggedEvent>): String? {
        if (draft == null && queued.isEmpty() && steers.isEmpty()) return null
        val accepted = steers.mapNotNullTo(hashSetOf()) { it.messageId }
        val delivered = hashSetOf<String>()
        val receipts = mutableMapOf<String, ArrayDeque<Long>>()
        val earliest = steers.mapNotNull { it.afterSeq }.minOrNull() ?: throughSeq
        for (e in events) {
            if (!e.isUserDelivery()) continue
            val id = e.data.s("id")
            // An acknowledged steer owns this receipt even if another queued text is identical.
            if (id != null && (!delivered.add(id) || id in accepted)) continue
            if (earliest == null || e.seq <= earliest) continue
            val text = textOf(e.data["content"]).trim()
            if (text.isBlank() || text.startsWith(APP_PROMPT_PREFIX)) continue
            receipts.getOrPut(text) { ArrayDeque() }.addLast(e.seq)
        }
        fun unsent(text: String, after: Long?): Boolean {
            val matches = receipts[text.trim()] ?: return true
            if (after == null) return true
            val index = matches.indexOfFirst { it > after }
            if (index < 0) return true
            matches.removeAt(index)
            return false
        }
        // The composer receives plain text only. Never dispatch inputs or turn a saved approval
        // or browser selection into a new task. Consume one matching receipt per pending message.
        return buildList {
            if (draft != null && unsent(draft, throughSeq)) add(draft)
            for (steer in steers) {
                if (steer.messageId != null) {
                    if (steer.messageId !in delivered) add(steer.text)
                } else if (unsent(steer.text, steer.afterSeq ?: throughSeq)) add(steer.text)
            }
            for (text in queued) if (unsent(text, throughSeq)) add(text)
        }.filter(String::isNotBlank).joinToString("\n\n").ifBlank { null }
    }

    companion object {
        fun of(live: SessionLive, steerStarts: Map<String, Long> = emptyMap()): SessionCheckpoint {
            val partial = live.assistantPreview?.takeIf { it.text.isNotBlank() }?.let {
                CheckpointReply(it.turn, it.step, it.text, live.events.lastOrNull { e -> e.type == "turn/start" }?.seq,
                    live.events.lastSdkSeq())
            }
            val hasInput = live.restoredDraft != null || live.queue.isNotEmpty() || live.steers.isNotEmpty()
            return SessionCheckpoint(live.restoredDraft, live.queue.map { it.text },
                live.steers.map { CheckpointSteer(it.text, it.messageId, steerStarts[it.id]) }, partial,
                if (hasInput) live.events.lastSdkSeq() else null)
        }
    }
}

private fun List<LoggedEvent>.lastSdkSeq() = lastOrNull { it.seq >= 0 }?.seq ?: -1L

@Serializable
internal data class CheckpointSteer(val text: String, val messageId: String?, val afterSeq: Long? = null)

@Serializable
internal data class CheckpointReply(
    val turn: Int, val step: Int, val text: String,
    val turnStartSeq: Long? = null, val throughSeq: Long? = null,
) {
    fun settled(events: List<LoggedEvent>): Boolean {
        if (text.isBlank()) return true
        val start = events.indexOfLast { it.type == "turn/start" }
        if (start < 0 || events[start].data.i("turn") != turn) return true
        if (turnStartSeq != null && events[start].seq != turnStartSeq) return true
        for (index in start + 1 until events.size) {
            val e = events[index]
            if (e.isReplacement() || !e.belongsToTurn(turn)) continue
            when (e.type) {
                "turn/end", "app/stopped", TURN_OUTCOME -> return true
                "assistant/attempt" -> {
                    // A failed request can be retried at the same step. Its old failure cannot
                    // settle a preview that first appeared after that failure.
                    if (throughSeq != null && e.seq <= throughSeq) continue
                    if ((e.data.i("step") ?: -1) >= step) return true
                }
                "assistant/message", "app/recovered" -> if ((e.data.i("step") ?: -1) >= step) return true
            }
        }
        return false
    }
}

/** A bounded-frequency checkpoint of transient state. The event log remains authoritative. */
@Singleton
class SessionCheckpoints @Inject constructor(@ApplicationContext context: Context) {
    private val directory = File(context.filesDir, "session-checkpoints")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private class Pending(val snapshot: SessionCheckpoint, val failures: Int = 0)
    private val pending = ConcurrentHashMap<String, Pending>()
    private val steerStarts = ConcurrentHashMap<String, Map<String, Long>>()
    private val mutex = Mutex()
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch {
            for (signal in changes) {
                delay(500)
                mutex.withLock {
                    pending.keys.toList().forEach { id ->
                        val entry = pending[id] ?: return@forEach
                        if (entry.failures > 3) return@forEach
                        try {
                            write(id, entry.snapshot)
                            pending.remove(id, entry)
                        }
                        catch (error: Exception) {
                            // A capture during disk I/O wins. Retry even if no new event arrives.
                            val retry = Pending(entry.snapshot, entry.failures + 1)
                            if (pending.replace(id, entry, retry) && retry.failures <= 3) changes.trySend(Unit)
                            android.util.Log.w("SessionCheckpoint", "checkpoint unavailable: ${error.javaClass.simpleName}")
                        }
                    }
                }
            }
        }
    }

    internal fun capture(live: SessionLive) {
        // user/message can arrive before the RPC reply supplies messageId. Preserve the first
        // boundary while an unacknowledged steer survives subsequent preview/event captures.
        val starts = steerStarts.compute(live.sessionId) { _, previous ->
            if (live.steers.isEmpty()) null else live.steers.associate { steer ->
                steer.id to (previous?.get(steer.id) ?: live.events.lastSdkSeq())
            }
        }
        pending[live.sessionId] = Pending(SessionCheckpoint.of(live, starts.orEmpty()))
        changes.trySend(Unit)
    }

    internal suspend fun read(id: String): SessionCheckpoint? = withContext(Dispatchers.IO) {
        mutex.withLock {
            pending[id]?.snapshot ?: runCatching {
                file(id).openRead().bufferedReader().use { json.decodeFromString<SessionCheckpoint>(it.readText()) }
            }.getOrNull()
        }
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock { pending.remove(id); steerStarts.remove(id); file(id).delete() }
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
