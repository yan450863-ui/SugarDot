package io.github.jackwener.dsh.core.update

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal data class EngineIndexSource(val url: String, val accept: String = "application/json")

/** A direct GitHub 404 means no independent release. Verify a received document outside the retry loop. */
internal suspend fun fetchEngineIndex(
    abi: String,
    timeoutMs: Long = 6_000,
    indexUrl: String = "",
    verifyIndex: suspend (String) -> SignedUpdateIndex = { error("No signed index configured") },
    request: suspend (EngineIndexSource) -> String,
): String? {
    var firstFailure: IOException? = null
    val sources = EngineUpdateManifest.sources(abi).toMutableList()
    val backup = if (indexUrl.isNotBlank()) EngineIndexSource(indexUrl) else null
    if (backup != null) sources.add(1, backup)
    for (source in sources) {
        currentCoroutineContext().ensureActive()
        try {
            val text = withTimeoutOrNull(timeoutMs) { request(source) } ?: throw SocketTimeoutException()
            if (source !== backup) return text
            val index = try { verifyIndex(text) }
            catch (e: IllegalArgumentException) { continue }
            catch (e: NoSuchElementException) { continue }
            catch (e: UpdateManifest.Invalid) { continue }
            return index.engine
        } catch (e: IOException) {
            if (source === backup) continue
            if (e is OversizedManifest) throw e
            if (e is UpdateHttpException && e.code == 404 && e.direct) return null
            if (firstFailure == null) firstFailure = e
        }
    }
    throw checkNotNull(firstFailure)
}

internal fun engineNetworkError(error: Throwable): EngineUpdateError = when (error) {
    is UpdateHttpException -> EngineUpdateError.Http(error.code)
    is UnknownHostException -> EngineUpdateError.Dns
    is SSLException -> EngineUpdateError.Tls
    is SocketTimeoutException -> EngineUpdateError.Timeout
    is SocketException -> EngineUpdateError.Connect
    is OversizedManifest -> EngineUpdateError.Package
    else -> EngineUpdateError.Network
}
