package io.github.jackwener.dsh.core.browser

import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response

internal const val BROWSER_DOWNLOAD_MAX_TIME_MS = 2 * 60 * 60_000L
internal const val BROWSER_DOWNLOAD_MAX_BYTES = 2L shl 30
internal const val BROWSER_DOWNLOAD_MAX_REDIRECTS = 5

/** Public attachment URLs cannot contain user info, bearer query parameters, or IP literals. */
internal fun publicAttachmentUrl(raw: String?): HttpUrl? {
    if (raw == null || raw.length > 4096) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (uri.host == null || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
    val url = raw.toHttpUrlOrNull() ?: return null
    val host = url.host.lowercase()
    if (url.query != null || url.encodedUsername.isNotEmpty() || url.encodedPassword.isNotEmpty() ||
        url.port != (if (url.isHttps) 443 else 80)) return null
    if (!host.matches(Regex("[a-z0-9-]+(?:\\.[a-z0-9-]+)+")) || host.last().isDigit() ||
        host.substringAfterLast('.') in setOf("local", "localhost", "internal", "lan", "home", "test", "invalid", "onion")) return null
    return url
}

internal fun isPublicDownloadAddress(address: InetAddress): Boolean {
    val bytes = address.address.map { it.toInt() and 0xff }
    if (bytes.size == 4) {
        val (a, b, c) = bytes
        return a in 1..223 && a !in listOf(10, 127) &&
            !(a == 100 && b in 64..127 || a == 169 && b == 254 || a == 172 && b in 16..31 ||
                a == 192 && (b == 0 || b == 168 || b == 88 && c == 99) ||
                a == 198 && (b in 18..19 || b == 51 && c == 100) || a == 203 && b == 0 && c == 113)
    }
    if (bytes.size != 16) return false
    val (a, b, c, d) = bytes
    return a in 0x20..0x3f && !(a == 0x20 && (b == 2 || b == 1 && (c < 2 || c == 0x0d && d == 0xb8)) ||
        a == 0x3f && b == 0xff || a == 0x3f && b == 0xfe)
}

internal fun browserDownloadClient(): OkHttpClient = OkHttpClient.Builder()
    // These are the addresses the HTTP client actually connects to. No second lookup or proxy.
    .dns(object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addresses = Dns.SYSTEM.lookup(hostname)
            if (addresses.isEmpty() || addresses.any { !isPublicDownloadAddress(it) }) {
                throw UnknownHostException("Attachment host has a non-public address")
            }
            return addresses
        }
    })
    .proxy(Proxy.NO_PROXY)
    .cookieJar(CookieJar.NO_COOKIES)
    .authenticator(Authenticator.NONE)
    .proxyAuthenticator(Authenticator.NONE)
    .protocols(listOf(Protocol.HTTP_1_1))
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(10, TimeUnit.SECONDS)
    .callTimeout(BROWSER_DOWNLOAD_MAX_TIME_MS, TimeUnit.MILLISECONDS)
    .build()

// Only public GitHub release links may lead to a signed asset, including the latest-release alias.
private fun isGithubReleaseLink(url: HttpUrl): Boolean {
    if (!url.isHttps || url.host != "github.com") return false
    val path = url.pathSegments
    return path.size == 6 && path.none { it.isEmpty() } && path[2] == "releases" &&
        (path[3] == "download" || path[3] == "latest" && path[4] == "download")
}

// Signed CDN links stay in memory. Direct URLs still cannot carry credentials or queries.
internal fun attachmentRedirect(from: HttpUrl, location: String): HttpUrl? {
    val next = from.resolve(location) ?: return null
    if (from.isHttps && !next.isHttps) return null
    if (next.query == null) return publicAttachmentUrl(next.toString())
    if (!isGithubReleaseLink(from)) return null
    if (next.host !in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com",
            "github-releases.githubusercontent.com")) return null
    return next.takeIf { publicAttachmentUrl(it.newBuilder().query(null).build().toString()) != null }
}

internal suspend fun OkHttpClient.downloadAttachment(initial: HttpUrl, output: OutputStream,
    onBytes: (Long, Long) -> Unit = { _, _ -> }): Long =
    withTimeoutOrNull(BROWSER_DOWNLOAD_MAX_TIME_MS) {
        var url = initial
        repeat(BROWSER_DOWNLOAD_MAX_REDIRECTS + 1) { hops ->
            when (val step = attachmentRequest(url, output, onBytes)) {
                is DownloadStep.Done -> return@withTimeoutOrNull step.bytes
                is DownloadStep.Redirect -> {
                    if (hops == BROWSER_DOWNLOAD_MAX_REDIRECTS) {
                        throw BrowserFailure("download_redirect_limit", "The attachment exceeded the redirect limit. No file was saved.")
                    }
                    val next = attachmentRedirect(url, step.location)
                        ?: throw BrowserFailure("download_redirect_blocked", "The attachment redirected to an unsupported address. No file was saved.")
                    url = next
                }
            }
        }
        error("Unreachable download state")
    } ?: throw BrowserFailure("download_timeout", "The attachment did not finish within 2 hours. No file was saved.")

private sealed interface DownloadStep {
    data class Done(val bytes: Long) : DownloadStep
    data class Redirect(val location: String) : DownloadStep
}

private suspend fun OkHttpClient.attachmentRequest(url: HttpUrl, output: OutputStream, onBytes: (Long, Long) -> Unit): DownloadStep =
    suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").get().build()
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(BrowserFailure("download_network_failed", "The public attachment could not be reached. No file was saved.")))
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching { response.use { readAttachment(it, output, onBytes) { continuation.isActive } } })
            }
        })
    }

private fun readAttachment(response: Response, output: OutputStream, onBytes: (Long, Long) -> Unit, active: () -> Boolean): DownloadStep {
    if (response.code in listOf(301, 302, 303, 307, 308)) {
        val location = response.header("Location")?.takeIf { it.isNotBlank() && it.length <= 4096 }
            ?: throw BrowserFailure("download_redirect_blocked", "The attachment redirect did not contain a valid address.")
        return DownloadStep.Redirect(location)
    }
    if (response.code != 200) {
        throw BrowserFailure("download_http_error", "The public attachment returned HTTP ${response.code}. No file was saved.")
    }
    val body = response.body ?: throw IOException("Missing attachment body")
    val contentType = body.contentType()?.let { "${it.type}/${it.subtype}" }
    val disposition = response.header("Content-Disposition")?.substringBefore(';')?.trim()
    if ((contentType == "text/html" || contentType == "application/xhtml+xml") && !"attachment".equals(disposition, ignoreCase = true)) {
        throw BrowserFailure("download_not_attachment", "The server returned a web page instead of the attachment. No file was saved.")
    }
    if (!response.header("Content-Encoding", "identity").equals("identity", ignoreCase = true)) {
        throw BrowserFailure("download_encoding_unsupported", "The attachment returned an unsupported transfer encoding. No file was saved.")
    }
    val expected = body.contentLength()
    if (expected > BROWSER_DOWNLOAD_MAX_BYTES) throw downloadTooLarge()
    onBytes(0, expected)
    var bytes = 0L
    val buffer = ByteArray(32 * 1024)
    body.byteStream().use { input ->
        while (active()) {
            val count = input.read(buffer)
            if (count == -1) {
                if (expected >= 0 && bytes != expected) throw IOException("Incomplete attachment")
                return DownloadStep.Done(bytes)
            }
            if (!active()) break
            bytes += count
            if (bytes > BROWSER_DOWNLOAD_MAX_BYTES) throw downloadTooLarge()
            output.write(buffer, 0, count)
            onBytes(bytes, expected)
        }
    }
    throw IOException("Cancelled attachment")
}

internal fun downloadTooLarge() = BrowserFailure("download_too_large", "The attachment exceeds 2 GiB. No file was saved.")
