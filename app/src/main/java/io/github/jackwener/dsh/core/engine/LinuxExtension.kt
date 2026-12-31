package io.github.jackwener.dsh.core.engine

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.FileVisitResult
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

internal object LinuxExtension {
    enum class Request { Install, Manage }

    private val pending = MutableStateFlow<Request?>(null)
    val request = pending.asStateFlow()

    fun requestInstall() { pending.compareAndSet(null, Request.Install) }
    fun requestManage() { pending.value = Request.Manage }
    fun dismiss() { pending.value = null }

    enum class Module { Linux, Android }

    private fun switches(context: Context) = context.getSharedPreferences("enhancement-modules", Context.MODE_PRIVATE)
    fun enabled(context: Context, module: Module) = switches(context).getBoolean(module.name, true)
    fun kitEnabled(context: Context) = enabled(context, Module.Linux) && enabled(context, Module.Android)

    // Settings are independent of the runtime directory. A repair must not opt a disabled user back in.
    fun setEnabled(context: Context, module: Module, enabled: Boolean) = LinuxToolsLifecycle.whileIdle {
        val root = LinuxRuntimeInstaller.installedRoot(context) ?: error("请先安装 Linux v2")
        if (module == Module.Android) {
            check(this.enabled(context, Module.Linux)) { "请先启用 Linux v2" }
            check(ProgrammingKit.state(root) == ProgrammingKit.State.Installed) { "请先安装编程工具" }
        }
        check(switches(context).edit().putBoolean(module.name, enabled).commit()) { "未能保存模块开关" }
    }

    private fun root(context: Context) = File(context.filesDir, LinuxV2Manifest.ROOT)
    private fun downloads(context: Context) = File(context.cacheDir, "linux-v2-download")

    fun needsRepair(context: Context): Boolean {
        val dir = root(context)
        return LinuxFsOps.lstat(dir) == FileKind.DIRECTORY && listOf("runtime", ".runtime.previous").any {
            LinuxFsOps.lstat(File(dir, it)) != FileKind.NONE
        }
    }

    // File sizes are estimates within user data. Never follow links or include download caches.
    data class Storage(val linux: Long, val kit: Long, val attachments: Long, val logs: Long)

    suspend fun storage(filesDir: File): Storage {
        val files = filesDir.canonicalFile
        val job = coroutineContext
        val linux = File(files, LinuxV2Manifest.ROOT).toPath()
        val tools = ProgrammingKit.Version.entries.map { linux.resolve("runtime/opt").resolve(it.directory) }
        var kit = 0L
        fun bytes(folder: File): Long {
            val root = folder.toPath()
            if (Files.notExists(root) || folder.canonicalFile != folder.absoluteFile) return 0L
            var total = 0L
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    if (file == root) throw exc
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    job.ensureActive()
                    if (attrs.isRegularFile) {
                        if (root == linux && tools.any { file.startsWith(it) }) kit += attrs.size()
                        else total += attrs.size()
                    }
                    return FileVisitResult.CONTINUE
                }
            })
            return total
        }
        val runtime = bytes(linux.toFile())
        val attachments = bytes(File(files, "shots")) + bytes(File(files, "dsh-home/attachments/v1"))
        return Storage(runtime, kit, attachments, bytes(File(files, "logs")))
    }

    fun remove(context: Context, confirmed: Boolean) {
        if (!confirmed) return
        LinuxToolsLifecycle.whileIdle {
            LinuxRuntimeInstaller.remove(context)
            LinuxFsOps.removeTree(downloads(context))
            KitDownload.clear(context)
        }
    }
}
