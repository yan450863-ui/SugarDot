package io.github.jackwener.dsh.core.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Every source failed; [failures] (url → reason) in the order they failed. */
class AllSourcesFailed(val failures: List<Pair<String, Throwable>>) :
    IOException(failures.joinToString("; ") { (u, e) -> "${hostOf(u)}: ${e.message ?: e.javaClass.simpleName}" })

internal fun hostOf(url: String) = runCatching { URL(url).host }.getOrDefault(url)

/**
 * Tries [sources] in order, the next one [staggerMs] after the previous started (at once when one
 * fails); earlier attempts keep running, the first success wins and the rest are cancelled. The
 * engine's fetchFirst (fetch-sources.js) does the same for plugin indexes: a slow-but-working
 * source is never given up for a later one, only raced by it. [attempt] throws for an invalid answer.
 */
suspend fun <T> firstSuccess(sources: List<String>, staggerMs: Long, attempt: suspend (String) -> T): Pair<String, T> = coroutineScope {
    require(sources.isNotEmpty())
    val winner = CompletableDeferred<Pair<String, T>>()
    val failures = mutableListOf<Pair<String, Throwable>>()
    val failed = Channel<Unit>(Channel.CONFLATED)
    val jobs = mutableListOf<Job>()
    val launcher = launch {
        sources.forEachIndexed { i, url ->
            if (i > 0) withTimeoutOrNull(staggerMs) { failed.receive() }
            jobs += launch {
                try { winner.complete(url to attempt(url)) }
                catch (e: CancellationException) { throw e }
                catch (e: Throwable) {
                    val all = synchronized(failures) { failures += url to e; failures.size == sources.size }
                    if (all) winner.completeExceptionally(AllSourcesFailed(synchronized(failures) { failures.toList() }))
                    failed.trySend(Unit)
                }
            }
        }
    }
    try { winner.await() } finally { launcher.cancel(); jobs.forEach { it.cancel() } }
}

/** One HTTP response body; [start] is the file offset of its first byte, [total] the full length when known. */
class RangeBody(val start: Long, val total: Long?, val stream: InputStream, private val onClose: () -> Unit = {}) : AutoCloseable {
    private val closed = java.util.concurrent.atomic.AtomicBoolean()
    override fun close() { if (closed.compareAndSet(false, true)) { runCatching { stream.close() }; onClose() } }
}

/** The HTTP the updater needs; [HttpUpdateNet] in the app, a fake in tests. */
interface UpdateNet {
    /** GET [url] as text (size-capped); throws on a non-2xx status or a network failure. */
    fun text(url: String): String
    /**
     * GET [url] from byte [from] (a `Range` request when > 0). Returns where the body actually
     * starts ([rangeStart]); throws [RangeNotSatisfiable] for 416, IOException otherwise.
     */
    fun open(url: String, from: Long): RangeBody
    fun openWithFallback(url: String, from: Long): RangeBody = open(url, from)
    fun openSample(url: String): RangeBody = open(url, 0)
}

private const val SAMPLE_BYTES = 64 * 1024
private const val MIN_MIRROR_BYTES = 512 * 1024L

class RangeNotSatisfiable : IOException("HTTP 416")
internal class UpdateHttpException(val code: Int, val direct: Boolean) : IOException("HTTP $code")
internal class OversizedManifest(max: Int) : IOException("response larger than $max bytes")

/**
 * Where a response body starts given what was asked: 206 must answer `bytes <from>-…`; a 200 is
 * the whole file (the server ignored the Range); anything else is an error (null).
 */
fun rangeStart(code: Int, contentRange: String?, from: Long): Long? = when (code) {
    200 -> 0L
    206 -> Regex("""^bytes (\d+)-\d+/(\d+|\*)$""").find(contentRange?.trim().orEmpty())?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it == from }
    else -> null
}

/** Total length from `Content-Range: bytes a-b/total` (206) or Content-Length (200). */
fun totalLength(code: Int, contentRange: String?, contentLength: Long): Long? =
    if (code == 206) contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull() else contentLength.takeIf { it >= 0 }

/**
 * HttpURLConnection, like the app's other requests (ModelVerify, Providers): it takes Android's
 * proxy for the default network (Wi-Fi / global / VPN proxy) through the system ProxySelector,
 * the same proxy the engine is given (EngineProxy). Redirects (github.com → its asset CDN) are
 * followed within https; the Range header goes along.
 */
class HttpUpdateNet(private val userAgent: String, private val connectMs: Int = 15_000, private val readMs: Int = 30_000,
                    private val releaseOnly: Boolean = false) : UpdateNet {
    private fun connect(url: String, configure: HttpURLConnection.() -> Unit = {}): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = connectMs; c.readTimeout = readMs; c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", userAgent)
        c.configure()
        return c
    }

    override fun text(url: String): String = text(url, "application/json")

    internal fun text(url: String, accept: String): String {
        val c = connect(url) { setRequestProperty("Accept", accept); setRequestProperty("Cache-Control", "no-cache") }
        try {
            val code = c.responseCode
            if (c.url.protocol != "https") throw IOException("redirected off https")
            if (code !in 200..299) throw UpdateHttpException(code, direct = c.url.toExternalForm() == url)
            val bytes = c.inputStream.use { it.readNBytesCompat(MAX_MANIFEST) }
            return bytes.toString(Charsets.UTF_8)
        } finally { c.disconnect() }
    }

    override fun open(url: String, from: Long): RangeBody = open(url, from, url, 0)

    // A stalled read never reaches the throughput check. Bound it while another source is queued.
    override fun openWithFallback(url: String, from: Long) =
        open(url, from, url, 0, readTimeoutMs = minOf(readMs, 10_000))

    override fun openSample(url: String) = open(url, 0, url, 0, sample = true)

    private fun open(url: String, from: Long, origin: String, redirects: Int, sample: Boolean = false,
                     readTimeoutMs: Int = readMs): RangeBody {
        if (releaseOnly && (redirects > 5 || !allowedReleaseLocation(origin, url))) throw IOException("Unexpected update location")
        val c = connect(url) {
            if (releaseOnly) instanceFollowRedirects = false
            readTimeout = readTimeoutMs
            setRequestProperty("Accept-Encoding", "identity")
            if (sample) {
                connectTimeout = 2_500
                readTimeout = 2_500
                setRequestProperty("Range", "bytes=0-" + (SAMPLE_BYTES - 1))
            } else if (from > 0) setRequestProperty("Range", "bytes=$from-")
        }
        try {
            val code = c.responseCode
            if (releaseOnly && code in setOf(301, 302, 303, 307, 308)) {
                val location = c.getHeaderField("Location") ?: throw IOException("Missing release location")
                val target = URL(c.url, location).toExternalForm()
                c.disconnect()
                return open(target, from, origin, redirects + 1, sample, readTimeoutMs)
            }
            if (code == 416) throw RangeNotSatisfiable()
            if (code !in 200..299) throw UpdateHttpException(code, direct = redirects == 0)
            if (c.url.protocol != "https") throw IOException("redirected off https")
            val range = c.getHeaderField("Content-Range")
            val start = rangeStart(code, range, from) ?: throw IOException("HTTP $code${range?.let { " ($it)" } ?: ""}")
            return RangeBody(start, totalLength(code, range, c.contentLengthLong), c.inputStream) { c.disconnect() }
        } catch (t: Throwable) { c.disconnect(); throw t }
    }

    companion object { const val MAX_MANIFEST = 256 * 1024 }
}

/** Release assets may redirect to their host's file CDN. Other repositories and schemes are excluded. */
internal fun allowedReleaseLocation(origin: String, target: String): Boolean = runCatching {
    val url = java.net.URI(target)
    if (url.scheme != "https" || url.port !in setOf(-1, 443) || url.userInfo != null || url.fragment != null) return false
    val cdn = when {
        origin.startsWith("$ATOM_ASSETS/v") -> setOf("file-cdn.gitcode.com", "file-cdn.atomgit.com")
        origin.startsWith("https://github.com/yan450863-ui/SugarDot/releases/download/v") ->
            setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com", "github-releases.githubusercontent.com")
        else -> return false
    }
    target == origin || url.host in cdn
}.getOrDefault(false)

private fun InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (true) {
        val n = read(buf); if (n < 0) break
        out.write(buf, 0, n)
        if (out.size() > max) throw OversizedManifest(max)
    }
    return out.toByteArray()
}

object Sha256 {
    fun of(file: File): String = file.inputStream().use { of(it) }
    fun of(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 16)
        while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

/**
 * A downloaded APK did not match the manifest's SHA-256 (corrupt transfer or a tampered mirror).
 * Both digests and both sizes are kept so a report can tell a truncated transfer (`bytes` short of
 * `expectedBytes`) from a mirror that served different bytes of the same length.
 */
class DigestMismatch(
    val url: String,
    val expected: String,
    val actual: String,
    val bytes: Long,
    val expectedBytes: Long,
) : IOException("SHA-256 mismatch from ${hostOf(url)}: got $actual over $bytes of $expectedBytes bytes, expected $expected")

internal data class ReleaseAsset(val size: Long, val sha256: String, val urls: List<String>, val extension: String)

class ApkDownloader(
    net: UpdateNet,
    retries: Int = 3,
    backoffMs: (Int) -> Long = { attempt -> 2_000L * (1 shl attempt) },
) {
    private val downloader = ReleaseDownloader(net, retries, backoffMs)
    private fun asset(apk: UpdateManifest.Apk) = ReleaseAsset(apk.size, apk.sha256, apk.urls, "apk")

    fun finalFile(dir: File, apk: UpdateManifest.Apk) = downloader.finalFile(dir, asset(apk))
    fun partFile(dir: File, apk: UpdateManifest.Apk) = downloader.partFile(dir, asset(apk))
    suspend fun download(apk: UpdateManifest.Apk, dir: File, onProgress: (Long, Long) -> Unit): File =
        downloader.download(asset(apk), dir, onProgress)

    suspend fun download(apk: UpdateManifest.Apk, dir: File, onProgress: (Long, Long) -> Unit,
                         onAttempt: (String, Int) -> Unit): File =
        downloader.download(asset(apk), dir, onProgress, onAttempt)
}

/**
 * Resumable release-asset download into [dir]: bytes go to `<sha256>.part` (so a different release never
 * resumes this one), each attempt continues from the part's length with an HTTP Range request,
 * mirrors are tried before backing off for another round, and a complete file
 * is accepted only when its SHA-256 matches; it is then renamed to `<sha256>.<extension>`. Cancelling the
 * coroutine stops at the next buffer and keeps the part for later.
 */
internal class ReleaseDownloader(
    private val net: UpdateNet,
    private val retries: Int = 3,
    private val backoffMs: (Int) -> Long = { attempt -> 2_000L * (1 shl attempt) },
) {
    internal var nowMs: () -> Long = { System.nanoTime() / 1_000_000 }
    private val selection = Mutex()
    private val preferred = mutableMapOf<List<String>, String>()

    private suspend fun sample(url: String, size: Long): Boolean = net.openSample(url).use { body ->
        if (body.total != null && body.total != size) return@use false
        val buf = ByteArray(SAMPLE_BYTES)
        var read = 0
        while (read < buf.size) {
            currentCoroutineContext().ensureActive()
            val n = body.stream.read(buf, read, buf.size - read)
            if (n <= 0) return@use false
            read += n
        }
        true
    }

    // Keep probes inside the download lifetime, but start transferring as soon as a sample wins.
    private suspend fun CoroutineScope.order(asset: ReleaseAsset, remaining: Long): List<String> {
        val urls = asset.urls.distinct()
        if (urls.size < 2 || remaining <= 0) return urls
        val hosts = urls.map(::hostOf)
        val first = selection.withLock {
            if (asset.extension == "bin") preferred[hosts]?.let { return@withLock it }
            if (remaining < MIN_MIRROR_BYTES) return@withLock null
            val results = Channel<String?>(urls.size)
            val probes = urls.map { url ->
                launch(Dispatchers.IO) {
                    val ok = try { sample(url, asset.size) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { false }
                    results.trySend(url.takeIf { ok })
                }
            }
            val winner = try {
                withTimeoutOrNull(3_000) {
                    repeat(urls.size) { results.receive()?.let { return@withTimeoutOrNull hostOf(it) } }
                    null
                }
            } finally { probes.forEach { it.cancel() } }
            if (asset.extension == "bin" && winner != null) preferred[hosts] = winner
            winner
        }
        return if (first == null) urls else urls.sortedBy { if (hostOf(it) == first) 0 else 1 }
    }

    fun finalFile(dir: File, asset: ReleaseAsset) = File(dir, "${asset.sha256}.${asset.extension}")
    fun partFile(dir: File, asset: ReleaseAsset) = File(dir, "${asset.sha256}.part")

    /** [onProgress] (bytes on disk, total) runs on the caller's thread after every buffer. */
    suspend fun download(asset: ReleaseAsset, dir: File, onProgress: (Long, Long) -> Unit): File =
        download(asset, dir, onProgress) { _, _ -> }

    suspend fun download(asset: ReleaseAsset, dir: File, onProgress: (Long, Long) -> Unit, onAttempt: (String, Int) -> Unit): File {
        dir.mkdirs()
        val done = finalFile(dir, asset)
        if (done.isFile && done.length() == asset.size && Sha256.of(done) == asset.sha256) {
            onProgress(asset.size, asset.size)
            return done
        }
        done.delete()
        // Leftovers of other releases.
        dir.listFiles()?.forEach { if (it.name != partFile(dir, asset).name) it.delete() }
        val part = partFile(dir, asset)
        return coroutineScope { transfer(asset, done, part, order(asset, asset.size - part.length()), onProgress, onAttempt) }
    }

    private suspend fun transfer(asset: ReleaseAsset, done: File, part: File, urls: List<String>,
        onProgress: (Long, Long) -> Unit, onAttempt: (String, Int) -> Unit): File {
        val failures = mutableListOf<Pair<String, Throwable>>()
        var switched = false
        // Try each repository before backing off. All mirrors are pinned to the same bytes.
        val invalid = mutableSetOf<String>()
        for (attempt in 0..retries) {
            if (attempt > 0) delay(backoffMs(attempt - 1))
            val pending = ArrayDeque(urls.filterNot { it in invalid })
            while (pending.isNotEmpty()) {
                val url = pending.removeFirst()
                currentCoroutineContext().ensureActive()
                onAttempt(url, attempt)
                val cached = part.length().takeIf { it in 0..asset.size } ?: 0L
                onProgress(cached, asset.size)
                try {
                    fetchInto(url, asset, part, onProgress, hasFallback = pending.isNotEmpty(), switched = switched)
                    val actual = Sha256.of(part)
                    if (actual != asset.sha256) {
                        val bytes = part.length()
                        part.delete()
                        throw DigestMismatch(url, asset.sha256, actual, bytes, asset.size)
                    }
                    if (asset.extension == "bin" && urls.size > 1 && url != urls.first()) {
                        selection.withLock { preferred[asset.urls.distinct().map(::hostOf)] = hostOf(url) }
                    }
                    if (!part.renameTo(done)) throw IOException("cannot move the download into place")
                    return done
                } catch (e: CancellationException) { throw e }
                catch (_: SlowMirror) {
                    switched = true
                    pending.addLast(url) // Keep a working source if the alternate fails.
                }
                catch (e: DigestMismatch) { failures += url to e; invalid += url }
                catch (e: Throwable) {
                    currentCoroutineContext().ensureActive()
                    if (e is UpdateHttpException && e.code in setOf(401, 403, 404, 410)) invalid += url
                    if (attempt == retries || url in invalid) failures += url to e
                }
            }
            if (asset.urls.all { it in invalid }) break
        }
        throw AllSourcesFailed(failures)
    }

    private class SlowMirror : IOException()

    private suspend fun fetchInto(url: String, asset: ReleaseAsset, part: File, onProgress: (Long, Long) -> Unit,
                                  hasFallback: Boolean, switched: Boolean) {
        if (part.length() > asset.size) part.delete()
        var have = part.length()
        if (have == asset.size) return
        fun open(from: Long) = if (hasFallback) net.openWithFallback(url, from) else net.open(url, from)
        val body = try { open(have) } catch (e: RangeNotSatisfiable) {
            // The part is stale or the server cannot resume it: start over once from zero.
            if (have == 0L) throw e
            part.delete(); have = 0; onProgress(0, asset.size); open(0)
        }
        // A cancel closes the stream, so a read stalled on a dead connection ends now, not at its timeout.
        coroutineScope {
            val closer = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { body.close() } }
            try { have = copy(body, asset, part, have, onProgress, hasFallback && !switched) }
            finally { closer.cancel(); body.close() }
        }
        if (have != asset.size) throw IOException("connection closed at $have of ${asset.size} bytes")
    }

    /** Writes [body] into [part]; returns the bytes on disk afterwards. */
    private suspend fun copy(body: RangeBody, asset: ReleaseAsset, part: File, had: Long, onProgress: (Long, Long) -> Unit, canSwitch: Boolean): Long {
        var have = had
        body.total?.let { t -> if (t != asset.size) throw IOException("server reports $t bytes, manifest says ${asset.size}") }
        val append = body.start > 0
        if (!append) have = 0
        FileOutputStream(part, append).use { out ->
            if (had > 0 && !append) onProgress(0, asset.size)
            val buf = ByteArray(1 shl 16)
            var start = nowMs()
            var offset = have
            val ctx = currentCoroutineContext()
            while (true) {
                ctx.ensureActive()
                val n = body.stream.read(buf); if (n < 0) break
                if (have + n > asset.size) throw IOException("more data than the manifest's ${asset.size} bytes")
                out.write(buf, 0, n); have += n
                onProgress(have, asset.size)
                if (canSwitch && asset.size - have >= MIN_MIRROR_BYTES) {
                    val now = nowMs()
                    val elapsed = now - start
                    if (elapsed >= 8_000) {
                        if ((have - offset) * 1000 < 128 * 1024L * elapsed) throw SlowMirror()
                        start = now
                        offset = have
                    }
                }
            }
            out.fd.sync()
        }
        return have
    }
}
