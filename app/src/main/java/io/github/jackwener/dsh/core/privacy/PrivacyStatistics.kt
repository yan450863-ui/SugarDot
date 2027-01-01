package io.github.jackwener.dsh.core.privacy

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

enum class PrivacyDestination { Model, Search }

data class PrivacyStatsKey(val destination: PrivacyDestination, val providerId: String)

data class PrivacyStatsRow(
    val key: PrivacyStatsKey,
    val checked: Long,
    val maskedRequests: Long,
    val maskedValues: Long,
    val unchanged: Long,
    val disabled: Long,
    val failed: Long,
    val measured: Long = 0,
    val micros: Long = 0,
    val tokens: Long = 0,
    val reused: Long = 0,
    val lookups: Long = 0,
    val hits: Long = 0,
    val scans: Long = 0,
    val fallbacks: Long = 0,
) {
    internal fun merge(other: PrivacyStatsRow) = copy(
        checked = add(checked, other.checked),
        maskedRequests = add(maskedRequests, other.maskedRequests),
        maskedValues = add(maskedValues, other.maskedValues),
        unchanged = add(unchanged, other.unchanged),
        disabled = add(disabled, other.disabled),
        failed = add(failed, other.failed),
        measured = add(measured, other.measured),
        micros = add(micros, other.micros),
        tokens = add(tokens, other.tokens),
        reused = add(reused, other.reused),
        lookups = add(lookups, other.lookups),
        hits = add(hits, other.hits),
        scans = add(scans, other.scans),
        fallbacks = add(fallbacks, other.fallbacks),
    )

    private fun add(first: Long, second: Long) = (first + second).coerceAtMost(PrivacyStatistics.MAX_COUNT)
}

class PrivacyStatistics @Inject constructor(@ApplicationContext private val context: Context) {
    suspend fun read(): List<PrivacyStatsRow> = withContext(Dispatchers.IO) { read(context) }

    suspend fun clear() = withContext(Dispatchers.IO) { clear(context) }

    companion object {
        internal const val MAX_COUNT = 9_007_199_254_740_991L
        private const val MAX_SHARD_BYTES = 128 * 1024
        private const val MAX_SHARD_ROWS = 256
        private val epochPattern = Regex("[a-f0-9]{32}")
        private val shardPattern = Regex("counts-([a-f0-9]{32})-[a-f0-9]{32}\\.json")
        private val providerPattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,79}")
        private val processLock = Any()

        fun environment(context: Context): Map<String, String> = locked(context) { directory ->
            ensureEpoch(directory)
            mapOf("DSH_PRIVACY_STATS_DIR" to directory.absolutePath)
        }

        internal fun read(context: Context): List<PrivacyStatsRow> = locked(context) { directory ->
            val epoch = ensureEpoch(directory)
            val totals = mutableMapOf<PrivacyStatsKey, PrivacyStatsRow>()
            Files.newDirectoryStream(directory.toPath(), "counts-$epoch-*.json").use { shards ->
                for (path in shards) {
                    if (!shardPattern.matches(path.fileName.toString()) || !Files.isRegularFile(path, NOFOLLOW_LINKS)) continue
                    try {
                        Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
                            // Bound the read independently of file metadata.
                            val bytes = input.readBounded(MAX_SHARD_BYTES + 1)
                            if (bytes.size <= MAX_SHARD_BYTES) {
                                for (decoded in decodeShard(bytes.toString(Charsets.UTF_8), epoch)) {
                                    val row = decoded.withCanonicalProvider()
                                    totals.merge(row.key, row, PrivacyStatsRow::merge)
                                }
                            }
                        }
                    } catch (_: IOException) {
                        // A single unavailable shard should not hide other providers' counts.
                    } catch (_: JSONException) {
                        // An invalid shard contributes no counts.
                    }
                }
            }
            totals.values.sortedWith(compareBy({ it.key.destination }, { it.key.providerId }))
        }

        internal fun clear(context: Context) = locked(context) { directory ->
            val epoch = replaceEpoch(directory)
            // An old request may still finish. Its shard is ignored if it appears after this cleanup.
            runCatching {
                Files.newDirectoryStream(directory.toPath(), "counts-*.json").use { shards ->
                    for (path in shards) {
                        val oldEpoch = shardPattern.matchEntire(path.fileName.toString())?.groupValues?.get(1)
                        if (oldEpoch != null && oldEpoch != epoch) runCatching { Files.deleteIfExists(path) }
                    }
                }
            }
            Unit
        }

        private fun directory(context: Context) = File(context.filesDir, "dsh-home/android/privacy-stats")

        private fun <T> locked(context: Context, action: (File) -> T): T = synchronized(processLock) {
            val directory = directory(context)
            val path = directory.toPath()
            if (!Files.exists(path, NOFOLLOW_LINKS)) Files.createDirectories(path)
            if (!Files.isDirectory(path, NOFOLLOW_LINKS)) throw IOException("Privacy statistics directory is unavailable")
            RandomAccessFile(File(context.noBackupFilesDir, "privacy-statistics.lock"), "rw").use { lock ->
                lock.channel.lock().use { action(directory) }
            }
        }

        private fun ensureEpoch(directory: File): String {
            val path = File(directory, "epoch").toPath()
            if (!Files.exists(path, NOFOLLOW_LINKS)) return replaceEpoch(directory)
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw IOException("Invalid privacy statistics generation")
            val value = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readBounded(33) }.toString(Charsets.UTF_8)
            if (!epochPattern.matches(value)) throw IOException("Invalid privacy statistics generation")
            return value
        }

        private fun replaceEpoch(directory: File): String {
            val epoch = UUID.randomUUID().toString().replace("-", "")
            val pending = File.createTempFile(".epoch-", ".tmp", directory)
            try {
                FileOutputStream(pending).use { output ->
                    output.write(epoch.toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
                Files.move(pending.toPath(), File(directory, "epoch").toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                pending.delete()
            }
            return epoch
        }

        private fun decodeShard(text: String, epoch: String): List<PrivacyStatsRow> {
            val json = JSONObject(text)
            if (json.opt("version") != 1 || json.opt("epoch") != epoch) return emptyList()
            val entries = json.optJSONArray("rows") ?: return emptyList()
            if (entries.length() > MAX_SHARD_ROWS) return emptyList()
            val keys = mutableSetOf<PrivacyStatsKey>()
            val rows = mutableListOf<PrivacyStatsRow>()
            for (index in 0 until entries.length()) {
                val row = entries.optJSONObject(index)?.let(::decodeRow) ?: continue
                if (!keys.add(row.key)) return emptyList()
                rows.add(row)
            }
            return rows
        }

        private fun InputStream.readBounded(maxBytes: Int): ByteArray {
            val buffer = ByteArray(minOf(4096, maxBytes))
            val output = ByteArrayOutputStream()
            while (output.size() < maxBytes) {
                val read = read(buffer, 0, minOf(buffer.size, maxBytes - output.size()))
                if (read <= 0) break
                output.write(buffer, 0, read)
            }
            return output.toByteArray()
        }

        private fun decodeRow(json: JSONObject): PrivacyStatsRow? {
            val kind = when (json.opt("kind")) {
                "model" -> PrivacyDestination.Model
                "search" -> PrivacyDestination.Search
                else -> return null
            }
            val provider = json.opt("providerId") as? String ?: return null
            if (!providerPattern.matches(provider)) return null
            val checked = json.counter("checked") ?: return null
            val masked = json.counter("maskedRequests") ?: return null
            val values = json.counter("maskedValues") ?: return null
            val unchanged = json.counter("unchanged") ?: return null
            val disabled = json.counter("disabled") ?: return null
            val failed = json.counter("failed") ?: return null
            if (checked != (masked + unchanged).coerceAtMost(MAX_COUNT) || values < masked) return null
            val row = PrivacyStatsRow(PrivacyStatsKey(kind, provider), checked, masked, values, unchanged, disabled, failed)
            if (!json.has("measured")) return row
            val measured = json.counter("measured") ?: return row
            val micros = json.counter("micros") ?: return row
            val tokens = json.counter("tokens") ?: return row
            val reused = json.counter("reused") ?: return row
            val lookups = json.counter("lookups") ?: return row
            val hits = json.counter("hits") ?: return row
            val scans = if (json.has("scans")) json.counter("scans") ?: return row else 0L
            val fallbacks = if (json.has("fallbacks")) json.counter("fallbacks") ?: return row else 0L
            if (measured !in 1..checked || reused > tokens || hits > lookups || fallbacks > scans || scans > measured) return row
            return row.copy(measured = measured, micros = micros, tokens = tokens, reused = reused,
                lookups = lookups, hits = hits, scans = scans, fallbacks = fallbacks)
        }

        private fun JSONObject.counter(name: String): Long? = when (val value = opt(name)) {
            is Int -> value.toLong().takeIf { it in 0..MAX_COUNT }
            is Long -> value.takeIf { it in 0..MAX_COUNT }
            else -> null
        }

        private fun PrivacyStatsRow.withCanonicalProvider() = if (key.destination == PrivacyDestination.Model &&
            (key.providerId == "deepseek-official" || key.providerId == "deepseek-account")) {
            copy(key = key.copy(providerId = NATIVE_DEEPSEEK))
        } else this
    }
}
