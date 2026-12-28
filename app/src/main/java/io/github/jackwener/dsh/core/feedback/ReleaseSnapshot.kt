package io.github.jackwener.dsh.core.feedback

import io.github.jackwener.dsh.core.workspace.agentExportSegments
import io.github.jackwener.dsh.core.workspace.exportSource
import io.github.jackwener.dsh.core.workspace.openSource
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink

/** Keep the exact bytes shown for approval on an unlinked, app-private file descriptor. */
internal class ReleaseSnapshot private constructor(
    val name: String, val size: Long, val sha256: String, private val data: FileChannel,
) : Closeable {
    override fun close() = data.close()
    fun body(current: () -> Boolean) = object : RequestBody() {
        override fun isOneShot() = true
        override fun contentType() = "application/octet-stream".toMediaType()
        override fun contentLength() = size
        override fun writeTo(sink: BufferedSink) {
            val buffer = ByteBuffer.allocate(64 * 1024)
            while (true) {
                if (!current()) throw java.io.IOException("Upload interrupted")
                buffer.clear()
                val count = data.read(buffer)
                if (count < 0) break
                sink.write(buffer.array(), 0, count)
            }
        }
    }
    companion object {
        fun pathParts(path: String): List<String> = agentExportSegments(path).also { parts ->
            require(path.length <= 512 && parts.none { it.startsWith('.') || it.any { c -> c.category == CharCategory.FORMAT } })
            require(parts.last().matches(Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,179}")))
            require(parts.last().substringAfterLast('.').lowercase() in setOf(
                "apk", "aab", "hap", "app", "exe", "msi", "dmg", "deb", "zip", "tar", "gz", "xz", "tgz", "zst",
                "7z", "jar", "aar", "sha256", "json", "txt", "md", "pdf", "png", "jpg", "webp", "mp4"))
        }
        suspend fun prepare(root: File, path: String, cache: File): ReleaseSnapshot {
            val source = exportSource(root.canonicalFile, pathParts(path))
            return openSource(source).use { snapshot(it, cache, source.name, source.length()) }
        }
        internal suspend fun snapshot(input: InputStream, cache: File, name: String, length: Long): ReleaseSnapshot {
            require(length in 1L..2_147_483_647L && cache.usableSpace > length + 32L * 1024 * 1024)
            val temp = File.createTempFile("release-", ".part", cache)
            val data = FileChannel.open(temp.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE,
                StandardOpenOption.DELETE_ON_CLOSE)
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                val job = currentCoroutineContext()
                while (true) {
                    job.ensureActive()
                    val count = input.read(buffer)
                    if (count == -1) break
                    check(data.position() + count <= length)
                    val chunk = ByteBuffer.wrap(buffer, 0, count)
                    while (chunk.hasRemaining()) data.write(chunk)
                    digest.update(buffer, 0, count)
                }
                check(data.position() == length)
                data.position(0)
                return ReleaseSnapshot(name, length, digest.digest().joinToString("") { "%02x".format(it) }, data)
            } catch (failure: Throwable) {
                data.close()
                temp.delete()
                throw failure
            }
        }
    }
}
