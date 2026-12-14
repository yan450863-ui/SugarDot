package io.github.jackwener.dsh.core.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/** Queue-only changes do not affect task phase, wake locks or the session row. */
internal fun MutableStateFlow<SessionLive>.enqueueWhileRunning(message: QueuedMessage): Boolean =
    getAndUpdate { live -> if (live.running) live.copy(queue = live.queue + message) else live }.running

/** Select and remove the current head in one update, including when a deletion just changed it. */
internal fun MutableStateFlow<SessionLive>.takeNextWhenIdle(): QueuedMessage? {
    val before = getAndUpdate { live ->
        if (live.running || live.queue.isEmpty()) live else live.copy(queue = live.queue.drop(1))
    }
    return if (before.running) null else before.queue.firstOrNull()
}

/** During the idle handoff only the finish callback starts a prompt. A tap gives its item priority. */
internal fun MutableStateFlow<SessionLive>.takeQueued(id: String, sendNow: Boolean): QueuedMessage? {
    val before = getAndUpdate { live ->
        val item = live.queue.firstOrNull { it.id == id } ?: return@getAndUpdate live
        val rest = live.queue - item
        live.copy(queue = if (sendNow && !live.running) listOf(item) + rest else rest)
    }
    if (sendNow && !before.running) return null
    return before.queue.firstOrNull { it.id == id }
}

/** Only the owner of an outstanding steer can retry it. Stop may already have restored it. */
internal fun MutableStateFlow<SessionLive>.retryRefusedSteer(id: String): Boolean {
    val before = getAndUpdate { live ->
        val steer = live.steers.firstOrNull { it.id == id } ?: return@getAndUpdate live
        if (live.running && steer.images == 0) live.steersQueued(listOf(id))
        else live.copy(steers = live.steers - steer)
    }
    return before.steers.any { it.id == id && (!before.running || it.images > 0) }
}
