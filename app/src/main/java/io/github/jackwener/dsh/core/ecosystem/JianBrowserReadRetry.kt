package io.github.jackwener.dsh.core.ecosystem

import kotlinx.coroutines.delay

internal const val JIAN_BROWSER_BUSY_MAX_RETRIES = 4

internal sealed interface JianBrowserReadCall<out T> {
    data class Success<T>(val value: T) : JianBrowserReadCall<T>
    data class Busy(val retryAfterMs: Long?) : JianBrowserReadCall<Nothing>
    data object Unavailable : JianBrowserReadCall<Nothing>
}

internal sealed interface JianBrowserReadResult<out T> {
    data class Success<T>(val value: T) : JianBrowserReadResult<T>
    data object Unavailable : JianBrowserReadResult<Nothing>
    data class BusyExhausted(val retries: Int, val retryAfterMs: Long) : JianBrowserReadResult<Nothing>
}

internal fun jianBrowserBusyRetryDelayMs(retryAfterMs: Long?): Long =
    retryAfterMs?.takeIf { it > 0 }?.coerceIn(50L, 1_000L) ?: 250L

internal suspend fun <T> retryJianBrowserRead(
    request: suspend () -> JianBrowserReadCall<T>,
    wait: suspend (Long) -> Unit = { delay(it) },
): JianBrowserReadResult<T> {
    var retries = 0
    while (true) {
        when (val result = request()) {
            is JianBrowserReadCall.Success -> return JianBrowserReadResult.Success(result.value)
            JianBrowserReadCall.Unavailable -> return JianBrowserReadResult.Unavailable
            is JianBrowserReadCall.Busy -> {
                val retryAfterMs = jianBrowserBusyRetryDelayMs(result.retryAfterMs)
                if (retries >= JIAN_BROWSER_BUSY_MAX_RETRIES) {
                    return JianBrowserReadResult.BusyExhausted(retries, retryAfterMs)
                }
                retries++
                wait(retryAfterMs)
            }
        }
    }
}
