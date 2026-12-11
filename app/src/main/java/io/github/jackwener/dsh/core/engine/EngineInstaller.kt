package io.github.jackwener.dsh.core.engine

import android.content.Context
import java.io.File
import java.util.zip.ZipInputStream

/** Unpacks assets/engine.zip into files/engine/<sha> once per engine build. Runs in :engine. */
object EngineInstaller {
    fun install(context: Context): File {
        val updates = io.github.jackwener.dsh.core.update.EngineUpdates(context)
        updates.activate()
        updates.selected()?.let { return updates.store.directory(it) }
        val sha = context.assets.open("engine.sha256").bufferedReader().readText().trim().take(16)
        val root = File(context.filesDir, "engine")
        val dir = File(root, sha)
        val marker = File(dir, ".installed")
        if (!marker.exists()) {
            root.listFiles()?.filter { it.name != sha }?.forEach { it.deleteRecursively() }
            dir.deleteRecursively()
            dir.mkdirs()
            ZipInputStream(context.assets.open("engine.zip").buffered()).use { zip ->
                generateSequence { zip.nextEntry }.forEach { e ->
                    val out = File(dir, e.name).canonicalFile
                    require(out.path.startsWith(dir.canonicalPath)) { "bad entry ${e.name}" }
                    if (e.isDirectory) out.mkdirs() else {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { zip.copyTo(it) }
                    }
                }
            }
            marker.writeText(sha)
        }
        return dir
    }
}
