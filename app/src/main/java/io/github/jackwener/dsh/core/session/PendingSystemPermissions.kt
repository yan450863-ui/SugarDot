package io.github.jackwener.dsh.core.session

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred

// A preset change must abort the call, not remember a user refusal or try a fallback.
internal class PermissionPresetChanged : Exception("对话权限已更改，已取消本次权限请求。")

/** Share only one in-flight OS permission request in its conversation; never cache a grant. */
internal class PendingSystemPermissions {
    private val pending = ConcurrentHashMap<Pair<String, String>, CompletableDeferred<Boolean>>()

    fun revoke(owner: String) {
        for ((key, answer) in pending) {
            if (key.first == owner && pending.remove(key, answer)) answer.completeExceptionally(PermissionPresetChanged())
        }
    }

    suspend fun request(
        owner: String,
        permission: String,
        show: suspend (CompletableDeferred<Boolean>) -> Boolean,
    ): Boolean {
        val key = owner to permission
        val answer = CompletableDeferred<Boolean>()
        pending.putIfAbsent(key, answer)?.let { return it.await() }
        try {
            answer.complete(show(answer))
            return answer.await()
        } finally {
            // If the leading call is cancelled, followers fail closed instead of opening another card.
            answer.complete(false)
            pending.remove(key, answer)
        }
    }
}
