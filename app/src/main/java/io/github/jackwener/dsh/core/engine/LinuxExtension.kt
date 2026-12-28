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
            KitDownload.clear(context)
        }
    }
}
