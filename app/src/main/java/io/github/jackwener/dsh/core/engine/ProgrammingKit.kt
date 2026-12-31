package io.github.jackwener.dsh.core.engine

import android.content.Context
import io.github.jackwener.dsh.core.update.Sha256
import java.nio.file.StandardOpenOption
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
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

    data class Versions(val v1: State = State.Missing, val v2: State = State.Missing,
        val revision: Int = if (v2 == State.Installed) KitSources.BASE else 0) {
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
        fun accepts(version: Version, candidate: Int = KitSources.BASE) = when (version) {
            Version.V1 -> v2 == State.Missing && v1 != State.Installed
            Version.V2 -> v2 != State.Installed || candidate > revision
        }
    }

    fun versions(root: File?) = if (root == null) Versions() else Store(root).versions()
    fun state(root: File?) = versions(root).state

    internal class Store(
        root: File,
        private val lstat: (File) -> FileKind = LinuxFsOps::lstat,
        private val removeTree: (File) -> Unit = LinuxFsOps::removeTree,
    ) {
        private val opt = File(root, "opt")

        fun versions(): Versions {
            val v2 = inspect(Version.V2)
            val receipt = File(File(opt, Version.V2.directory), ".revision")
            val revision = if (v2 != State.Installed) 0 else if (lstat(receipt) == FileKind.NONE) KitSources.BASE
                else if (lstat(receipt) == FileKind.FILE && receipt.length() in 1..5L)
                    receipt.readText().toIntOrNull()?.takeIf { it in KitSources.BASE..99999 } ?: 0 else 0
            return Versions(inspect(Version.V1), if (v2 == State.Installed && revision == 0) State.Broken else v2, revision)
        }

        // Check every intermediate directory too. A nested SDK symlink must not satisfy readiness.
        private fun regularFile(dir: File, path: String): Boolean {
            var current = dir
            for (part in path.split('/')) {
                if (lstat(current) != FileKind.DIRECTORY) return false
                current = File(current, part)
            }
            return lstat(current) == FileKind.FILE
        }

        fun inspect(version: Version): State = inspectDir(version, File(opt, version.directory))

        private fun inspectDir(version: Version, dir: File): State {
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

        /** Install into a sibling. The live compiler and its signing key survive every failed preparation. */
        fun stage(version: Version, revision: Int, prepare: (File) -> Unit) {
            check(lstat(opt) == FileKind.DIRECTORY) { "请先修复 Linux v2" }
            val target = File(opt, version.directory)
            val next = File(opt, "." + version.directory + ".pending")
            val previous = File(opt, "." + version.directory + ".previous")
            if (lstat(previous) != FileKind.NONE) {
                if (lstat(target) == FileKind.NONE) check(previous.renameTo(target)) { "未能恢复旧版编程工具" }
                else {
                    check(inspect(version) == State.Installed) { "旧版工具仍在备份中，已停止更新" }
                    removeTree(previous)
                }
            }
            val before = versions()
            check(before.accepts(version, revision)) { "已安装相同或更高版本的编程工具" }
            val wasPresent = lstat(target) != FileKind.NONE
            if (wasPresent) check(lstat(target) == FileKind.DIRECTORY) { "编程工具目录异常，请先检查原安装" }
            if (lstat(next) != FileKind.NONE) removeTree(next)
            try {
                prepare(next)
                check(lstat(next) == FileKind.DIRECTORY && inspectDir(version, next) == State.Installed) {
                    "编程工具未通过安装检查，已保留原版本。"
                }
                // Older versions could store the debug key inside the kit. Copy only a regular file.
                val key = File(target, "debug.jks")
                if (wasPresent && lstat(key) != FileKind.NONE) {
                    check(lstat(key) == FileKind.FILE && lstat(File(next, "debug.jks")) == FileKind.NONE) {
                        "无法保留原有调试签名，已停止更新"
                    }
                    Files.copy(key.toPath(), File(next, "debug.jks").toPath())
                }
                if (wasPresent) check(target.renameTo(previous)) { "无法备份旧版编程工具" }
                if (!next.renameTo(target)) {
                    if (wasPresent) check(previous.renameTo(target)) { "原版本已备份，请重新打开增强模块后重试。" }
                    error("无法启用编程工具，已保留原版本。")
                }
                if (wasPresent) runCatching { removeTree(previous) }
            } finally {
                if (lstat(next) != FileKind.NONE) runCatching { removeTree(next) }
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

    // Only the private picker copy is disposable. Downloaded components must survive a retry.
    internal fun stageInput(source: File, target: File, disposable: Boolean) {
        if (disposable && source.renameTo(target)) return
        source.copyTo(target)
    }

    /** An import has already been copied to a private file and identified by length and digest. */
    fun install(context: Context, archive: File, version: Version) = withInstaller(context, version) { root, home, store ->
        check(identify(archive.length(), Sha256.of(archive)) == version) { "导入包校验失败" }
        val input = File(home, "kit.zip")
        stageInput(archive, input, disposable = true)
        store.stage(version, if (version == Version.V2) KitSources.BASE else 1) {
            runInstaller(context, root, home, version, "sugar_app.py", "stage-android", input.path)
        }
    }

    fun installOnline(context: Context, plan: KitSources, files: Map<String, File>) =
        withInstaller(context, Version.V2) { root, home, store ->
            check(home.usableSpace >= plan.size + (1400L shl 20)) { "编程工具安装空间不足，请腾出 2 GB 后重试。已下载的组件会保留。" }
            val sources = File(home, "sources").apply { check(mkdir()) { "无法创建编程工具组件目录，请检查可用空间后重试。" } }
            for ((name, artifact) in plan.parts) {
                val part = files.getValue(name)
                check(LinuxFsOps.lstat(part) == FileKind.FILE && part.length() == artifact.size && Sha256.of(part) == artifact.sha256) {
                    "$name 校验失败，已保留原版本。"
                }
                stageInput(part, File(sources, name), disposable = false)
            }
            store.stage(Version.V2, plan.revision) { pending ->
                runInstaller(context, root, home, Version.V2, "sugar_kit_install.py", sources.path, "/opt/" + pending.name)
                check(LinuxFsOps.lstat(pending) == FileKind.DIRECTORY) { "未能生成编程工具目录" }
                // The ready marker identifies the V2 layout accepted by both launcher versions.
                // The revision also records compatible updates assembled from verified upstream parts.
                Files.write(File(pending, ".revision").toPath(), plan.revision.toString().toByteArray(), StandardOpenOption.CREATE_NEW)
                Files.write(File(pending, "ready").toPath(), V2_HASH.toByteArray(), StandardOpenOption.CREATE_NEW)
            }
        }

    private fun withInstaller(context: Context, version: Version, install: (File, File, Store) -> Unit) = LinuxToolsLifecycle.whileIdle {
        val root = LinuxRuntimeInstaller.installedRoot(context) ?: error("请先安装 Linux v2")
        val required = if (version == Version.V2) 1400L else 900L
        check(root.usableSpace >= required * 1024 * 1024) { "安装编程工具还需要 $required MiB 可用空间" }
        val home = File(context.cacheDir, "android-kit-${UUID.randomUUID()}")
        check(home.mkdir()) { "无法创建编程工具临时目录，请检查可用空间后重试。" }
        try {
            val scripts = listOf("sugar_app.py", "sugar_kit_install.py")
            for (file in scripts) context.assets.open(file).use { input -> File(home, file).outputStream().use { input.copyTo(it) } }
            install(root, home, Store(root))
        } catch (e: IOException) {
            throw IOException("编程工具安装时读写失败，请检查可用空间后重试。已安装的版本会保留。", e)
        } finally {
            runCatching { LinuxFsOps.removeTree(home) }
        }
    }

    private fun runInstaller(context: Context, root: File, home: File, version: Version, script: String, vararg args: String) {
        val started = LinuxEngineLauncher.startCommand(context, root,
            listOf("/usr/bin/python3", "-I", File(home, script).path, *args), home, privateHome = home)
        val process = started.process
        try {
            process.outputStream.close()
            val timeout = if (version == Version.V2) 600L else 180L
            check(process.waitFor(timeout, TimeUnit.SECONDS)) { "编程工具 $version 安装超时，请检查剩余空间" }
            check(process.exitValue() == 0) { "编程工具 $version 安装失败，请检查 Linux v2、ARM64 兼容性和可用空间。" }
        } finally {
            terminateLinuxProcess(process, stop = started::stop)
            process.inputStream.close()
            process.errorStream.close()
        }
    }
}
