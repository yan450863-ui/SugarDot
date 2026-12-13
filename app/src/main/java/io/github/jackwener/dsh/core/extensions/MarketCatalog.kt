package io.github.jackwener.dsh.core.extensions

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.engine.RpcJson
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Singleton
class MarketCatalog internal constructor(
    @Suppress("UNUSED_PARAMETER") indexSettings: File,
    private val directory: File,
    private val openSeed: () -> InputStream,
    private val now: () -> Long = System::currentTimeMillis,
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    @Inject constructor(@ApplicationContext context: Context) : this(
        File(context.filesDir, "dsh-home/android/extensions-state.json"),
        File(context.cacheDir, "market-indexes"),
        { context.assets.open("market/dsh-desk.json") },
    )

    @Serializable private data class Headers(val endpoint: String, val etag: String? = null)

    private data class Cached(val document: MarketIndex.Document, val headers: Headers?, val checked: Long)

    private class Body(initialSize: Int) : ByteArrayOutputStream(initialSize) {
        fun parse(): MarketIndex.Document = MarketIndex.parse(ByteArrayInputStream(buf, 0, count), MarketIndex.DEFAULT_URL)
    }

    private data class Response(val etag: String?, val body: Body?)

    @Volatile private var memory: Cached? = null
    private val fetchLock = Mutex()
    private val diskLock = Mutex()

    suspend fun sources(): List<String> = listOf(MarketIndex.DEFAULT_URL)

    suspend fun local(url: String): MarketIndex.Document? = withContext(Dispatchers.IO) {
        if (MarketIndex.isDefault(url)) cached()?.document else null
    }

    suspend fun refresh(url: String, force: Boolean = false): MarketIndex.Document = withContext(Dispatchers.IO) {
        if (!MarketIndex.isDefault(url)) throw IOException("Unsupported plugin index")
        val prior = cached()
        fetchLock.withLock {
            val saved = memory ?: prior
            if (saved?.headers != null && now() - saved.checked in 0 until TTL_MILLIS && (!force || saved !== prior)) {
                return@withLock saved.document
            }
            val response = fetch(saved?.headers?.etag)
            currentCoroutineContext().ensureActive()
            val body = response.body
            val fresh = if (body == null) {
                checkNotNull(saved).copy(checked = now())
            } else {
                Cached(body.parse(), Headers(url, response.etag), now())
            }
            currentCoroutineContext().ensureActive()
            try {
                diskLock.withLock {
                    val file = cacheFile
                    if (body != null) store(file, body, checkNotNull(fresh.headers))
                    file.setLastModified(fresh.checked)
                }
            } catch (_: IOException) {
                // The parsed directory is still usable for this process, for example when storage is full.
            }
            memory = fresh
            fresh.document
        }
    }

    private suspend fun cached(): Cached? = diskLock.withLock {
        memory?.let { return@withLock it }
        val file = cacheFile
        val value = runCatching {
            if (!file.isFile || file.length() > MAX_INDEX + MAX_HEADER + 1) return@runCatching null
            file.inputStream().buffered().use { input ->
                val headers = RpcJson.decodeFromString(Headers.serializer(), headerLine(input))
                if (!MarketIndex.isDefault(headers.endpoint) || headers.etag?.let(::validEtag) == false) return@runCatching null
                Cached(MarketIndex.parse(input, MarketIndex.DEFAULT_URL), headers, file.lastModified())
            }
        }.getOrNull() ?: runCatching {
            val seed = openSeed().use { boundedBody(it, MAX_SEED) }
            Cached(seed.parse(), null, 0L)
        }.getOrNull()
        memory = value
        value
    }

    private val cacheFile by lazy {
        val key = MessageDigest.getInstance("SHA-256").digest(MarketIndex.DEFAULT_URL.toByteArray()).joinToString("") { "%02x".format(it) }
        File(directory, "$key.catalog")
    }

    private fun store(file: File, body: Body, headers: Headers) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Plugin index cache is unavailable")
        val header = RpcJson.encodeToString(Headers.serializer(), headers).toByteArray()
        if (header.size > MAX_HEADER) throw IOException("Plugin index cache header is too large")
        val pending = File.createTempFile("catalog-", ".pending", directory)
        try {
            pending.outputStream().use { stream ->
                stream.write(header)
                stream.write('\n'.code)
                body.writeTo(stream)
                stream.fd.sync()
            }
            Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    private fun validEtag(tag: String): Boolean = tag.length <= MAX_ETAG && tag.all { it in ' '..'~' }

    private fun fetch(conditional: String?): Response {
        val deadline = System.nanoTime() + TOTAL_TIMEOUT * 1_000_000L
        val connection = openConnection(URL(MarketIndex.DEFAULT_URL))
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 6_000
        connection.readTimeout = 12_000
        connection.useCaches = false
        connection.setRequestProperty("Accept", "application/json")
        conditional?.let { connection.setRequestProperty("If-None-Match", it) }
        try {
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_MODIFIED && conditional != null) return Response(conditional, null)
            if (status != HttpURLConnection.HTTP_OK) throw IOException("HTTP $status")
            val length = connection.contentLengthLong
            if (length > MAX_INDEX) throw IOException("Plugin index is too large")
            val etag = connection.getHeaderField("ETag")?.takeIf(::validEtag)
            val body = connection.inputStream.use { boundedBody(it, MAX_INDEX, deadline, length) }
            return Response(etag, body)
        } finally {
            connection.disconnect()
        }
    }

    private fun headerLine(input: BufferedInputStream): String {
        val data = ByteArrayOutputStream()
        while (data.size() <= MAX_HEADER) {
            when (val next = input.read()) {
                '\n'.code -> return data.toByteArray().decodeToString()
                -1 -> break
                else -> data.write(next)
            }
        }
        throw IOException("Invalid plugin index cache header")
    }

    private fun boundedBody(input: InputStream, limit: Int, deadline: Long? = null, length: Long = -1): Body {
        val output = Body(if (length > 0) length.toInt() else 32 * 1024)
        val buffer = ByteArray(32 * 1024)
        while (true) {
            if (deadline != null && System.nanoTime() >= deadline) throw IOException("Plugin index request timed out")
            val count = input.read(buffer)
            if (count == -1) break
            if (output.size() + count > limit) throw IOException("Plugin index is too large")
            output.write(buffer, 0, count)
        }
        return output
    }

    private companion object {
        const val MAX_SEED = 512 * 1024
        const val MAX_INDEX = 32 * 1024 * 1024
        const val MAX_HEADER = 8 * 1024
        const val MAX_ETAG = 1024
        const val TOTAL_TIMEOUT = 25_000
        const val TTL_MILLIS = 10 * 60 * 1_000L
    }
}
