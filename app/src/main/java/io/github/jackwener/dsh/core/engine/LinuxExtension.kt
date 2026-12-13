package io.github.jackwener.dsh.core.engine

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.file.Files

internal object LinuxExtension {
    enum class Request { Install, Manage }

    private val pending = MutableStateFlow<Request?>(null)
    val request = pending.asStateFlow()

    fun requestInstall() { pending.compareAndSet(null, Request.Install) }
    fun requestManage() { pending.value = Request.Manage }
    fun dismiss() { pending.value = null }

    private fun root(context: Context) = File(context.filesDir, LinuxV2Manifest.ROOT)
    private fun downloads(context: Context) = File(context.cacheDir, "linux-v2-download")

    fun needsRepair(context: Context): Boolean {
        val dir = root(context)
        return LinuxFsOps.lstat(dir) == FileKind.DIRECTORY && listOf("runtime", ".runtime.previous").any {
            LinuxFsOps.lstat(File(dir, it)) != FileKind.NONE
        }
    }

    fun storage(context: Context): Long = listOf(root(context), downloads(context)).sumOf { dir ->
        if (LinuxFsOps.lstat(dir) != FileKind.DIRECTORY) return@sumOf 0L
        Files.walk(dir.toPath()).use { paths ->
            paths.mapToLong { path ->
                val file = path.toFile()
                if (LinuxFsOps.lstat(file) == FileKind.FILE) file.length() else 0L
            }.sum()
        }
    }

    fun remove(context: Context, confirmed: Boolean) {
        if (!confirmed) return
        LinuxToolsLifecycle.whileIdle {
            LinuxRuntimeInstaller.remove(context)
            LinuxFsOps.removeTree(downloads(context))
        }
    }
}
