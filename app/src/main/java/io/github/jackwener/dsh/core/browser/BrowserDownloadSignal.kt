package io.github.jackwener.dsh.core.browser

import java.net.URI
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope

class BrowserFailure(
    val code: String, message: String, val handoffUrl: String? = null, val downloadId: String? = null,
) : Exception(message)

/** A WebView attachment callback settles the current navigation; a late result is delivered to the next wait. */
internal class BrowserDownloadSignal {
    private var pending = CompletableDeferred<BrowserFailure>()

    fun clear() { pending = CompletableDeferred() }

    fun post(failure: BrowserFailure) { pending.complete(failure) }

    suspend fun <T> awaitOr(fresh: Boolean, action: suspend () -> T): T = supervisorScope {
        if (fresh) clear()
        val signal = pending
        fun finish(failure: BrowserFailure): Nothing {
            if (pending === signal) clear()
            throw failure
        }
        if (signal.isCompleted) finish(signal.await())
        val running = async { action() }
        try {
            select {
                signal.onAwait { finish(it) }
                running.onAwait { it }
            }
        } finally {
            running.cancel()
        }
    }
}

/** Hand off only the original public link. WebView may report GitHub's signed CDN URL instead. */
internal fun browserDownloadHandoff(eventUrl: String?, knownUrl: String?): String? {
    if (eventUrl == null || knownUrl == null) return null
    if (eventUrl != knownUrl) {
        val origin = publicAttachmentUrl(knownUrl) ?: return null
        return knownUrl.takeIf { eventUrl.length <= 4096 && eventUrl.startsWith("https://") &&
            attachmentRedirect(origin, eventUrl)?.query != null }
    }
    val uri = runCatching { URI(eventUrl) }.getOrNull() ?: return null
    if ((uri.scheme != "https" && uri.scheme != "http") || uri.host.isNullOrBlank() ||
        uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
    return eventUrl
}
