package io.github.jackwener.dsh.core.session

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred

/** Share only one in-flight OS permission request in its conversation; never cache a grant. */
internal class PendingSystemPermissions {
    private val pending = ConcurrentHashMap<Pair<String, String>, CompletableDeferred<Boolean>>()

    suspend fun request(
        owner: String,
        permission: String,
        show: suspend (CompletableDeferred<Boolean>) -> Boolean,
    ): Boolean {
        val key = owner to permission
        val answer = CompletableDeferred<Boolean>()
        pending.putIfAbsent(key, answer)?.let { return it.await() }
        try {
            return show(answer).also { answer.complete(it) }
        } finally {
            // If the leading call is cancelled, followers fail closed instead of opening another card.
            answer.complete(false)
            pending.remove(key, answer)
        }
    }
}
