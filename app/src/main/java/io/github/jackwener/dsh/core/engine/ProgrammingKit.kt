package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal object ProgrammingKit {
    private const val SIZE = 172768031L
    private const val HASH = "edab22e385fa86b999f84c5e2b87770576ca52538ec6b99ebd8ad701cee89ce9"
    private const val NAME = "sugar-android-java-1"
    enum class State { Missing, Installed, Broken }

    private fun directory(root: File): File {
        val opt = File(root, "opt")
        check(LinuxFsOps.lstat(opt) == FileKind.DIRECTORY) { "请先修复 Linux v2" }
        return File(opt, NAME)
    }

    fun state(root: File?): State {
        if (root == null) return State.Missing
        val dir = directory(root)
        when (LinuxFsOps.lstat(dir)) {
            FileKind.NONE -> return State.Missing
            FileKind.DIRECTORY -> Unit
            else -> return State.Broken
        }
        val marker = File(dir, "ready")
        return if (LinuxFsOps.lstat(marker) == FileKind.FILE && marker.length() == 64L && marker.readText() == HASH &&
            listOf("android.jar", "apksigner.jar", "d8.jar").all { LinuxFsOps.lstat(File(dir, it)) == FileKind.FILE }
        ) State.Installed else State.Broken
    }

    fun remove(context: Context) = LinuxToolsLifecycle.whileIdle {
        val root = LinuxRuntimeInstaller.installedRoot(context) ?: error("请先安装 Linux v2")
        val dir = directory(root)
        if (LinuxFsOps.lstat(dir) == FileKind.DIRECTORY) {
            val legacy = File(dir, "debug.jks")
            if (LinuxFsOps.lstat(legacy) != FileKind.NONE) {
                val saved = File(dir.parentFile, "sugar-android-debug.jks")
                check(LinuxFsOps.lstat(legacy) == FileKind.FILE && LinuxFsOps.lstat(saved) == FileKind.NONE &&
                    legacy.renameTo(saved)) { "无法保留原有调试签名，已停止移除编程工具" }
            }
            LinuxFsOps.removeTree(File(dir, "ready"))
        }
        LinuxFsOps.removeTree(dir)
    }

    internal fun copyVerified(input: InputStream, output: OutputStream) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        var size = 0L
        val invalid = "编程工具包不匹配，请选择完整的 SugarDot-Android-Java-1.zip"
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            size += n
            require(size <= SIZE) { invalid }
            digest.update(buffer, 0, n)
            output.write(buffer, 0, n)
        }
        require(size == SIZE && digest.digest().joinToString("") { "%02x".format(it) } == HASH) { invalid }
    }

    fun install(context: Context, uri: Uri) = LinuxToolsLifecycle.whileIdle {
        val root = LinuxRuntimeInstaller.installedRoot(context) ?: error("请先安装 Linux v2")
        check(state(root) == State.Missing) { "编程工具已存在，请先检查当前状态" }
        check(root.usableSpace >= 900L * 1024 * 1024) { "安装编程工具需要约 900 MiB 可用空间" }
        val home = Files.createTempDirectory(context.cacheDir.toPath(), "android-kit-").toFile()
        try {
            val archive = File(home, "kit.zip")
            val source = context.contentResolver.openInputStream(uri) ?: error("无法读取编程工具包")
            source.use { input -> archive.outputStream().use { copyVerified(input, it) } }
            val script = File(home, "install.py")
            context.assets.open("sugar_app.py").use { input -> script.outputStream().use { input.copyTo(it) } }
            val started = LinuxEngineLauncher.startCommand(context, root,
                listOf("/usr/bin/python3", "-I", script.path, "install-android", archive.path), home, privateHome = home)
            val process = started.process
            try {
                process.outputStream.close()
                check(process.waitFor(180, TimeUnit.SECONDS)) { "编程工具安装超时，请检查剩余空间" }
                check(process.exitValue() == 0 && state(root) == State.Installed) {
                    "编程工具安装失败，请检查 Linux v2、ARM64 兼容性和可用空间"
                }
            } finally {
                terminateLinuxProcess(process, stop = started::stop)
                process.inputStream.close()
                process.errorStream.close()
            }
        } finally {
            LinuxFsOps.removeTree(home)
        }
    }
}
