package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.net.Uri
import android.os.Build
import com.github.luben.zstd.ZstdInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

internal class LinuxDependencyMissingException : LinuxV2Exception("请先下载或导入 ARM64 Linux v2 依赖包")

internal object LinuxRuntimeInstaller {
    private fun store(context: Context, maintenance: Boolean = false) = LinuxV2Store(context.filesDir, {
        if (maintenance) LinuxV2Manifest.forMaintenance(context) else LinuxV2Manifest.active(context)
    })

    @Synchronized
    fun update(context: Context, target: LinuxV2Manifest, archive: File, progress: (Long, Long) -> Unit) {
        val current = LinuxV2Manifest.active(context)
        if (target.index == null || LinuxV2Manifest.revision(target.release) <= LinuxV2Manifest.revision(current.release)) {
            throw LinuxV2Exception("Linux v2 版本已变化，请重新检查更新")
        }
        val staged = LinuxV2Store(context.filesDir, { target })
        staged.importPackage({ archive.inputStream() }, progress)
        staged.install(true, ::extract) { smoke(context, it) }
    }

    /** Read-only, including when a verified package is cached or an installation was interrupted. */
    fun installedRoot(context: Context): File? = runCatching { store(context).installedRoot() }.getOrNull()

    fun isRuntimeInstalled(context: Context): Boolean = installedRoot(context) != null

    fun isPackageAvailable(context: Context): Boolean = runCatching {
        store(context).isPackageAvailable()
    }.getOrDefault(false)

    @Synchronized
    fun install(context: Context): File = prepare(context, repair = false)

    /** Explicit maintenance only. No status query or initial installation may invoke this path. */
    @Synchronized
    fun repair(context: Context): File = prepare(context, repair = true)

    @Synchronized
    fun remove(context: Context) = operation("Linux v2 卸载失败，请重试") {
        store(context).remove()
    }

    private fun prepare(context: Context, repair: Boolean): File = operation("Linux v2 解包或安装失败") {
        store(context, maintenance = repair).install(repair, ::extract) { staged -> smoke(context, staged) }
    }

    @Synchronized
    fun importPackage(context: Context, uri: Uri, onProgress: (copiedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }) {
        operation("无法读取 Linux v2 依赖包，请检查文件是否完整") {
            store(context, maintenance = true).importPackage({
                context.contentResolver.openInputStream(uri) ?: throw LinuxV2Exception("无法打开选择的 Linux v2 依赖包")
            }, onProgress)
        }
    }

    fun runtimeAbi(context: Context): String {
        val nativeArch = File(context.applicationInfo.nativeLibraryDir).name
        return when (nativeArch) {
            "arm64" -> LinuxV2Manifest.ABI
            "x86_64" -> "x86_64"
            else -> Build.SUPPORTED_ABIS.firstOrNull() ?: throw LinuxV2Exception("手机没有可用的 ABI")
        }
    }

    private inline fun <T> operation(message: String, action: () -> T): T = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: LinuxV2Exception) {
        throw e
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw LinuxV2Exception("Linux v2 安装已中断", e)
    } catch (e: Exception) {
        val reason = if (e is IOException && e.message.orEmpty().contains("ENOSPC")) "Linux v2 存储空间不足" else message
        throw LinuxV2Exception(reason, e)
    }

    private fun extract(file: File, layer: LinuxV2File, target: File) {
        val stats = file.inputStream().buffered().use { archive ->
            ZstdInputStream(archive).buffered().use { tar -> TarExtractor(LinuxFsOps).extract(tar, target) }
        }
        if (stats.bytes != layer.unpackedSize || stats.entries != layer.entries) {
            throw LinuxV2Exception("Linux v2 解包结果与签名清单不匹配")
        }
    }

    internal val smokeCommand = listOf("/bin/bash", "--noprofile", "--norc", "-c", """
        /usr/bin/python3 -IB -c 'import ssl, sqlite3, readline, venv, ensurepip' || exit 41
        /usr/local/bin/node -e 'require("node:fs")' || exit 42
        /usr/bin/git --version >/dev/null || exit 43
        printf 'linux-v2-ok\n'
    """.trimIndent())

    private fun smoke(context: Context, rootfs: File) = operation("Linux v2 启动自检失败，请检查设备兼容性") {
        val home = Files.createTempDirectory(context.cacheDir.toPath(), "linux-v2-check-").toFile()
        try {
            val started = LinuxEngineLauncher.startCommand(context, rootfs, smokeCommand, home, privateHome = home)
            val process = started.process
            try {
                process.outputStream.close()
                if (!process.waitFor(90, TimeUnit.SECONDS)) throw LinuxV2Exception("Linux v2 启动自检超时")
                val tool = when (process.exitValue()) {
                    0 -> if (process.inputStream.bufferedReader().use { it.readLine() } == "linux-v2-ok") null else "Bash"
                    41 -> "Python"
                    42 -> "Node.js"
                    43 -> "Git"
                    else -> "Bash 或 PRoot"
                }
                if (tool != null) throw LinuxV2Exception("Linux v2 的 $tool 自检失败，退出码 ${process.exitValue()}")
            } finally {
                terminateLinuxProcess(process, stop = started::stop)
                runCatching { process.inputStream.close() }
                runCatching { process.errorStream.close() }
            }
        } finally {
            runCatching { LinuxFsOps.removeTree(home) }
        }
    }
}
