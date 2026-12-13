package io.github.jackwener.dsh.core.engine

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Logical bytes of ordinary files and link text. Bound home and session directories are external. */
internal data class LegacyLinuxInfo(val bytes: Long, val present: Boolean)

internal fun validateLegacyLinuxDestination(packageName: String, scheme: String?, authority: String?) {
    if (scheme != "content" || authority.isNullOrBlank() || '@' in authority ||
        authority.equals(packageName, ignoreCase = true) || authority.startsWith("$packageName.", ignoreCase = true)) {
        throw IOException("请在 SugarDot 工作区以外选择导出位置")
    }
}

// The released v1 manifest.json and python-layers.json pairs. Never infer v1 from a hash-shaped
// name, a marker supplied by a directory, or the current APK's (v2) assets.
private data class V1Layers(val base: String, val python: String) {
    val name = "base-$base-python-$python"
    val identity = "$base\n$python".toByteArray()
}

private val v1Layers = listOf(
    V1Layers( // ARM64
        "ada3f8ab46275ea9d34e3988b9f7c23e0cf7349404425ab41e6cd71b94e72dec",
        "9cd1e86b693f31073e3e68c8ba50f9c5924e3c4960496bb40f78f593a852f81a",
    ),
    V1Layers( // x86_64
        "32a11fc432afb0d1f61c9d52a9455dd924520b9c1b29aaef53d6f1e5f2c27688",
        "e20520b4fcba03f159b80a9b52f858f992e4f7261b793baa03d2428ee8f3e295",
    ),
)

private const val RUNTIME = "linux-runtime"
private const val LOCK = ".install-lock"
private const val MARKER = ".dsh-base-installed"
private const val MAX_DEPTH = 128

internal enum class LegacyLinuxKind { DIRECTORY, FILE, SYMLINK, OTHER }

internal data class LegacyLinuxStat(
    val kind: LegacyLinuxKind, val device: Long, val inode: Long, val links: Long, val size: Long,
    val mode: Int, val uid: Int, val gid: Int, val modified: Long, val modifiedNanos: Long,
    val changed: Long, val changedNanos: Long,
) {
    fun sameNode(other: LegacyLinuxStat?) = other != null && kind == other.kind && uid == other.uid &&
        device == other.device && inode == other.inode
}

/** All operations take one filename relative to an already open directory. */
internal interface LegacyLinuxDirectory : Closeable {
    val metadata: LegacyLinuxStat
    fun names(): List<String>
    fun stat(name: String): LegacyLinuxStat?
    fun directory(name: String, expected: LegacyLinuxStat): LegacyLinuxDirectory
    fun input(name: String, expected: LegacyLinuxStat): InputStream
    fun readLink(name: String): String
    fun lock(name: String, expected: LegacyLinuxStat): Closeable
    fun makeWritable()
    fun remove(name: String)
}

internal class LegacyLinuxStore(
    private val files: LegacyLinuxDirectory,
    private val checkCancelled: () -> Unit = {},
) {
    private data class Entry(
        val name: String, val stat: LegacyLinuxStat, val children: List<Entry> = emptyList(),
        val link: String? = null,
    ) {
        val bytes: Long = if (stat.kind == LegacyLinuxKind.DIRECTORY) children.totalBytes() else stat.size
    }

    fun inspect(): LegacyLinuxInfo = withRoots { _, roots ->
        LegacyLinuxInfo(roots.totalBytes(), true)
    } ?: LegacyLinuxInfo(0, false)

    /** Validate the entire source before opening (and potentially truncating) the user's document. */
    fun export(destination: () -> OutputStream) = withRoots { runtime, roots ->
        val buffer = ByteArray(64 * 1024)
        ZipOutputStream(destination().buffered(buffer.size)).use { zip ->
            zip.setLevel(Deflater.BEST_SPEED)
            for (root in roots) writeTree(runtime, root, "rootfs/${root.name}", zip, buffer)
            // The manifest is written last. A failed or interrupted copy has no complete manifest.
            writeManifest(zip, roots)
        }
    } ?: throw IOException("未找到可导出的 Linux v1 环境")

    fun clear(confirmed: Boolean) {
        if (!confirmed) return
        withRoots { runtime, roots ->
            // Complete the preflight for every root before changing any permissions or deleting.
            // Once removal starts, coroutine cancellation must not leave a half-cleared rootfs.
            checkCancelled()
            for (root in roots) removeTree(runtime, root)
        }
    }

    private fun <T : Any> withRoots(action: (LegacyLinuxDirectory, List<Entry>) -> T): T? {
        checkCancelled()
        val parent = files.stat(RUNTIME) ?: return null
        validate(parent.kind == LegacyLinuxKind.DIRECTORY && owned(parent))
        return files.directory(RUNTIME, parent).use { runtime ->
            // No enumeration of filesDir or the shared parent. In particular never enter v2,
            // the installer staging area, the package cache or any workspace.
            val installed = v1Layers.filter { runtime.stat(it.name) != null }
            if (installed.isEmpty()) return@use null
            val lock = checkedStat(runtime, LOCK)
            validate(lock.kind == LegacyLinuxKind.FILE && lock.size == 0L)
            runtime.lock(LOCK, lock).use {
                validate(runtime.stat(LOCK) == lock && parent.sameNode(files.stat(RUNTIME)))
                val roots = installed.map { layers ->
                    val root = checkedStat(runtime, layers.name)
                    validate(root.kind == LegacyLinuxKind.DIRECTORY)
                    runtime.directory(layers.name, root).use { dir ->
                        val marker = checkedStat(dir, MARKER)
                        validate(marker.kind == LegacyLinuxKind.FILE && marker.size == layers.identity.size.toLong())
                        dir.input(MARKER, marker).buffered().use { stream ->
                            validate(layers.identity.all { stream.read() == it.toInt() } && stream.read() == -1)
                        }
                        val tree = scan(dir, layers.name, root, 0)
                        validate(tree.children.singleOrNull { it.name == MARKER }?.stat == marker)
                        // Match the two regular binaries checked by v1's isInstalled, without
                        // resolving even an intermediate symlink such as usr or opt/node.
                        validate(tree.hasBinary("opt/node/bin/node") && tree.hasBinary("usr/bin/python3.13"))
                        tree
                    }
                }
                checkCancelled()
                validate(parent.sameNode(files.stat(RUNTIME)) && runtime.stat(LOCK) == lock)
                roots.forEach { validate(runtime.stat(it.name) == it.stat) }
                action(runtime, roots)
            }
        }
    }

    private fun Entry.hasBinary(path: String): Boolean {
        var entry = this
        for (part in path.split('/')) entry = entry.children.singleOrNull { it.name == part } ?: return false
        return entry.stat.kind == LegacyLinuxKind.FILE && entry.stat.size > 0
    }

    private fun scan(dir: LegacyLinuxDirectory, name: String, stat: LegacyLinuxStat, depth: Int): Entry {
        validate(depth <= MAX_DEPTH && dir.metadata == stat)
        val names = dir.names().sorted()
        for (i in 1 until names.size) validate(names[i - 1] != names[i])
        val children = names.map { child ->
            checkCancelled()
            validate(child.isNotEmpty() && child != "." && child != ".." &&
                child.none { it == '/' || it == '\\' || it == '\u0000' || it == '\uFFFD' })
            val node = checkedStat(dir, child)
            when (node.kind) {
                LegacyLinuxKind.DIRECTORY -> dir.directory(child, node).use { scan(it, child, node, depth + 1) }
                LegacyLinuxKind.FILE -> Entry(child, node)
                LegacyLinuxKind.SYMLINK -> {
                    val target = dir.readLink(child)
                    validate(target.isNotEmpty() && '\u0000' !in target && '\uFFFD' !in target &&
                        target.toByteArray().size.toLong() == node.size && dir.stat(child) == node)
                    Entry(child, node, link = target)
                }
                LegacyLinuxKind.OTHER -> throw IOException("Linux v1 含有特殊文件，已停止操作")
            }
        }
        return Entry(name, stat, children)
    }

    private fun owned(stat: LegacyLinuxStat) = stat.uid == files.metadata.uid && stat.device == files.metadata.device

    private fun checkedStat(dir: LegacyLinuxDirectory, name: String): LegacyLinuxStat {
        val stat = dir.stat(name) ?: throw IOException("Linux v1 安装不完整或文件已变动")
        validate(owned(stat) && stat.size >= 0)
        // v1 TarExtractor flattens hard links and PRoot uses --link2symlink. A second hard link
        // could alias a private file outside the rootfs, including an installation marker.
        validate(stat.kind == LegacyLinuxKind.DIRECTORY || stat.links == 1L)
        return stat
    }

    private fun removeTree(parent: LegacyLinuxDirectory, entry: Entry) {
        validate(parent.stat(entry.name) == entry.stat)
        if (entry.stat.kind == LegacyLinuxKind.DIRECTORY) {
            parent.directory(entry.name, entry.stat).use { dir ->
                if (entry.children.isNotEmpty()) dir.makeWritable()
                for (child in entry.children) if (child.name != MARKER) removeTree(dir, child)
                entry.children.firstOrNull { it.name == MARKER }?.let { removeTree(dir, it) }
            }
            // Child removal changes a directory's timestamps, link count and possibly size.
            validate(entry.stat.sameNode(parent.stat(entry.name)))
        }
        parent.remove(entry.name)
    }

    private fun writeTree(
        parent: LegacyLinuxDirectory, entry: Entry, path: String, zip: ZipOutputStream, buffer: ByteArray,
    ) {
        checkCancelled()
        validate(parent.stat(entry.name) == entry.stat)
        when (entry.stat.kind) {
            LegacyLinuxKind.DIRECTORY -> {
                zip.putNextEntry(ZipEntry("$path/"))
                zip.closeEntry()
                parent.directory(entry.name, entry.stat).use { dir ->
                    for (child in entry.children) writeTree(dir, child, "$path/${child.name}", zip, buffer)
                }
            }
            LegacyLinuxKind.FILE -> {
                zip.putNextEntry(ZipEntry(path))
                parent.input(entry.name, entry.stat).use { input ->
                    var remaining = entry.stat.size
                    while (remaining > 0) {
                        checkCancelled()
                        val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                        validate(count > 0)
                        zip.write(buffer, 0, count)
                        remaining -= count
                    }
                    validate(input.read() == -1)
                }
                zip.closeEntry()
            }
            // Restore links from the manifest after ordinary files. No ZIP entry can create a
            // symlink for an extractor to follow, even when the target is absolute or dangling.
            LegacyLinuxKind.SYMLINK -> validate(parent.readLink(entry.name) == entry.link)
            LegacyLinuxKind.OTHER -> throw IOException("Linux v1 文件类型异常")
        }
        validate(parent.stat(entry.name) == entry.stat)
    }

    private fun writeManifest(zip: ZipOutputStream, roots: List<Entry>) {
        zip.putNextEntry(ZipEntry("legacy-linux-manifest.json"))
        val writer = zip.bufferedWriter(Charsets.UTF_8)
        writer.write("""{"format":"sugardot-legacy-linux-rootfs","schemaVersion":1,"entries":[""")
        var first = true
        fun record(entry: Entry, path: String) {
            checkCancelled()
            if (!first) writer.write(",")
            first = false
            writer.write(buildJsonObject {
                put("path", path)
                put("type", entry.stat.kind.name.lowercase())
                put("mode", entry.stat.mode and 0xFFF)
                put("uid", entry.stat.uid)
                put("gid", entry.stat.gid)
                put("modifiedSeconds", entry.stat.modified)
                put("modifiedNanos", entry.stat.modifiedNanos)
                put("size", entry.stat.size)
                entry.link?.let { put("target", it) }
            }.toString())
            for (child in entry.children) record(child, "$path/${child.name}")
        }
        for (root in roots) record(root, "rootfs/${root.name}")
        writer.write("]}")
        writer.flush()
        zip.closeEntry()
    }

    private companion object {
        fun validate(valid: Boolean) {
            if (!valid) throw IOException("Linux v1 环境结构异常或文件已变化，已停止操作")
        }

        fun List<Entry>.totalBytes(): Long = fold(0L) { total, entry ->
            validate(entry.bytes <= Long.MAX_VALUE - total)
            total + entry.bytes
        }
    }
}
