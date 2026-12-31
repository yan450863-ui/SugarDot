package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.data.SessionDao
import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/** Decode directly from Room's cursor so a long log never needs a second full list of JSON strings. */
internal suspend fun SessionDao.readHistory(id: String): List<LoggedEvent> = withContext(Dispatchers.IO) {
    eventCursor(id).use { rows ->
        buildList(rows.count) {
            while (rows.moveToNext()) {
                add(LoggedEvent(rows.getLong(0), rows.getString(1), rows.getLong(2),
                    RpcJson.parseToJsonElement(rows.getString(3)) as JsonObject))
            }
        }
    }
}

internal fun SessionLive.canReloadHistory() = exists && !running && !startingEngine && !waitingForNetwork &&
    !waitingForUnlock && !hasPendingRequest && queue.isEmpty() && steers.isEmpty() && restoredDraft == null &&
    assistantPreview == null

/** Readers keep the same flow alive. Only persisted, idle sessions can outlive their last reader weakly. */
internal class SessionStates(private val hasGrants: (String) -> Boolean) {
    private val collected = ReferenceQueue<MutableStateFlow<SessionLive>>()
    private val entries = ConcurrentHashMap<String, Entry>()

    private inner class Entry(val id: String, flow: MutableStateFlow<SessionLive>) :
        WeakReference<MutableStateFlow<SessionLive>>(flow, collected) {
        @Volatile private var pinned: MutableStateFlow<SessionLive>? = flow
        fun current() = pinned ?: get()

        // Concurrent changes must decide from the latest state, never a previous idle snapshot.
        @Synchronized fun refresh(flow: MutableStateFlow<SessionLive>) {
            if (current() !== flow) return
            pinned = if (flow.value.canReloadHistory() && !hasGrants(id)) null else flow
        }
    }

    operator fun get(id: String) = entries[id]?.current()
    val values get() = entries.values.asSequence().mapNotNull { it.current() }

    operator fun set(id: String, flow: MutableStateFlow<SessionLive>) {
        while (true) {
            val old = collected.poll() as Entry? ?: break
            entries.remove(old.id, old)
        }
        entries[id] = Entry(id, flow).apply { refresh(flow) }
    }

    fun refresh(flow: MutableStateFlow<SessionLive>) { entries[flow.value.sessionId]?.refresh(flow) }
    fun remove(id: String) { entries.remove(id) }
}
