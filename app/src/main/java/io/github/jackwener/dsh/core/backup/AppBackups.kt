package io.github.jackwener.dsh.core.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.core.data.DshDatabase
import io.github.jackwener.dsh.core.data.EventEntity
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.ecosystem.BackgroundDownloads
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import io.github.jackwener.dsh.core.workspace.WorkspaceIndex
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class BackupSnapshot(
    val schemaVersion: Int = 1,
    val version: String,
    val createdAt: Long,
    val sourceFiles: String,
    val sessions: List<SessionEntity>,
    val events: List<EventEntity>,
    val settings: List<SavedPreference>,
    val workspaces: WorkspaceIndex,
    val secrets: Map<String, String> = emptyMap(),
)

@Singleton
class AppBackups @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: DshDatabase,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    private val workspaces: WorkspaceRepository,
    private val sessions: dagger.Lazy<SessionStore>,
    private val downloads: BackgroundDownloads,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val roots = listOf("agent", "SugarDot", "home", "composer-drafts", "session-checkpoints", "dsh-home/sessions", "dsh-home/android/conversation-instructions", "dsh-home/android/system-presets")

    suspend fun export(destination: Uri, phrase: kotlin.CharArray, includeSecrets: Boolean): String = withContext(Dispatchers.IO) {
        sessions.get().withDataMaintenance {
            require(downloads.tasks.value.none { it.pending }) { "请等待后台下载结束后再备份" }
            val staged = File.createTempFile("backup-", ".zip", context.cacheDir)
            try {
                val snapshot = db.withTransaction {
                    BackupSnapshot(version = BuildConfig.VERSION_NAME, createdAt = System.currentTimeMillis(), sourceFiles = context.filesDir.path,
                        sessions = db.sessions().all(), events = db.sessions().allEvents(), settings = settings.exportPreferences(),
                        workspaces = workspaces.state.value, secrets = if (includeSecrets) secrets.exportSlots() else emptyMap())
                }
                ZipOutputStream(staged.outputStream().buffered()).use { zip ->
                    zip.putNextEntry(ZipEntry("backup.json"))
                    val metadata = json.encodeToString(snapshot).toByteArray()
                    require(metadata.size <= 32 * 1024 * 1024) { "对话记录超过单次备份上限 32 MiB" }
                    zip.write(metadata)
                    zip.closeEntry()
                    var total = BackupArchive.expandedSize(0, metadata.size.toLong())
                    var entries = 0
                    roots.forEach { name ->
                        val root = File(context.filesDir, name)
                        if (root.isDirectory) root.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }.forEach { file ->
                            require(++entries <= 50_000) { "项目文件过多，请先清理可重建的依赖缓存" }
                            if (!file.isFile || Files.isSymbolicLink(file.toPath())) return@forEach
                            require(WorkspaceFiles.inside(root, file)) { "项目文件路径发生变化" }
                            val size = file.length()
                            val modified = file.lastModified()
                            total = BackupArchive.expandedSize(total, size)
                            zip.putNextEntry(ZipEntry("data/" + file.relativeTo(context.filesDir).invariantSeparatorsPath))
                            file.inputStream().use { BackupArchive.copyLimited(it, zip, size) }
                            zip.closeEntry()
                            require(file.length() == size && file.lastModified() == modified) { "备份期间文件被修改，请完成当前操作后再备份" }
                        }
                    }
                }
                require(staged.length() <= BackupArchive.MAX_BYTES) { "压缩后的备份超过 2 GiB" }
                require(!sessions.get().hasRunning()) { "备份期间有新任务启动，请稍后重试" }
                val output = context.contentResolver.openOutputStream(destination, "wt") ?: error("无法写入备份位置")
                output.use { encrypted -> staged.inputStream().use { BackupArchive.encrypt(it, encrypted, phrase) } }
                val external = snapshot.workspaces.projects.count { !it.path.startsWith(snapshot.sourceFiles + "/") }
                "加密备份已完成，包含 ${snapshot.sessions.size} 个对话和私有项目文件。" +
                    (if (external > 0) "另有 $external 个外部项目目录需单独备份。" else "")
            } finally { phrase.fill('\u0000'); staged.delete() }
        }
    }

    suspend fun restore(source: Uri, phrase: kotlin.CharArray, restoreSettings: Boolean): String = withContext(Dispatchers.IO) {
        sessions.get().withDataMaintenance {
            require(downloads.tasks.value.none { it.pending }) { "请等待后台下载结束后再恢复" }
            val archive = File.createTempFile("restore-", ".zip", context.cacheDir)
            val staging = File(context.cacheDir, "restore-${UUID.randomUUID()}").apply { mkdirs() }
            try {
                val input = context.contentResolver.openInputStream(source) ?: error("无法读取备份")
                input.use { encrypted -> archive.outputStream().use { BackupArchive.decrypt(encrypted, it, phrase) } }
                // Authentication finishes before any archive entry is inspected or imported.
                ZipFile(archive).use { zip ->
                    var count = 0
                    var total = 0L
                    val names = hashSetOf<String>()
                    zip.entries().asSequence().forEach { entry ->
                        require(++count <= 50_000 && names.add(entry.name)) { "备份包含过多或重复文件" }
                        require(!entry.isDirectory && (entry.name == "backup.json" || entry.name.startsWith("data/"))) { "备份文件格式无效" }
                        val target = WorkspaceFiles.resolve(staging, entry.name)
                        require(target != staging && !entry.name.contains('\\')) { "备份路径无效" }
                        target.parentFile.mkdirs()
                        val limit = if (entry.name == "backup.json") 32L * 1024 * 1024 else BackupArchive.MAX_BYTES - total
                        val bytes = zip.getInputStream(entry).use { content -> target.outputStream().use { BackupArchive.copyLimited(content, it, limit) } }
                        total = BackupArchive.expandedSize(total, bytes)
                    }
                }
                val saved = json.decodeFromString<BackupSnapshot>(File(staging, "backup.json").readText())
                require(saved.schemaVersion == 1) { "不支持的备份格式" }
                require(saved.sessions.size <= 100_000 && saved.sessions.map { it.id }.distinct().size == saved.sessions.size) { "对话目录无效" }
                val known = db.sessions().all().map { it.id }.toSet()
                val incomingIds = saved.sessions.filter { it.id !in known && it.hostId == null }.map { it.id }.toSet()
                val incoming = saved.sessions.filter { it.id in incomingIds && (it.parentId == null || it.parentId in incomingIds) }
                val ids = incoming.map { it.id }.toSet()
                val hashedIds = ids.map { WorkspaceFiles.digest(it.toByteArray()) }.toSet()
                val restoredRoot = File(io.github.jackwener.dsh.core.platform.Workspace.agent(context), "恢复_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}")
                check(restoredRoot.mkdirs()) { "无法创建恢复目录" }
                val data = File(staging, "data")
                listOf("agent", "SugarDot", "home").forEach { name ->
                    val directory = File(data, name)
                    if (directory.isDirectory) Files.move(directory.toPath(), File(restoredRoot, name).toPath(), StandardCopyOption.ATOMIC_MOVE)
                }
                listOf("composer-drafts", "session-checkpoints").forEach { name ->
                    File(data, name).listFiles().orEmpty().filter { it.isFile && it.name.substringBeforeLast('.') in hashedIds }.forEach { file ->
                        val target = WorkspaceFiles.resolve(context.filesDir, "$name/${file.name}")
                        if (!target.exists()) { target.parentFile.mkdirs(); Files.copy(file.toPath(), target.toPath()) }
                    }
                }
                // Copy journals and instructions only for newly imported IDs. Existing sessions keep their own journals.
                val engineFiles = File(data, "dsh-home")
                if (engineFiles.isDirectory) engineFiles.walkTopDown().filter(File::isFile).forEach { file ->
                    val relative = file.relativeTo(data).invariantSeparatorsPath
                    val parts = relative.split('/')
                    val belongs = if (parts.getOrNull(1) == "sessions") {
                        parts.getOrNull(3)?.let { encoded ->
                            Regex("~([0-9A-Fa-f]{4})").replace(encoded) { it.groupValues[1].toInt(16).toChar().toString() } in ids
                        } == true
                    } else parts.last().substringBeforeLast('.') in hashedIds
                    if (belongs) {
                        val target = WorkspaceFiles.resolve(context.filesDir, relative)
                        if (!target.exists()) {
                            target.parentFile.mkdirs()
                            Files.copy(file.toPath(), target.toPath())
                        }
                    }
                }
                val bindings = workspaces.importBackup(saved.workspaces, saved.sourceFiles, restoredRoot, ids)
                val localDefault = settings.defaultPermission()
                db.withTransaction {
                    incoming.forEach {
                        val preset = io.github.jackwener.dsh.core.session.importedPermission(it.preset, localDefault)
                        db.sessions().upsert(it.copy(running = false, preset = preset, unread = true))
                    }
                    saved.events.filter { it.sessionId in ids }.chunked(500).forEach { db.sessions().insertEvents(it) }
                    incoming.filter { it.running }.forEach { session ->
                        val notice = """{"kind":"engine_lost","message":"从加密备份恢复，任务已中断。请核对原执行结果和恢复后的工作目录，再继续任务。"}"""
                        db.sessions().insertEvent(EventEntity(session.id, -System.currentTimeMillis(), "app/error", notice, System.currentTimeMillis()))
                    }
                }
                var settingsResult = "设置保留当前值。"
                sessions.get().importedSessions(ids)
                if (restoreSettings) {
                    val previous = settings.exportPreferences()
                    try {
                        secrets.importMissingSlots(saved.secrets)
                        settings.restorePreferences(saved.settings)
                        settingsResult = "已恢复设置和备份包含的缺失密钥，Android 与配套应用权限需重新核对。"
                    } catch (failure: Exception) {
                        settings.restorePreferences(previous)
                        settingsResult = "对话已恢复，设置恢复未完成，原设置已保留。"
                    }
                }
                "已导入 ${incoming.size} 个对话、$bindings 个工作目录。已有同编号对话保留。恢复文件位于 ${restoredRoot.path}。$settingsResult 请重新打开对话核对后继续。历史正文中的旧绝对路径需要使用恢复目录中的对应文件。"
            } finally {
                phrase.fill('\u0000')
                archive.delete()
                staging.deleteRecursively()
            }
        }
    }
}
