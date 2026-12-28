package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal object ProgrammingKit {
    private const val V2_SIZE = 356687500L
    private const val V2_HASH = "6882b6932ad34e311122059bd8a7c6139bc49a12ff7c5770d908e66d274814a2"

    enum class Version(val directory: String, val archive: String, val size: Long, val hash: String) {
        V1("sugar-android-java-1", "SugarDot-Android-Java-1.zip", 172768031L,
            "edab22e385fa86b999f84c5e2b87770576ca52538ec6b99ebd8ad701cee89ce9"),
        V2("sugar-android-2", "SugarDot-Android-2.zip", V2_SIZE, V2_HASH),
    }

    enum class State { Missing, Installed, Broken }

    data class Versions(val v1: State = State.Missing, val v2: State = State.Missing) {
        val active get() = when {
            v2 == State.Installed -> Version.V2
            v1 == State.Installed -> Version.V1
            else -> null
        }
        // Always remove the newer directory first, even when it is incomplete.
        val removable get() = when {
            v2 != State.Missing -> Version.V2
            v1 != State.Missing -> Version.V1
            else -> null
        }
        val state get() = when {
            active != null -> State.Installed
            removable != null -> State.Broken
            else -> State.Missing
        }
        fun accepts(version: Version) = v2 == State.Missing && (version == Version.V2 || v1 == State.Missing)
    }

    fun versions(root: File?) = if (root == null) Versions() else Store(root).versions()
    fun state(root: File?) = versions(root).state

    internal class Store(
        root: File,
        private val lstat: (File) -> FileKind = LinuxFsOps::lstat,
        private val removeTree: (File) -> Unit = LinuxFsOps::removeTree,
    ) {
        private val opt = File(root, "opt")

        fun versions() = Versions(inspect(Version.V1), inspect(Version.V2))

        // Check every intermediate directory too. A nested SDK symlink must not satisfy readiness.
        private fun regularFile(dir: File, path: String): Boolean {
            var current = dir
            for (part in path.split('/')) {
                if (lstat(current) != FileKind.DIRECTORY) return false
                current = File(current, part)
            }
            return lstat(current) == FileKind.FILE
        }

        fun inspect(version: Version): State {
            val dir = File(opt, version.directory)
            return try {
                if (lstat(opt) != FileKind.DIRECTORY) return State.Broken
                when (lstat(dir)) {
                    FileKind.NONE -> return State.Missing
                    FileKind.DIRECTORY -> Unit
                    else -> return State.Broken
                }
                val marker = File(dir, "ready")
                if (lstat(marker) != FileKind.FILE || marker.length() != 64L || marker.readText() != version.hash) return State.Broken
                if (!listOf("android.jar", "apksigner.jar", "d8.jar").all { regularFile(dir, it) }) return State.Broken
                if (version == Version.V2 && (!regularFile(dir, "gradle/lib/gradle-launcher-9.8.2.jar") ||
                        !regularFile(dir, "sdk/platforms/android-36/android.jar") ||
                        !regularFile(dir, "sdk/build-tools/36.0.0/dexdump"))) return State.Broken
                State.Installed
            } catch (_: IOException) {
                State.Broken
            }
        }

        fun remove(version: Version) {
            check(lstat(opt) == FileKind.DIRECTORY) { "请先修复 Linux v2" }
            check(versions().removable == version) { "编程工具版本已变化，请重新确认" }
            val dir = File(opt, version.directory)
            if (lstat(dir) == FileKind.DIRECTORY) {
                val legacy = File(dir, "debug.jks")
                if (lstat(legacy) != FileKind.NONE) {
                    val saved = File(opt, "sugar-android-debug.jks")
                    check(lstat(legacy) == FileKind.FILE && lstat(saved) == FileKind.NONE && legacy.renameTo(saved)) {
                        "无法保留原有调试签名，已停止移除编程工具"
                    }
                }
                removeTree(File(dir, "ready"))
            }
            removeTree(dir)
        }
    }

    fun remove(context: Context, version: Version) = LinuxToolsLifecycle.whileIdle {
        val root = LinuxRuntimeInstaller.installedRoot(context) ?: error("请先安装 Linux v2")
        Store(root).remove(version)
    }

    internal fun identify(size: Long, hash: String): Version? = Version.entries.firstOrNull {
        it.size > 0 && it.size == size && it.hash == hash
    }

    internal fun copyVerified(input: InputStream, output: OutputStream): Version {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        val limit = Version.entries.maxOf { it.size }
        var size = 0L
        val invalid = "编程工具包不匹配，请选择完整的 ${Version.V1.archive} 或 ${Version.V2.archive}"
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            size += n
            require(size <= limit) { invalid }
            digest.update(buffer, 0, n)
            output.write(buffer, 0, n)
        }
        return requireNotNull(identify(size, digest.digest().joinToString("") { "%02x".format(it) })) { invalid }
    }

    fun install(context: Context, uri: Uri) = LinuxToolsLifecycle.whileIdle {
        val root = LinuxRuntimeInstaller.installedRoot(context) ?: error("请先安装 Linux v2")
        val store = Store(root)
        val current = store.versions()
        check(current.accepts(Version.V2)) { "编程工具 V2 已存在，请先检查当前状态" }
        check(root.usableSpace >= 900L * 1024 * 1024) { "安装编程工具至少需要 900 MiB 可用空间" }
        val home = Files.createTempDirectory(context.cacheDir.toPath(), "android-kit-").toFile()
        try {
            val archive = File(home, "kit.zip")
            val source = context.contentResolver.openInputStream(uri) ?: error("无法读取编程工具包")
            val version = source.use { input -> archive.outputStream().use { copyVerified(input, it) } }
            if (version == Version.V2) check(root.usableSpace >= 1400L * 1024 * 1024) { "编程工具 V2 解压还需要约 1.4 GiB 可用空间" }
            check(current.accepts(version)) { "已保留编程工具 V1，请选择 ${Version.V2.archive} 升级" }
            val script = File(home, "install.py")
            context.assets.open("sugar_app.py").use { input -> script.outputStream().use { input.copyTo(it) } }
            val started = LinuxEngineLauncher.startCommand(context, root,
                listOf("/usr/bin/python3", "-I", script.path, "install-android", archive.path), home, privateHome = home)
            val process = started.process
            try {
                process.outputStream.close()
                val timeout = if (version == Version.V2) 600L else 180L
                check(process.waitFor(timeout, TimeUnit.SECONDS)) { "编程工具 $version 安装超时，请检查剩余空间" }
                check(process.exitValue() == 0 && store.inspect(version) == State.Installed) {
                    "编程工具 $version 安装失败，请检查 Linux v2、ARM64 兼容性和可用空间"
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
