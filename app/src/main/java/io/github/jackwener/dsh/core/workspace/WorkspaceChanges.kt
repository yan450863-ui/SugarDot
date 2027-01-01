package io.github.jackwener.dsh.core.workspace

import android.content.Context
import android.system.Os
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class WorkspaceChange(
    val relativePath: String,
    val kind: String,
    val beforeSize: Long? = null,
    val afterSize: Long? = null,
    val beforeText: String? = null,
    val afterText: String? = null,
    val beforeHash: String? = null,
    val afterHash: String? = null,
)

@Serializable
data class WorkspaceChangeSet(
    val id: String,
    val sessionId: String,
    val rootPath: String,
    val startedAt: Long,
    val finishedAt: Long,
    val changes: List<WorkspaceChange>,
    val partial: Boolean,
    val scopeNote: String,
    val turnEndedAt: Long? = null,
)

@Serializable
internal data class WorkspaceFileStamp(val size: Long, val modifiedAt: Long, val hash: String? = null, val text: String? = null,
                                      @Transient val changeKey: String? = null)

@Serializable
internal data class WorkspaceSnapshot(
    val rootPath: String,
    val capturedAt: Long,
    val files: Map<String, WorkspaceFileStamp>,
    val partial: Boolean,
)

internal object WorkspaceSnapshots {
    private val ignored = setOf(".git", "node_modules", ".venv", "venv", "__pycache__", ".gradle", ".cache", ".sugardot-trash")
    const val ENTRY_LIMIT = 20_000
    const val CONTENT_BUDGET = 8 * 1024 * 1024

    // A shell command can preserve size and mtime. Only reuse a hash with matching inode and precise ctime.
    fun changeKey(file: File): String? = runCatching {
        val stat = Os.lstat(file.path)
        if (stat.st_ino > 0 && stat.st_ctim.tv_nsec != 0L)
            "${stat.st_dev}:${stat.st_ino}:${stat.st_ctim.tv_sec}:${stat.st_ctim.tv_nsec}" else null
    }.getOrNull()

    fun capture(root: File, previous: WorkspaceSnapshot? = null, key: (File) -> String? = ::changeKey): WorkspaceSnapshot {
        val canonical = root.canonicalPath
        val prior = previous?.takeIf { it.rootPath == canonical }?.files
        val files = linkedMapOf<String, WorkspaceFileStamp>()
        val pending = ArrayDeque<File>()
        pending.add(root)
        var examined = 0
        var remaining = CONTENT_BUDGET
        var partial = false
        while (pending.isNotEmpty()) {
            val directory = pending.removeFirst()
            val children = directory.listFiles()
            if (children == null) { partial = true; continue }
            for (file in children.sortedBy { it.name }) {
                if (++examined > ENTRY_LIMIT) { partial = true; break }
                if (Files.isSymbolicLink(file.toPath()) || !WorkspaceFiles.inside(root, file)) continue
                if (file.isDirectory) {
                    if (file.name !in ignored) pending.add(file)
                    continue
                }
                if (!file.isFile || file.name.startsWith(".dsh-")) continue
                val path = file.relativeTo(root).invariantSeparatorsPath
                val size = file.length()
                val modified = file.lastModified()
                var stamp = WorkspaceFileStamp(size, modified)
                if (size <= WorkspaceFiles.TEXT_LIMIT && size <= remaining) {
                    val identity = key(file)
                    val old = prior?.get(path)
                    if (identity != null && old?.changeKey == identity && old.hash != null &&
                        old.size == size && old.modifiedAt == modified) {
                        files[path] = old
                        remaining -= size.toInt()
                        continue
                    }
                    runCatching {
                        val bytes = file.inputStream().use { WorkspaceFiles.readLimited(it, WorkspaceFiles.TEXT_LIMIT + 1) }
                        if (bytes.size.toLong() == size && file.length() == size && file.lastModified() == modified) {
                            val text = bytes.takeUnless { it.any { byte -> byte == 0.toByte() } }?.toString(Charsets.UTF_8)
                                ?.takeIf { it.toByteArray(Charsets.UTF_8).contentEquals(bytes) }
                            remaining -= bytes.size
                            stamp = stamp.copy(hash = WorkspaceFiles.digest(bytes), text = text, changeKey = identity)
                        } else partial = true
                    }.onFailure { partial = true }
                }
                files[path] = stamp
            }
            if (examined > ENTRY_LIMIT) break
        }
        return WorkspaceSnapshot(canonical, System.currentTimeMillis(), files, partial)
    }

    fun changes(before: WorkspaceSnapshot, after: WorkspaceSnapshot): List<WorkspaceChange> =
        (before.files.keys + after.files.keys).sorted().mapNotNull { path ->
            val previous = before.files[path]
            val current = after.files[path]
            val kind = when {
                previous == null && !before.partial -> "added"
                current == null && !after.partial -> "deleted"
                previous == null || current == null -> return@mapNotNull null
                previous.hash != null && current.hash != null && previous.hash != current.hash -> "modified"
                previous.size != current.size || previous.modifiedAt != current.modifiedAt -> "modified"
                else -> return@mapNotNull null
            }
            WorkspaceChange(path, kind, previous?.size, current?.size, previous?.text, current?.text, previous?.hash, current?.hash)
        }
}

@Singleton
class WorkspaceChanges @Inject constructor(@ApplicationContext private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private var latestSnapshot: WorkspaceSnapshot? = null
    private val mutableRevision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = mutableRevision.asStateFlow()

    suspend fun captureBefore(sessionId: String, rootPath: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val root = File(rootPath)
            require(root.isDirectory) { "工作文件夹不存在" }
            val target = directory(sessionId)
            val pending = File(target, "pending.json")
            val existing = runCatching {
                AtomicFile(pending).openRead().bufferedReader().use { json.decodeFromString<WorkspaceSnapshot>(it.readText()) }
            }.getOrNull()
            if (existing?.rootPath == root.canonicalPath) return@withLock
            val baseline = WorkspaceSnapshots.capture(root, latestSnapshot)
            write(pending, json.encodeToString(baseline))
            latestSnapshot = baseline
        }
    }

    suspend fun captureAfter(sessionId: String, rootPath: String, turnEndedAt: Long? = null) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val target = directory(sessionId)
            val pending = File(target, "pending.json")
            if (!pending.isFile) return@withLock
            val before = AtomicFile(pending).openRead().bufferedReader().use { json.decodeFromString<WorkspaceSnapshot>(it.readText()) }
            if (File(rootPath).canonicalPath != before.rootPath) return@withLock
            val after = WorkspaceSnapshots.capture(File(rootPath), latestSnapshot)
            latestSnapshot = after
            val changeSet = WorkspaceChangeSet(UUID.randomUUID().toString(), sessionId, rootPath, before.capturedAt,
                after.capturedAt, WorkspaceSnapshots.changes(before, after), before.partial || after.partial,
                "工作区检测到的变化；略过依赖、版本控制和缓存目录。小文本保留前后内容，大文件仅记录大小与时间。", turnEndedAt)
            write(File(target, "${changeSet.finishedAt}-${changeSet.id}.json"), json.encodeToString(changeSet))
            AtomicFile(pending).delete()
            prune(target)
            mutableRevision.value += 1
        }
    }

    suspend fun latest(sessionId: String): WorkspaceChangeSet? = history(sessionId).firstOrNull()

    suspend fun restore(sessionId: String, setId: String, rootPath: String, path: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val set = directory(sessionId).listFiles().orEmpty().filter { it.extension == "json" && it.name != "pending.json" }
                .mapNotNull { runCatching { json.decodeFromString<WorkspaceChangeSet>(it.readText()) }.getOrNull() }
                .firstOrNull { it.id == setId && it.sessionId == sessionId } ?: error("改动记录已不存在")
            require(File(rootPath).canonicalPath == File(set.rootPath).canonicalPath) { "工作目录已切换，请回到原项目" }
            val change = set.changes.firstOrNull { it.relativePath == path } ?: error("文件不在改动记录内")
            WorkspaceRestore.restore(File(rootPath), change)
            mutableRevision.value += 1
        }
    }

    suspend fun history(sessionId: String): List<WorkspaceChangeSet> = withContext(Dispatchers.IO) {
        mutex.withLock {
            directory(sessionId).listFiles().orEmpty().filter { it.extension == "json" && it.name != "pending.json" }
                .sortedByDescending { it.name }.take(20).mapNotNull { file ->
                    runCatching { AtomicFile(file).openRead().bufferedReader().use { json.decodeFromString<WorkspaceChangeSet>(it.readText()) } }.getOrNull()
                }
        }
    }

    private fun directory(sessionId: String): File {
        val id = WorkspaceFiles.digest(sessionId.toByteArray(Charsets.UTF_8))
        return File(context.filesDir, "workspace-changes/$id").apply { mkdirs() }
    }

    private fun write(file: File, content: String) {
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            output.write(content.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
    }

    private fun prune(directory: File) {
        var retained = 0L
        directory.listFiles().orEmpty().filter { it.extension == "json" && it.name != "pending.json" }
            .sortedByDescending { it.name }.forEachIndexed { index, file ->
                retained += file.length()
                if (index >= 20 || (index > 0 && retained > 32L * 1024 * 1024)) AtomicFile(file).delete()
            }
    }
}
