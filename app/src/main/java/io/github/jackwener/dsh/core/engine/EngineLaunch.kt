package io.github.jackwener.dsh.core.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.selects.onAwait
import kotlinx.coroutines.withTimeout

/**
 * A synchronous Binder call is not interruptible. Keep its worker in the manager's scope rather
 * than the caller's, so a deadline or binder death can unwind the engine state and kill the remote
 * worker. If a reply races with cancellation, close its descriptors instead of leaking them.
 */
internal suspend fun <T : Any> awaitEngineLaunch(
    scope: CoroutineScope,
    death: Deferred<Unit>,
    timeoutMs: Long,
    dispose: (T) -> Unit,
    launchEngine: () -> T,
): T {
    val reply = Channel<Result<T>>(1, onUndeliveredElement = { it.getOrNull()?.let(dispose) })
    val worker = scope.launch(Dispatchers.IO) {
        val result = runCatching(launchEngine)
        if (reply.trySend(result).isFailure) result.getOrNull()?.let(dispose)
    }
    var claimed: T? = null
    try {
        return withTimeout(timeoutMs) {
            select {
                death.onAwait { error("engine service disconnected during launch") }
                reply.onReceive { it.getOrThrow().also { value -> claimed = value } }
            }
        }
    } catch (failure: Throwable) {
        claimed?.let(dispose)
        throw failure
    } finally {
        reply.cancel()
        worker.cancel()
    }
}
