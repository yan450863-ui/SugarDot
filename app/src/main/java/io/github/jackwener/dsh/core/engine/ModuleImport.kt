package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.net.Uri
import io.github.jackwener.dsh.core.update.ReleaseAsset
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** A single bounded read of an untrusted picker URI. Never dispatch on its file name or MIME type. */
internal object ModuleImport {
    enum class Kind { Linux, Java, Android }
    data class Fingerprint(val size: Long, val sha256: String)
    data class Verified(val kind: Kind, val file: File, val update: LinuxV2Manifest? = null)
    private const val LIMIT = 400L * 1024 * 1024

    fun identify(input: Fingerprint, linux: ReleaseAsset): Kind? = when {
        input.size == linux.size && input.sha256 == linux.sha256 -> Kind.Linux
        else -> when (ProgrammingKit.identify(input.size, input.sha256)) {
            ProgrammingKit.Version.V1 -> Kind.Java
            ProgrammingKit.Version.V2 -> Kind.Android
            null -> null
        }
    }

    internal fun copy(input: InputStream, output: OutputStream, limit: Long = LIMIT, progress: (Long) -> Unit): Fingerprint {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        var size = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            size += n
            require(size <= limit) { "所选文件过大，请选择 Linux v2 或编程工具的完整 ZIP 包。" }
            output.write(buffer, 0, n)
            digest.update(buffer, 0, n)
            progress(size)
        }
        return Fingerprint(size, digest.digest().joinToString("") { "%02x".format(it) })
    }

    suspend fun read(context: Context, uri: Uri, progress: (Long) -> Unit): Verified {
        val temp = File.createTempFile("module-import-", ".zip", context.cacheDir)
        val ctx = currentCoroutineContext()
        try {
            val stream = context.contentResolver.openInputStream(uri) ?: error("无法打开所选文件。")
            val id = stream.use { input -> temp.outputStream().use { output ->
                copy(input, output) { n -> ctx.ensureActive(); progress(n) }
            } }
            val current = LinuxV2Manifest.forMaintenance(context)
            identify(id, current.download)?.let { return Verified(it, temp) }
            // Newer Linux archives carry signed layers, but the ZIP hash lives in the independent index.
            val hasLayers = runCatching { ZipFile(temp).use { it.getEntry("linux-v2/layers.json") != null } }.getOrDefault(false)
            if (hasLayers) {
                val candidate = LinuxDependencyDownload.checkUpdate(context)
                if (candidate != null && identify(id, candidate.download) == Kind.Linux)
                    return Verified(Kind.Linux, temp, candidate)
            }
            error("请选择 Linux v2 或编程工具的完整 ZIP 安装包。JSON 只是清单。没有编程工具 ZIP 时，请在增强模块中点「安装」。")
        } catch (e: Throwable) {
            temp.delete()
            throw e
        }
    }
}
