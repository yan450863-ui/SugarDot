package io.github.jackwener.dsh.core.workspace

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.tools.hasAllFilesAccess
import io.github.jackwener.dsh.core.platform.Workspace
import io.github.jackwener.dsh.core.session.MainConversation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class ProjectEntry(
    val id: String, val name: String, val path: String, val createdAt: Long = System.currentTimeMillis(),
    val pinned: Boolean = false,
)

@Serializable
data class WorkspaceBinding(
    val sessionId: String, val projectId: String?, val rootPath: String, val legacy: Boolean = false,
    val pendingProjectRoot: Boolean = false,
)

@Serializable
data class WorkspaceIndex(
    val projects: List<ProjectEntry> = emptyList(),
    val bindings: Map<String, WorkspaceBinding> = emptyMap(),
    val selectedProjectId: String? = null,
    val error: String? = null,
)

class WorkspaceAccessException(message: String) : IOException(message)
class WorkspaceConflictException(message: String) : IOException(message)

enum class SharedDirectoryState { Unchecked, Ready, Unavailable }

@Singleton
class WorkspaceRepository @Inject constructor(@ApplicationContext private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val indexDirectory = File(context.filesDir, "workspaces")
    private val indexFile = File(indexDirectory, "index.json")
    private val mutableState = MutableStateFlow(readIndex())
    val state: StateFlow<WorkspaceIndex> = mutableState.asStateFlow()
    private val mutableSharedDirectoryState = MutableStateFlow(SharedDirectoryState.Unchecked)
    val sharedDirectoryState: StateFlow<SharedDirectoryState> = mutableSharedDirectoryState.asStateFlow()
    private val sharedDirectoryMutex = Mutex()

    fun rootDirectory(): File = Workspace.agent(context)

    fun defaultChatsDirectory(): File = File(rootDirectory(), DEFAULT_CHATS_DIRECTORY)

    private fun mainConversationDirectory(): File = File(rootDirectory(), ".main-conversation-${MainConversation.ID.take(8)}")

    fun isPrivateWorkspace(path: String): Boolean = isPrivateWorkspace(File(path))

    fun pathForLinux(path: String): String = Workspace.pathForLinux(rootDirectory(), Workspace.pathForLinux(Workspace.home(context), path))

    suspend fun initializeSharedDirectory(): SharedDirectoryState = withContext(Dispatchers.IO) {
        sharedDirectoryMutex.withLock {
            val result = try {
                initializeDirectories()
                SharedDirectoryState.Ready
            } catch (_: IOException) {
                SharedDirectoryState.Unavailable
            } catch (_: SecurityException) {
                SharedDirectoryState.Unavailable
            }
            mutableSharedDirectoryState.value = result
            result
        }
    }

    fun binding(sessionId: String): WorkspaceBinding? = state.value.bindings[sessionId]
    fun project(id: String): ProjectEntry? = state.value.projects.firstOrNull { it.id == id }

    internal suspend fun importBackup(saved: WorkspaceIndex, sourceFiles: String, restoredRoot: File, ids: Set<String>): Int = update { current ->
        fun restoredPath(path: String): String? {
            val prefix = sourceFiles.trimEnd('/') + "/"
            if (!path.startsWith(prefix)) return null
            val target = WorkspaceFiles.resolve(restoredRoot, path.removePrefix(prefix))
            return target.takeIf { it.isDirectory }?.canonicalPath
        }
        val projects = saved.projects.mapNotNull { project -> restoredPath(project.path)?.let {
            project.copy(id = UUID.randomUUID().toString(), name = project.name + "（恢复）", path = it)
        } }
        val projectIds = projects.associate { it.path to it.id }
        val bindings = saved.bindings.filterKeys { it in ids }.mapNotNull { (id, binding) ->
            restoredPath(binding.rootPath)?.let { path ->
                if (MainConversation.isMain(id)) {
                    val destination = mainConversationDirectory().apply { mkdirs() }
                    File(path).listFiles().orEmpty().forEach { child ->
                        val target = File(destination, child.name)
                        if (!target.exists()) Files.move(child.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    }
                    id to WorkspaceBinding(id, null, destination.canonicalPath)
                } else id to binding.copy(projectId = projectIds[path], rootPath = path, pendingProjectRoot = true)
            }
        }.toMap()
        current.copy(projects = current.projects + projects, bindings = current.bindings + bindings) to bindings.size
    }

    suspend fun ensure(sessionId: String, legacyPath: String? = null): WorkspaceBinding = update { current ->
        require(sessionId.isNotBlank()) { "会话标识不能为空" }
        if (MainConversation.isMain(sessionId)) {
            requireWritableFolder(rootDirectory())
            val target = mainConversationDirectory()
            val directory = target.canonicalFile
            check(current.projects.none { Workspace.inside(File(it.path), directory) || Workspace.inside(directory, File(it.path)) }) {
                context.getString(R.string.main_conversation_project_forbidden)
            }
            val bound = WorkspaceBinding(sessionId, null, directory.path)
            check(current.bindings[sessionId]?.let { it == bound } != false) {
                context.getString(R.string.main_conversation_project_forbidden)
            }
            requireWritableFolder(target)
            return@update current.copy(bindings = current.bindings + (sessionId to bound)) to bound
        }
        current.bindings[sessionId]?.let { saved ->
            requireDirectory(saved.rootPath, write = true)
            return@update current to saved
        }
        val directory = if (legacyPath != null) {
            requireDirectory(legacyPath, write = true)
        } else {
            initializeDirectories()
            val parent = defaultChatsDirectory()
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
            var candidate = File(parent, "${stamp}_${UUID.randomUUID().toString().take(8)}")
            while (!candidate.mkdir()) {
                if (!candidate.exists()) throw WorkspaceAccessException("无法创建会话文件夹")
                candidate = File(parent, "${stamp}_${UUID.randomUUID().toString().take(8)}")
            }
            candidate.canonicalFile
        }
        val bound = WorkspaceBinding(sessionId, null, directory.path, legacy = legacyPath != null)
        current.copy(bindings = current.bindings + (sessionId to bound)) to bound
    }

    suspend fun selectProject(sessionId: String, projectId: String?): WorkspaceBinding? = update { current ->
        check(!MainConversation.isMain(sessionId)) { context.getString(R.string.main_conversation_project_forbidden) }
        if (projectId == null) return@update current.copy(bindings = current.bindings - sessionId) to null
        val project = current.projects.firstOrNull { it.id == projectId } ?: throw IOException("项目已不存在")
        val binding = WorkspaceBinding(sessionId, project.id, project.path)
        current.copy(bindings = current.bindings + (sessionId to binding)) to binding
    }

    suspend fun setSelectedProject(projectId: String?) = update { current ->
        require(projectId == null || current.projects.any { it.id == projectId }) { "项目已不存在" }
        current.copy(selectedProjectId = projectId) to Unit
    }

    suspend fun createProject(name: String, path: String? = null, instructions: String? = null): ProjectEntry = update { current ->
        val cleanName = WorkspaceFiles.validName(name)
        initializeDirectories()
        val parent = rootDirectory()
        require(cleanName != DEFAULT_CHATS_DIRECTORY || path != null) { "默认对话是保留的收纳目录名称" }
        val target = File(path ?: File(parent, cleanName).path).canonicalFile
        requirePermittedPath(target)
        requireOutsideMainConversation(target)
        require(target.path != parent.canonicalPath && target.path != defaultChatsDirectory().canonicalPath) { "请选择 agent 内的项目子文件夹" }
        current.projects.firstOrNull { it.path == target.path }?.let { return@update current to it }
        if (target.exists()) throw WorkspaceConflictException("文件夹已存在，请使用“选择文件夹”")
        if (!target.mkdirs()) throw WorkspaceAccessException("无法创建项目文件夹")
        if (!instructions.isNullOrBlank()) WorkspaceFiles.writeText(target, "AGENTS.md", instructions, null, WorkspaceFiles.RULE_LIMIT)
        val project = ProjectEntry(UUID.randomUUID().toString(), cleanName, target.path)
        current.copy(projects = current.projects + project) to project
    }

    suspend fun attachFolder(path: String, name: String? = null): ProjectEntry = update { current ->
        val directory = requireDirectory(path, write = true)
        requireOutsideMainConversation(directory)
        require(directory.path != rootDirectory().canonicalPath) { "请选择具体项目文件夹" }
        require(directory.path != defaultChatsDirectory().canonicalPath) { "请选择默认对话中的具体文件夹" }
        current.projects.firstOrNull { it.path == directory.path }?.let { return@update current to it }
        val project = ProjectEntry(UUID.randomUUID().toString(), name?.let(WorkspaceFiles::validName) ?: directory.name, directory.path)
        current.copy(projects = current.projects + project) to project
    }

    suspend fun promote(sessionId: String, name: String): ProjectEntry {
        val bound = ensure(sessionId)
        return update { current ->
            requireOutsideMainConversation(File(bound.rootPath))
            val existing = current.projects.firstOrNull { it.path == bound.rootPath }
            val project = existing ?: ProjectEntry(UUID.randomUUID().toString(), WorkspaceFiles.validName(name), bound.rootPath)
            val nextBinding = bound.copy(projectId = project.id, legacy = false)
            current.copy(projects = if (existing == null) current.projects + project else current.projects,
                bindings = current.bindings + (sessionId to nextBinding), selectedProjectId = project.id) to project
        }
    }

    suspend fun renameProject(projectId: String, name: String) = update { current ->
        val cleanName = WorkspaceFiles.validName(name)
        require(current.projects.any { it.id == projectId }) { "项目已不存在" }
        current.copy(projects = current.projects.map { if (it.id == projectId) it.copy(name = cleanName) else it }) to Unit
    }

    suspend fun pinProject(projectId: String, pinned: Boolean) = update { current ->
        require(current.projects.any { it.id == projectId }) { "项目已不存在" }
        current.copy(projects = current.projects.map { if (it.id == projectId) it.copy(pinned = pinned) else it }) to Unit
    }

    suspend fun removeProject(projectId: String) = update { current ->
        current.copy(projects = current.projects.filterNot { it.id == projectId },
            selectedProjectId = current.selectedProjectId?.takeUnless { it == projectId },
            bindings = current.bindings.mapValues { (_, binding) -> if (binding.projectId == projectId) binding.copy(projectId = null) else binding }) to Unit
    }

    suspend fun inherit(parentSessionId: String, childSessionId: String) = update { current ->
        if (MainConversation.isMain(childSessionId)) return@update current to Unit
        val source = current.bindings[parentSessionId]
        val next = source?.let { current.copy(bindings = current.bindings + (childSessionId to it.copy(sessionId = childSessionId))) } ?: current
        next to Unit
    }

    suspend fun removeSession(sessionId: String) = update { current -> current.copy(bindings = current.bindings - sessionId) to Unit }

    suspend fun listFiles(sessionId: String, relativePath: String = "", showHidden: Boolean = false): List<WorkspaceFileEntry> =
        withRoot(sessionId) { WorkspaceFiles.list(it, relativePath, showHidden) }

    suspend fun fileFor(sessionId: String, relativePath: String): File = withRoot(sessionId) { WorkspaceFiles.resolve(it, relativePath) }
    suspend fun uriFor(sessionId: String, relativePath: String): Uri = withRoot(sessionId) { WorkspaceFiles.uriFor(context, it, relativePath) }
    suspend fun readText(sessionId: String, relativePath: String, maxBytes: Int = WorkspaceFiles.TEXT_LIMIT): WorkspaceText =
        withRoot(sessionId) { WorkspaceFiles.readText(it, relativePath, maxBytes) }

    suspend fun saveText(sessionId: String, relativePath: String, text: String, expectedRevision: String?): WorkspaceText =
        withRoot(sessionId) { WorkspaceFiles.writeText(it, relativePath, text, expectedRevision) }

    suspend fun readRule(sessionId: String): WorkspaceText = readText(sessionId, "AGENTS.md", WorkspaceFiles.RULE_LIMIT)
    suspend fun saveRule(sessionId: String, text: String, expectedRevision: String?): WorkspaceText =
        withRoot(sessionId) { WorkspaceFiles.writeText(it, "AGENTS.md", text, expectedRevision, WorkspaceFiles.RULE_LIMIT) }

    suspend fun readProjectRule(projectId: String): WorkspaceText = withContext(Dispatchers.IO) {
        val project = project(projectId) ?: throw IOException("项目已不存在")
        WorkspaceFiles.readText(requireDirectory(project.path, write = false), "AGENTS.md", WorkspaceFiles.RULE_LIMIT)
    }

    suspend fun saveProjectRule(projectId: String, text: String, expectedRevision: String?): WorkspaceText = withContext(Dispatchers.IO) {
        val project = project(projectId) ?: throw IOException("项目已不存在")
        WorkspaceFiles.writeText(requireDirectory(project.path, write = true), "AGENTS.md", text, expectedRevision, WorkspaceFiles.RULE_LIMIT)
    }

    suspend fun inspectProjectDirectory(path: String): Pair<String, WorkspaceText> = withContext(Dispatchers.IO) {
        val directory = projectDirectory(path)
        directory.path to WorkspaceFiles.readText(directory, "AGENTS.md", WorkspaceFiles.RULE_LIMIT)
    }

    suspend fun saveProjectSettings(projectId: String, originalPath: String, path: String, text: String, expectedRevision: String?) = update { current ->
        val project = current.projects.firstOrNull { it.id == projectId } ?: throw IOException("项目已不存在")
        check(project.path == originalPath) { "项目目录已改变，请重新打开设置" }
        val directory = projectDirectory(path)
        require(current.projects.none { it.id != projectId && it.path == directory.path }) { "此文件夹已由另一项目使用" }
        val rule = WorkspaceFiles.readText(directory, "AGENTS.md", WorkspaceFiles.RULE_LIMIT)
        if (rule.truncated || rule.revision != expectedRevision) throw WorkspaceConflictException("项目指令已改变，请重新打开设置")
        if (rule.text != text) WorkspaceFiles.writeText(directory, "AGENTS.md", text, expectedRevision, WorkspaceFiles.RULE_LIMIT)
        if (directory.path == project.path) return@update current to Unit
        current.copy(
            projects = current.projects.map { if (it.id == projectId) it.copy(path = directory.path) else it },
            bindings = current.bindings.mapValues { (_, binding) ->
                if (binding.projectId == projectId) binding.copy(rootPath = directory.path, pendingProjectRoot = true) else binding
            },
        ) to Unit
    }

    suspend fun markProjectRootApplied(sessionId: String, rootPath: String) = update { current ->
        val binding = current.bindings[sessionId]
        if (binding?.pendingProjectRoot != true || binding.rootPath != rootPath) current to Unit
        else current.copy(bindings = current.bindings + (sessionId to binding.copy(pendingProjectRoot = false))) to Unit
    }

    suspend fun listPrivateProjectDirectories(relativePath: String): List<WorkspaceFileEntry> = withContext(Dispatchers.IO) {
        initializeDirectories()
        WorkspaceFiles.list(requireDirectory(rootDirectory().path, write = false), relativePath, showHidden = false)
            .filter { it.isDirectory && !it.isSymlink }
    }

    suspend fun listProjectFiles(projectId: String?, relativePath: String): List<WorkspaceFileEntry> =
        withContext(Dispatchers.IO) { WorkspaceFiles.list(browsingRoot(projectId), relativePath, showHidden = false) }

    suspend fun projectFileFor(projectId: String?, relativePath: String): File =
        withContext(Dispatchers.IO) { WorkspaceFiles.resolve(browsingRoot(projectId), relativePath) }

    private fun browsingRoot(projectId: String?): File {
        if (projectId != null) return requireDirectory(project(projectId)?.path ?: throw IOException("项目已不存在"), write = false)
        initializeDirectories()
        return requireDirectory(defaultChatsDirectory().path, write = false)
    }

    private fun projectDirectory(path: String): File = requireDirectory(path, write = true).also {
        require(it.path != rootDirectory().canonicalPath && it.path != defaultChatsDirectory().canonicalPath) { "请选择具体项目文件夹" }
        requireOutsideMainConversation(it)
    }

    private fun requireOutsideMainConversation(directory: File) {
        val mainDirectory = mainConversationDirectory()
        require(!Workspace.inside(mainDirectory, directory) && !Workspace.inside(directory, mainDirectory)) {
            context.getString(R.string.main_conversation_project_forbidden)
        }
    }

    suspend fun importUri(sessionId: String, uri: Uri, relativeDirectory: String = "attachments"): WorkspaceFileEntry =
        withRoot(sessionId) { WorkspaceFiles.importUri(context, it, uri, relativeDirectory) }

    suspend fun createFolder(sessionId: String, parentPath: String, name: String): WorkspaceFileEntry =
        withRoot(sessionId) { WorkspaceFiles.createFolder(it, parentPath, name) }

    suspend fun createFile(sessionId: String, parentPath: String, name: String, text: String = ""): WorkspaceFileEntry =
        withRoot(sessionId) { WorkspaceFiles.createFile(it, parentPath, name, text) }

    suspend fun rename(sessionId: String, path: String, newName: String): WorkspaceFileEntry =
        withRoot(sessionId) { WorkspaceFiles.rename(it, path, newName) }

    suspend fun delete(sessionId: String, path: String) = withRoot(sessionId) { WorkspaceFiles.delete(it, path) }
    suspend fun export(sessionId: String, path: String, destination: Uri) = withRoot(sessionId) { WorkspaceFiles.export(context, it, path, destination) }

    internal fun agentExportRoot(binding: WorkspaceBinding): File = requireDirectory(binding.rootPath, write = false)

    fun folderPath(uri: Uri): String {
        Workspace.fileOfUri(context, uri)?.let { return it.canonicalPath }
        require(uri.authority == "com.android.externalstorage.documents") { "请选择手机本地文件夹，云盘文件请先导入" }
        val documentId = if (DocumentsContract.isTreeUri(uri)) DocumentsContract.getTreeDocumentId(uri) else DocumentsContract.getDocumentId(uri)
        val volume = documentId.substringBefore(':')
        val relative = documentId.substringAfter(':', "")
        require(relative.split('/').none { it == ".." }) { "文件夹路径无效" }
        @Suppress("DEPRECATION")
        val root = if (volume.equals("primary", true)) Environment.getExternalStorageDirectory() else {
            require(volume.matches(Regex("[A-Za-z0-9_-]+"))) { "存储卷标识无效" }
            File("/storage", volume)
        }
        return File(root, relative).canonicalPath
    }

    private suspend fun <T> withRoot(sessionId: String, action: (File) -> T): T {
        val binding = ensure(sessionId)
        return withContext(Dispatchers.IO) { action(requireDirectory(binding.rootPath, write = false)) }
    }

    private fun requireDirectory(path: String, write: Boolean): File {
        val directory = File(path).canonicalFile
        requirePermittedPath(directory)
        if (!directory.isDirectory) throw WorkspaceAccessException("工作文件夹不存在，请重新选择：${directory.path}")
        if (!directory.canRead() || (write && !directory.canWrite())) throw WorkspaceAccessException("无法访问工作文件夹，请检查文件权限：${directory.path}")
        return directory
    }

    private fun isPrivateWorkspace(file: File): Boolean =
        !Files.isSymbolicLink(rootDirectory().toPath()) && Workspace.inside(rootDirectory(), file) ||
            !Files.isSymbolicLink(Workspace.home(context).toPath()) && Workspace.inside(Workspace.home(context), file)

    private fun requirePermittedPath(file: File) {
        if (isPrivateWorkspace(file)) return
        require(file.path.startsWith("/storage/") && file.path.split('/').size > 3) { "请选择手机共享存储中的项目文件夹" }
        requireSharedAccess()
    }

    private fun requireSharedAccess() {
        if (!hasAllFilesAccess(context)) throw WorkspaceAccessException("请先在手机权限中授予“所有文件访问”，再创建或选择工作目录")
    }

    private fun initializeDirectories() {
        requireWritableFolder(rootDirectory())
        requireWritableFolder(defaultChatsDirectory())
    }

    private fun requireWritableFolder(directory: File) {
        if (!directory.isDirectory) directory.mkdirs()
        if (Files.isSymbolicLink(directory.toPath()) || !directory.isDirectory || !directory.canRead() || !directory.canWrite()) {
            throw WorkspaceAccessException("无法创建或访问工作文件夹：${directory.path}")
        }
    }

    private fun readIndex(): WorkspaceIndex = runCatching {
        val source = if (indexFile.exists()) indexFile else File(indexDirectory, "index.json.bak")
        if (source.exists()) json.decodeFromString<WorkspaceIndex>(source.readText()) else WorkspaceIndex()
    }.getOrElse { WorkspaceIndex(error = "工作区记录读取失败，原文件已保留：${it.message}") }

    private fun writeIndex(index: WorkspaceIndex) {
        val bytes = json.encodeToString(index).toByteArray(Charsets.UTF_8)
        val staged = File(indexDirectory, "index.json.new")
        try {
            FileOutputStream(staged).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            // AtomicFile can log a failed replacement without reporting it to the caller.
            Files.move(staged.toPath(), indexFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            staged.delete()
        }
    }

    private suspend fun <T> update(action: (WorkspaceIndex) -> Pair<WorkspaceIndex, T>): T = withContext(Dispatchers.IO) {
        indexMutex.withLock {
            if (!indexDirectory.isDirectory && !indexDirectory.mkdirs()) throw IOException("无法创建工作区记录目录")
            RandomAccessFile(File(indexDirectory, "index.lock"), "rw").use { locked ->
                locked.channel.lock().use {
                    val current = readIndex()
                    current.error?.let { throw IOException(it) }
                    val (next, result) = action(current)
                    if (next != current) writeIndex(next)
                    mutableState.value = next
                    result
                }
            }
        }
    }

    private companion object {
        const val DEFAULT_CHATS_DIRECTORY = "默认对话"
        // FileChannel rejects overlapping locks in the same process.
        val indexMutex = Mutex()
    }
}
