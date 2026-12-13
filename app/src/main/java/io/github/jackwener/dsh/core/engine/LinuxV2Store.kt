package io.github.jackwener.dsh.core.engine

import io.github.jackwener.dsh.core.update.Sha256
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

internal open class LinuxV2Exception(message: String, cause: Throwable? = null) : IOException(message, cause)

/** All writers take the same process/file lock. Queries never create directories or recover a failed install. */
internal class LinuxV2Store(
    filesDir: File,
    loadManifest: () -> LinuxV2Manifest,
    private val kind: (File) -> FileKind = LinuxFsOps::lstat,
    private val removeTree: (File) -> Unit = LinuxFsOps::removeTree,
    private val rename: (File, File) -> Boolean = File::renameTo,
) {
    // Removal must also work when the APK no longer carries a compatible manifest.
    private val manifest by lazy(loadManifest)
    private val root = File(filesDir, LinuxV2Manifest.ROOT)
    private val runtime = File(root, "runtime")
    private val packages = File(root, "packages")
    private val marker = ".linux-v2-installed"
    private val reserve = 128L * 1024 * 1024

    private fun marked(directory: File): Boolean {
        if (kind(root) != FileKind.DIRECTORY || kind(directory) != FileKind.DIRECTORY) return false
        val file = File(directory, marker)
        return kind(file) == FileKind.FILE && file.length() == manifest.identity.length.toLong() &&
            file.readText() == manifest.identity
    }

    private fun hasTools(directory: File): Boolean =
        listOf("usr/bin/python3.13", "opt/node/bin/node", "usr/bin/bash", "usr/bin/git").all {
            val file = File(directory, it)
            kind(file) == FileKind.FILE && file.length() > 0
        } && listOf("usr/bin/python3", "usr/local/bin/node", "bin").all {
            kind(File(directory, it)) == FileKind.SYMLINK
        }

    fun installedRoot(): File? = runtime.takeIf { marked(it) && hasTools(it) }

    private fun cached(): Boolean = marked(packages) && manifest.files.values.all {
        val file = File(packages, it.name)
        kind(file) == FileKind.FILE && file.length() == it.size
    }

    fun isPackageAvailable(): Boolean = installedRoot() != null || cached()

    private fun <T> locked(action: () -> T): T {
        if (kind(root) == FileKind.NONE) root.mkdir()
        if (kind(root) != FileKind.DIRECTORY) throw LinuxV2Exception("Linux v2 目录无效")
        val lock = File(root, ".install-lock")
        if (kind(lock) !in listOf(FileKind.NONE, FileKind.FILE)) throw LinuxV2Exception("Linux v2 安装锁无效")
        return FileChannel.open(lock.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS).use { channel -> channel.lock().use { action() } }
    }

    private fun pending(target: File) = File(root, ".${target.name}.pending")
    private fun previous(target: File) = File(root, ".${target.name}.previous")

    /** Preserve the lock inode and everything outside the two managed trees and their staging slots. */
    fun remove() {
        if (kind(root) == FileKind.NONE) return
        locked {
            for (target in listOf(runtime, packages)) {
                removeTree(target)
                removeTree(pending(target))
                removeTree(previous(target))
            }
        }
    }

    /** Keep the old tree until a fully checked sibling has been promoted. A failed rollback keeps the backup. */
    private fun stage(target: File, needed: Long, prepare: (File) -> Unit) {
        val pending = pending(target)
        val backup = previous(target)
        removeTree(pending)
        if (root.usableSpace < needed + reserve) throw LinuxV2Exception("Linux v2 安装空间不足")
        if (!pending.mkdir()) throw LinuxV2Exception("无法创建 Linux v2 暂存目录")
        try {
            prepare(pending)
            File(pending, marker).writeText(manifest.identity)
            val hadTarget = kind(target) != FileKind.NONE
            if (hadTarget) {
                removeTree(backup)
                if (!rename(target, backup)) throw LinuxV2Exception("无法保留原 Linux v2 目录")
            }
            if (!rename(pending, target)) {
                if (hadTarget && !rename(backup, target)) {
                    throw LinuxV2Exception("Linux v2 切换失败，原目录已保留，请手动修复")
                }
                throw LinuxV2Exception("无法启用 Linux v2，原目录已保留")
            }
            // Cleanup after a successful switch must not turn it into a reported installation failure.
            runCatching { removeTree(backup) }
        } finally {
            if (pending.exists()) runCatching { removeTree(pending) }
        }
    }

    fun importPackage(open: () -> InputStream, progress: (Long, Long) -> Unit) = locked {
        stage(packages, manifest.download.size) { pending ->
            open().buffered().use { stream -> unpackZip(stream, pending, progress) }
        }
    }

    private fun unpackZip(source: InputStream, pending: File, progress: (Long, Long) -> Unit) {
        val remaining = manifest.files.toMutableMap()
        val total = remaining.values.sumOf { it.size }
        val raw = DigestInputStream(source, MessageDigest.getInstance("SHA-256"))
        val buffer = ByteArray(64 * 1024)
        var copied = 0L
        ZipInputStream(raw).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name.startsWith("linux-runtime/")) {
                    throw LinuxV2Exception("这是已停用的 Linux v1 依赖包。请下载或导入 ARM64 Linux v2 依赖包。")
                }
                val file = remaining.remove(entry.name)
                    ?: throw LinuxV2Exception("请选择官方 ARM64 Linux v2 依赖包，当前 ZIP 有重复或不适用的文件")
                if (entry.method != ZipEntry.STORED || entry.size != file.size) {
                    throw LinuxV2Exception("Linux v2 依赖包格式或文件大小不匹配")
                }
                val hash = MessageDigest.getInstance("SHA-256")
                var size = 0L
                File(pending, file.name).outputStream().use { out ->
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        size += count
                        if (size > file.size) throw LinuxV2Exception("Linux v2 依赖包超出预期大小")
                        hash.update(buffer, 0, count)
                        out.write(buffer, 0, count)
                        copied += count
                        progress(copied, total)
                    }
                }
                if (size != file.size || hash.hex() != file.sha256) throw LinuxV2Exception("Linux v2 依赖包文件校验失败")
                zip.closeEntry()
            }
            if (remaining.isNotEmpty()) throw LinuxV2Exception("Linux v2 依赖包缺少必要文件")
            // ZipInputStream stops at the central directory. Include the unread tail in the signed ZIP digest.
            var tail = 0L
            while (true) {
                val n = raw.read(buffer)
                if (n < 0) break
                tail += n
                if (tail > manifest.download.size - total) throw LinuxV2Exception("Linux v2 依赖包大小不匹配")
            }
            if (raw.messageDigest.hex() != manifest.download.sha256) throw LinuxV2Exception("Linux v2 依赖包整体校验失败")
        }
    }

    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

    fun install(repair: Boolean, extract: (File, LinuxV2File, File) -> Unit, smoke: (File) -> Unit): File = locked {
        if (!repair) {
            installedRoot()?.let { return@locked it }
            if (kind(runtime) != FileKind.NONE || kind(previous(runtime)) != FileKind.NONE) {
                throw LinuxV2Exception("Linux v2 环境不完整，请手动修复")
            }
        }
        if (!cached()) throw LinuxDependencyMissingException()
        for (item in manifest.files.values) {
            if (Sha256.of(File(packages, item.name)) != item.sha256) {
                throw LinuxV2Exception("Linux v2 缓存校验失败，请重新下载或导入官方依赖包")
            }
        }
        stage(runtime, manifest.layers.sumOf { it.unpackedSize }) { pending ->
            for (layer in manifest.layers) extract(File(packages, layer.name), layer, pending)
            if (!hasTools(pending)) throw LinuxV2Exception("Linux v2 解包结果不完整")
            smoke(pending)
            manifest.index?.let { raw ->
                Files.write(File(pending, LinuxV2Manifest.INDEX_FILE).toPath(), raw.toByteArray(), StandardOpenOption.CREATE_NEW)
            }
        }
        runtime
    }
}
