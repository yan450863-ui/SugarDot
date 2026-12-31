package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Private per-session previews. Each atomic file contains both the metadata and the image. */
internal object PhotoStore {
    private const val day = 86_400_000L
    private const val capacity = 1_000_000_000L
    private val active = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private var nextSweep = 0L
    // Android may evict cache files. Reconcile this upper bound on each sweep.
    private var estimatedBytes = 0L
    data class Preview(val title: String, val page: String?, val bytes: ByteArray)

    fun key(owner: String, photo: ReplyPart.Photo): String? {
        if (owner.isBlank()) return null
        val identity = photo.imageRef ?: listOf(photo.source, photo.pageId, photo.query, photo.caption).joinToString("\u0000")
        val raw = "${owner.length}:$owner:${photo.imageRef != null}:$identity"
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    const val DIRECTORY = "public-previews-v1"
    private fun root(ctx: Context) = File(ctx.cacheDir, DIRECTORY)
    private fun idle(ctx: Context) = ctx.getSharedPreferences("visual-web", 0).getInt("photoDays", 30).coerceIn(1,365) * day
    fun pin(key: String, delta: Int) {
        active.compute(key) { _, n -> ((n ?: 0) + delta).takeIf { it > 0 } }
    }

    @Synchronized fun get(ctx: Context, key: String): Preview? {
        val file = File(root(ctx), key)
        if (!file.isFile) return null
        val now = System.currentTimeMillis()
        val size = file.length()
        return runCatching {
            require(size in 1..6_100_000 && now - file.lastModified() in 0 until idle(ctx))
            val entry = DataInputStream(file.inputStream().buffered()).use { input ->
                require(input.readLong() > now)
                input.readLong() // written at
                require(input.readInt() in 1..16000 && input.readInt() in 1..16000)
                val title = input.readUTF()
                val page = input.readUTF().ifBlank { null }
                // Regular file, including the bytes already buffered after the variable-length header.
                val remaining = input.available()
                require(remaining in 1..6_000_000)
                Preview(title, page, ByteArray(remaining).also { input.readFully(it) })
            }
            file.setLastModified(now)
            entry
        }.getOrElse {
            if (file.delete()) estimatedBytes = (estimatedBytes - size).coerceAtLeast(0L)
            null
        }
    }

    @Synchronized fun put(ctx: Context, key: String, title: String, page: String?, image: ByteArrayOutputStream,
                          width: Int, height: Int, expiry: Long) {
        if (image.size() !in 1..6_000_000) return
        val dir = root(ctx)
        dir.mkdirs()
        val temp = File.createTempFile("write", ".tmp", dir)
        try {
            DataOutputStream(temp.outputStream().buffered()).use {
                it.writeLong(expiry); it.writeLong(System.currentTimeMillis())
                it.writeInt(width); it.writeInt(height)
                it.writeUTF(title); it.writeUTF(page.orEmpty()); image.writeTo(it)
            }
            val target = File(dir, key)
            val delta = temp.length() - target.length()
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            estimatedBytes += delta
        } finally { temp.delete() }
        clean(ctx, true)
    }

    @Synchronized fun clean(ctx: Context, onWrite: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!onWrite && now < nextSweep) return
        val dir = root(ctx)
        if (now >= nextSweep || estimatedBytes > capacity) {
            sweep(dir, now, idle(ctx), capacity)
            nextSweep = now + day
        }
    }

    data class Usage(val total: Long, val reclaimable: Long)

    @Synchronized fun usage(ctx: Context, checkActive: () -> Unit = {}): Usage {
        var total = 0L
        var available = 0L
        for (file in root(ctx).listFiles().orEmpty()) {
            checkActive()
            if (!file.isFile) continue
            val size = file.length()
            total += size
            if (!active.containsKey(file.name)) available += size
        }
        estimatedBytes = total
        return Usage(total, available)
    }

    @Synchronized fun clearUnused(ctx: Context): Long = sweep(root(ctx), System.currentTimeMillis(), idle = 0, limit = 0)

    @Synchronized internal fun sweep(dir: File, now: Long, idle: Long, limit: Long): Long {
        data class Entry(val file: File, val size: Long, val modified: Long)
        var total = 0L
        var freed = 0L
        val keep = mutableListOf<Entry>()
        fun discard(file: File, size: Long) {
            if (!active.containsKey(file.name) && file.delete()) {
                total -= size
                freed += size
            }
        }
        for (file in dir.listFiles().orEmpty()) {
            if (!file.isFile) continue
            val size = file.length()
            total += size
            if (active.containsKey(file.name)) continue
            if (idle == 0L) {
                discard(file, size)
                continue
            }
            val modified = file.lastModified()
            val expired = now - modified >= idle || runCatching {
                DataInputStream(file.inputStream()).use { it.readLong() <= now }
            }.getOrDefault(true)
            if (expired) discard(file, size) else keep += Entry(file, size, modified)
        }
        if (total > limit) {
            keep.sortBy { it.modified }
            for (entry in keep) {
                if (total <= limit * 8 / 10) break
                discard(entry.file, entry.size)
            }
        }
        estimatedBytes = total
        return freed
    }
}
