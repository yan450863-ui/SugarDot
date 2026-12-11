package io.github.jackwener.dsh.core.extensions

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.engine.RpcJson
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The discovery catalog is read-only. The engine still owns index settings and plugin installation. */
@Singleton
class MarketCatalog internal constructor(
    private val indexSettings: File,
    private val directory: File,
    private val openSeed: () -> InputStream,
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Inject constructor(@ApplicationContext context: Context) : this(
        File(context.filesDir, "dsh-home/android/extensions-state.json"),
        File(context.cacheDir, "market-indexes"),
        { context.assets.open("market/dsh-desk.json") },
    )

    @Serializable private data class Headers(val endpoint: String, val etag: String? = null)

    private data class Cached(val document: MarketIndex.Document, val headers: Headers?, val checked: Long)

    private data class Response(val endpoint: String, val etag: String?, val body: ByteArray?)

    private val memory = LinkedHashMap<String, Cached>(4, 0.75f, true)
    private val fetchLocks = mutableMapOf<String, Mutex>()
    private val diskLock = Mutex()

    suspend fun sources(): List<String> = withContext(Dispatchers.IO) {
        if (!indexSettings.exists()) return@withContext listOf(MarketIndex.DEFAULT_URL)
        val document = try {
            RpcJson.parseToJsonElement(indexSettings.inputStream().use { boundedBytes(it, MAX_SETTINGS).decodeToString() }) as? JsonObject
        } catch (error: IllegalArgumentException) {
            throw IOException("Invalid plugin index settings", error)
        } ?: throw IOException("Invalid plugin index settings")
        val configured = document["marketIndexes"] ?: return@withContext listOf(MarketIndex.DEFAULT_URL)
        if (configured !is JsonArray) throw IOException("Invalid plugin source list")
        MarketIndex.migrateIndexes(configured.map { value ->
            (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw IOException("Invalid plugin source list")
        })
    }

    suspend fun local(url: String): MarketIndex.Document? = withContext(Dispatchers.IO) { cached(url)?.document }

    suspend fun refresh(url: String, force: Boolean = false): MarketIndex.Document = withContext(Dispatchers.IO) {
        val target = indexUri(url)
        val prior = cached(url)
        val lock = synchronized(fetchLocks) { fetchLocks.getOrPut(url, ::Mutex) }
        lock.withLock {
            val saved = remembered(url) ?: prior
            if (saved?.headers != null && now() - saved.checked in 0 until TTL_MILLIS && (!force || saved !== prior)) {
                return@withLock saved.document
            }
            val response = fetch(target, saved?.headers)
            val body = response.body
            val fresh = if (body == null) {
                checkNotNull(saved).copy(checked = now())
            } else {
                val document = MarketIndex.parse(body.decodeToString(), url)
                Cached(document, Headers(response.endpoint, response.etag), now())
            }
            currentCoroutineContext().ensureActive()
            try {
                diskLock.withLock {
                    val file = cacheFile(url)
                    if (body != null) store(file, body, checkNotNull(fresh.headers))
                    file.setLastModified(fresh.checked)
                }
            } catch (_: IOException) {
                // The parsed directory is still usable for this process, for example when storage is full.
            }
            remember(url, fresh)
            fresh.document
        }
    }

    private fun remembered(url: String) = synchronized(memory) { memory[url] }

    private fun remember(url: String, cached: Cached) = synchronized(memory) {
        memory[url] = cached
        if (memory.size > MAX_MEMORY_SOURCES) memory.remove(memory.keys.first())
    }

    private fun cached(url: String): Cached? {
        remembered(url)?.let { return it }
        val file = cacheFile(url)
        val value = runCatching {
            if (!file.isFile) return@runCatching null
            file.inputStream().buffered().use { input ->
                val headers = RpcJson.decodeFromString(Headers.serializer(), headerLine(input))
                Cached(MarketIndex.parse(boundedBytes(input, MAX_INDEX).decodeToString(), url), headers, file.lastModified())
            }
        }.getOrNull() ?: if (MarketIndex.isDefault(url)) runCatching {
            val seed = openSeed().use { boundedBytes(it, MAX_SEED).decodeToString() }
            Cached(MarketIndex.parse(seed, url), null, 0L)
        }.getOrNull() else null
        if (value == null) return remembered(url)
        // A refresh may have published newer data while the disk snapshot was being read.
        return synchronized(memory) { memory[url] ?: value.also { remember(url, it) } }
    }

    private fun cacheFile(url: String): File {
        val key = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(directory, "$key.catalog")
    }

    private fun store(file: File, body: ByteArray, headers: Headers) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Plugin index cache is unavailable")
        val header = RpcJson.encodeToString(Headers.serializer(), headers).toByteArray()
        if (header.size > MAX_HEADER) throw IOException("Plugin index cache header is too large")
        val pending = File.createTempFile("catalog-", ".pending", directory)
        try {
            pending.outputStream().use { stream ->
                stream.write(header)
                stream.write('\n'.code)
                stream.write(body)
                stream.fd.sync()
            }
            Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            // Android can reclaim this cache. Bound retained data even on large lists of custom sources.
            val others = directory.listFiles { entry -> entry.extension == "catalog" && entry != file }.orEmpty()
                .sortedByDescending(File::lastModified)
            var retained = file.length()
            others.forEach { old ->
                val size = old.length()
                if (retained + size > MAX_DISK) old.delete() else retained += size
            }
        } finally {
            pending.delete()
        }
    }

    private fun fetch(target: URI, cached: Headers?): Response {
        var last: IOException? = null
        val deadline = System.nanoTime() + TOTAL_TIMEOUT * 1_000_000L
        for (candidate in candidates(target)) {
            val left = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
            if (left <= 0) break
            try {
                return fetchOne(candidate, cached, left, deadline)
            } catch (failure: IOException) {
                last = failure
            }
        }
        throw last ?: IOException("Plugin index request timed out")
    }

    private fun fetchOne(uri: URI, cached: Headers?, left: Int, deadline: Long): Response {
        val endpoint = uri.toASCIIString()
        val conditional = cached?.takeIf { it.endpoint == endpoint }?.etag
        val connection = uri.toURL().openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = minOf(6_000, left)
        connection.readTimeout = minOf(12_000, left)
        connection.useCaches = false
        connection.setRequestProperty("Accept", "application/json")
        conditional?.let { connection.setRequestProperty("If-None-Match", it) }
        try {
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_MODIFIED && conditional != null) return Response(endpoint, conditional, null)
            if (status !in 200..299) throw IOException("HTTP $status")
            if (connection.contentLengthLong > MAX_INDEX) throw IOException("Plugin index is too large")
            val etag = connection.getHeaderField("ETag")?.takeIf { it.length <= MAX_ETAG && it.all { c -> c in ' '..'~' } }
            val body = connection.inputStream.use { boundedBytes(it, MAX_INDEX, deadline) }
            return Response(endpoint, etag, body)
        } finally {
            connection.disconnect()
        }
    }

    private fun candidates(target: URI): List<URI> {
        if (target.scheme != "https" || target.rawQuery != null || target.port != -1) return listOf(target)
        val name = target.host.lowercase()
        val github = name in setOf("github.com", "www.github.com")
        val path = when {
            github -> GITHUB_PATH.matchEntire(target.rawPath)?.let { "/${it.groupValues[1]}/${it.groupValues[2]}" }
            name == "raw.githubusercontent.com" -> target.rawPath
            name in JSDELIVR_HOSTS -> CDN_PATH.matchEntire(target.rawPath)?.let { "/${it.groupValues[1]}/${it.groupValues[2]}" }
            else -> null
        } ?: return listOf(target)
        val parts = path.removePrefix("/").split('/')
        if (parts.size < 4 || parts.any { it.isEmpty() || it == "." || it == ".." }) return listOf(target)
        val raw = URI("https://raw.githubusercontent.com$path")
        if (parts.size >= 6 && parts[2] == "refs" && parts[3] in setOf("heads", "tags")) {
            return if (github) listOf(raw) else listOf(target, raw).distinct()
        }
        val cdnPath = "/gh/${parts[0]}/${parts[1]}@${parts[2]}/${parts.drop(3).joinToString("/")}"
        return (listOfNotNull(target.takeUnless { github }, raw) + JSDELIVR_HOSTS.map { URI("https://$it$cdnPath") }).distinct()
    }

    private fun indexUri(url: String): URI {
        val uri = runCatching { URI(url) }.getOrNull()
        if (uri == null || uri.scheme !in listOf("https", "http") || uri.host == null || uri.rawUserInfo != null || uri.rawFragment != null) {
            throw IOException("Invalid plugin index URL")
        }
        return uri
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

    private fun boundedBytes(input: InputStream, limit: Int, deadline: Long? = null): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        while (true) {
            if (deadline != null && System.nanoTime() >= deadline) throw IOException("Plugin index request timed out")
            val count = input.read(buffer)
            if (count == -1) break
            if (output.size() + count > limit) throw IOException("Plugin index is too large")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private companion object {
        const val MAX_SEED = 512 * 1024
        const val MAX_SETTINGS = 4 * 1024 * 1024
        const val MAX_INDEX = 32 * 1024 * 1024
        const val MAX_DISK = 96 * 1024 * 1024L
        const val MAX_HEADER = 8 * 1024
        const val MAX_ETAG = 1024
        const val MAX_MEMORY_SOURCES = 2
        const val TOTAL_TIMEOUT = 25_000
        const val TTL_MILLIS = 10 * 60 * 1_000L
        val JSDELIVR_HOSTS = listOf("cdn.jsdelivr.net", "fastly.jsdelivr.net", "gcore.jsdelivr.net", "testingcf.jsdelivr.net")
        val GITHUB_PATH = Regex("^/([^/]+/[^/]+)/(?:blob|raw)/(.+)$")
        val CDN_PATH = Regex("^/gh/([^/@]+/[^/@]+)@([^/]+/.+)$")
    }
}
