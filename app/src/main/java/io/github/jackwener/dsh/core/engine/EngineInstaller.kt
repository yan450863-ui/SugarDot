package io.github.jackwener.dsh.core.engine

import android.content.Context
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Unpacks assets/engine.zip into files/engine/<sha> once per engine build. Runs in :engine. */
object EngineInstaller {
    fun install(context: Context): File {
        val updates = io.github.jackwener.dsh.core.update.EngineUpdates(context)
        updates.activate()
        updates.selected()?.let { return updates.store.directory(it) }
        val sha = updates.host.bundledSha.take(16)
        val root = File(context.filesDir, "engine")
        val dir = File(root, sha)
        val marker = File(dir, ".installed")
        if (marker.isFile && marker.readText() == sha) return dir
        dir.deleteRecursively()
        check(dir.mkdirs()) { "Cannot prepare bundled engine" }
        try {
            unpackEngine(context.assets.open("engine.zip"), dir)
            marker.writeText(sha)
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
        // Only retire a previous bundled installation after its replacement is complete.
        root.listFiles()?.filter { it.name != sha && it.name.matches(Regex("[0-9a-f]{16}")) &&
            File(it, ".installed").isFile }?.forEach { it.deleteRecursively() }
        return dir
    }
}

/** The bundled archive is sorted by path, so adjacent entries often share a parent. */
internal fun unpackEngine(input: InputStream, dir: File) {
    ZipInputStream(input.buffered()).use { zip ->
        val prefix = dir.canonicalPath + File.separator
        val buffer = ByteArray(32 * 1024)
        var lastParent: File? = null
        while (true) {
            val entry = zip.nextEntry ?: break
            val out = File(dir, entry.name).canonicalFile
            require(out.path.startsWith(prefix)) { "Invalid engine entry: ${entry.name}" }
            val parent = if (entry.isDirectory) out else requireNotNull(out.parentFile)
            if (parent != lastParent) {
                check(parent.isDirectory || parent.mkdirs()) { "Cannot prepare engine directory" }
                lastParent = parent
            }
            if (!entry.isDirectory) out.outputStream().use { stream ->
                while (true) {
                    val size = zip.read(buffer)
                    if (size < 0) break
                    stream.write(buffer, 0, size)
                }
            }
        }
    }
}
