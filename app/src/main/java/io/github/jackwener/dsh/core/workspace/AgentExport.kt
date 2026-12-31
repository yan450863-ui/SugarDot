package io.github.jackwener.dsh.core.workspace

import io.github.jackwener.dsh.core.platform.Workspace.DIRECTORY_NAME
import io.github.jackwener.dsh.core.capability.tools.hasAllFilesAccess
import android.os.Environment
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class AgentExportDestination internal constructor(
    val label: String,
    internal val tree: String,
    internal val documentId: String,
    internal val revision: String,
)

@Singleton
class AgentExport @Inject constructor(
    @ApplicationContext private val context: Context,
    private val workspaces: WorkspaceRepository,
) {
    private val resolver = context.contentResolver
    private val prefs = context.getSharedPreferences("agent_export", Context.MODE_PRIVATE)
    private val transfers = Mutex()
    private val destinationLock = Any()
    private var activeTree: Uri? = null // Access only with destinationLock held.

    private val autoTree = "file:///SugarDot"
    private val defaultRoot get() = File(Environment.getExternalStorageDirectory(), DIRECTORY_NAME)

    suspend fun initializeDefault() = withContext(Dispatchers.IO) {
        synchronized(destinationLock) {
            if (!prefs.contains(TREE_PREF) && !prefs.getBoolean("disabled", false) && hasAllFilesAccess(context)) {
                runCatching { ensureExportDirectory(defaultRoot) }
            }
            Unit
        }
    }

    fun authorized(): Boolean = destination() != null
    fun destinationLabel(): String? = destination()?.label

    fun destination(): AgentExportDestination? {
        val selection = prefs.all
        if (TREE_PREF !in selection) {
            if (selection["disabled"] == true || !hasAllFilesAccess(context)) return null
            val root = defaultRoot
            if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS) || !root.canWrite()) return null
            return AgentExportDestination("/$DIRECTORY_NAME", autoTree, root.path, "default")
        }
        val tree = (selection[TREE_PREF] as? String)?.let(Uri::parse) ?: return null
        val treeId = verifiedTreeId(tree) ?: return null
        val documentId = selection[DOCUMENT_PREF] as? String ?: treeId
        val label = exportDocumentLabel(treeId, documentId) ?: return null
        return if (hasGrant(tree)) AgentExportDestination(label, tree.toString(), documentId, selection[REVISION_PREF] as? String ?: "legacy") else null
    }

    fun grant(uri: Uri, resultFlags: Int = ACCESS_FLAGS): AgentExportDestination = configure(uri, resultFlags, createChild = false)

    suspend fun createAgentUnder(uri: Uri, resultFlags: Int): AgentExportDestination = withContext(Dispatchers.IO) {
        configure(uri, resultFlags, createChild = true)
    }

    private fun configure(uri: Uri, resultFlags: Int, createChild: Boolean): AgentExportDestination = synchronized(destinationLock) {
        val treeId = requireNotNull(verifiedTreeId(uri)) { "请选择手机内部存储中的文件夹；不能选择存储根目录、Android 目录、SD 卡或云盘" }
        if (resultFlags and ACCESS_FLAGS != ACCESS_FLAGS) throw SecurityException("导出文件夹需要读写授权")
        val prior = prefs.getString(TREE_PREF, null)?.let(Uri::parse)
        val alreadyGranted = hasGrant(uri)
        resolver.takePersistableUriPermission(uri, ACCESS_FLAGS)
        try {
            if (!hasGrant(uri)) throw SecurityException("无法保存导出文件夹授权")
            val treeDocument = DocumentsContract.buildDocumentUriUsingTree(uri, treeId)
            val destinationId = if (createChild && !treeId.substringAfter(':').substringAfterLast('/').equals(DIRECTORY_NAME, ignoreCase = true)) {
                ensureCreatable(treeDocument)
                directory(treeDocument, DIRECTORY_NAME).id
            } else treeId
            val label = exportDocumentLabel(treeId, destinationId) ?: throw IOException("无法确认 SugarDot 子文件夹的位置")
            ensureCreatable(DocumentsContract.buildDocumentUriUsingTree(uri, destinationId))
            val selection = AgentExportDestination(label, uri.toString(), destinationId, UUID.randomUUID().toString())
            if (!prefs.edit().putString(TREE_PREF, selection.tree).putString(DOCUMENT_PREF, selection.documentId)
                    .putString(REVISION_PREF, selection.revision).commit()) {
                throw IOException("无法保存导出文件夹设置")
            }
            // Drop the app's previous export grant after selecting a different folder.
            if (prior != null && prior != uri && prior != activeTree) releaseGrant(prior)
            selection
        } catch (failure: Exception) {
            if (!alreadyGranted) releaseGrant(uri)
            throw failure
        }
    }

    suspend fun revokeDestination() = withContext(Dispatchers.IO) {
        synchronized(destinationLock) {
            val prior = prefs.getString(TREE_PREF, null)?.let(Uri::parse)
            if (!prefs.edit().putBoolean("disabled", true).remove(TREE_PREF).remove(DOCUMENT_PREF).remove(REVISION_PREF).commit()) throw IOException("无法撤销导出文件夹设置")
            if (prior != null && prior != activeTree) releaseGrant(prior)
        }
    }

    internal fun transferDirectory(binding: WorkspaceBinding, path: String, selection: AgentExportDestination): String {
        requireAgentExportDestination(selection, destination())
        val root = workspaces.agentExportRoot(binding)
        return (listOf(selection.label) + hierarchy(binding, root, agentExportSegments(path))).joinToString("/")
    }

    // Serialize unbinding with exports so a queued transfer cannot recreate a deleted chat's folder.
    internal suspend fun removeSession(sessionId: String) = withContext(Dispatchers.IO) {
        transfers.withLock {
            val binding = workspaces.removeSession(sessionId) ?: return@withLock
            val source = binding.defaultRoot ?: binding.rootPath.takeIf { binding.projectId == null && !binding.legacy }
                ?: return@withLock
            val workspace = File(source)
            if (workspace.parentFile != workspaces.defaultChatsDirectory()) return@withLock
            val key = "created_export/" + workspace.name
            val identity = prefs.getString(key, null) ?: return@withLock
            val remaining = workspaces.state.value
            if (remaining.bindings.values.any { it.rootPath == source || it.defaultRoot == source }) return@withLock
            prefs.edit().remove(key).apply()
            synchronized(destinationLock) {
                runCatching {
                    if (destination()?.tree == autoTree) {
                        val folder = File(File(defaultRoot, DEFAULT_GROUP), workspace.name)
                        if (canReleaseExport(folder, identity, exportDirectoryIdentity(folder), workspace, remaining)) {
                            // rmdir is directory-only even if another app replaces the path after our check.
                            ProcessBuilder("/system/bin/rmdir", folder.path).start().waitFor()
                        }
                    }
                }
            }
            Unit
        }
    }

    suspend fun export(
        sessionId: String, path: String, expectedBinding: WorkspaceBinding, move: Boolean = false,
        expectedDestination: AgentExportDestination? = null, expectedDirectory: String? = null,
    ): String {
        val selection = expectedDestination ?: destination() ?: throw SecurityException("请先选择并授权导出文件夹")
        return withContext(Dispatchers.IO) {
            transfers.withLock {
                withSelectedTree(selection) { tree -> copyFile(tree, selection, sessionId, path, expectedBinding, move, expectedDirectory) }
            }
        }
    }

    internal suspend fun receiveDesktopFile(name: String, write: suspend (java.io.OutputStream) -> Unit): String =
        withContext(Dispatchers.IO) {
            val selection = destination() ?: throw SecurityException("请先选择外部文件夹")
            transfers.withLock {
                withSelectedTree(selection) { tree ->
                    val local = if (selection.tree == autoTree) reserveExportFile(defaultRoot, emptyList(), name) else null
                    val document = if (local == null) createDocument(tree, selection, emptyList(), name) else null
                    try {
                        val output = local?.outputStream() ?: resolver.openOutputStream(requireNotNull(document).first, "w")
                            ?: throw IOException("无法写入外部文件夹")
                        output.use { write(it) }
                        currentCoroutineContext().ensureActive()
                        local?.let { selection.label + "/" + it.name } ?: requireNotNull(document).second
                    } catch (failure: Throwable) {
                        runCatching { local?.delete() ?: DocumentsContract.deleteDocument(resolver, requireNotNull(document).first) }
                        throw failure
                    }
                }
            }
        }

    private suspend fun <T> withSelectedTree(selection: AgentExportDestination, block: suspend (Uri) -> T): T {
        val tree = Uri.parse(selection.tree)
        synchronized(destinationLock) {
            requireAgentExportDestination(selection, destination())
            if (selection.tree != autoTree) activeTree = tree
        }
        return try {
            block(tree)
        } finally {
            synchronized(destinationLock) {
                activeTree = null
                if (selection.tree != autoTree && prefs.getString(TREE_PREF, null) != selection.tree) releaseGrant(tree)
            }
        }
    }

    private suspend fun copyFile(
        tree: Uri, selection: AgentExportDestination, sessionId: String, path: String,
        expectedBinding: WorkspaceBinding, move: Boolean, expectedDirectory: String?,
    ): String {
        val binding = requireAgentExportBinding(expectedBinding, workspaces.binding(sessionId))
        val root = workspaces.agentExportRoot(binding)
        val relative = agentExportSegments(path)
        val source = exportSource(root, relative)
        val original = stamp(source)
        val hierarchy = hierarchy(binding, root, relative)
        if (expectedDirectory != null && expectedDirectory != (listOf(selection.label) + hierarchy).joinToString("/")) {
            throw WorkspaceConflictException("导出路径已改变，请重新发起导出")
        }
        val local = if (selection.tree == autoTree) {
            requireAgentExportDestination(selection, destination())
            reserveExportFile(defaultRoot, hierarchy, relative.last()) { created ->
                if (binding.projectId == null && !binding.legacy && root.parentFile == workspaces.defaultChatsDirectory() &&
                    created == File(File(defaultRoot, DEFAULT_GROUP), root.name)) {
                    prefs.edit().putString("created_export/" + root.name, exportDirectoryIdentity(created)).apply()
                }
            }
        } else null
        val document = if (local == null) createDocument(tree, selection, hierarchy, relative.last()) else null
        val displayPath = local?.let { (listOf(selection.label) + hierarchy + it.name).joinToString("/") }
            ?: requireNotNull(document).second
        var verified = false
        return try {
            currentCoroutineContext().ensureActive()
            val written = openSource(source).use { input ->
                val output = local?.outputStream() ?: resolver.openOutputStream(requireNotNull(document).first, "w") ?: throw IOException("无法写入 $displayPath")
                output.use { transferDigest(input, it) }
            }
            val stored = (local?.inputStream() ?: resolver.openInputStream(requireNotNull(document).first))?.use { transferDigest(it) }
                ?: throw IOException("无法回读 $displayPath")
            if (!MessageDigest.isEqual(written, stored)) throw IOException("导出内容核对失败：$displayPath")
            requireAgentExportDestination(selection, destination())
            verified = true
            currentCoroutineContext().ensureActive()
            val unchanged = workspaces.binding(sessionId) == binding && runCatching {
                exportSource(root, relative) == source && stamp(source) == original
            }.getOrDefault(false)
            if (!unchanged) throw IOException("复制时原文件已变化，原件未删除，已保留副本：$displayPath")
            if (move) {
                val latest = try {
                    openSource(source).use { transferDigest(it) }
                } catch (failure: IOException) {
                    throw IOException("无法确认原文件是否已变化，原件未删除，已保留副本：$displayPath", failure)
                }
                currentCoroutineContext().ensureActive()
                if (!MessageDigest.isEqual(written, latest) || workspaces.binding(sessionId) != binding || !runCatching {
                        exportSource(root, relative) == source && stamp(source) == original
                    }.getOrDefault(false)) {
                    throw IOException("移动前原文件已变化，原件未删除，已保留副本：$displayPath")
                }
                synchronized(destinationLock) {
                    requireAgentExportDestination(selection, destination())
                    if (!source.delete()) throw IOException("无法删除原文件，已保留副本：$displayPath")
                }
            }
            displayPath
        } catch (failure: WorkspaceConflictException) {
            verified = false
            throw failure
        } finally {
            if (!verified) runCatching { local?.delete() ?: DocumentsContract.deleteDocument(resolver, requireNotNull(document).first) }
        }
    }

    private suspend fun createDocument(tree: Uri, selection: AgentExportDestination, hierarchy: List<String>, fileName: String): Pair<Uri, String> {
        var parent = synchronized(destinationLock) {
            requireAgentExportDestination(selection, destination())
            selectedBase(tree, selection.documentId)
        }
        val display = mutableListOf(selection.label)
        for (segment in hierarchy) {
            currentCoroutineContext().ensureActive()
            val directory = synchronized(destinationLock) {
                requireAgentExportDestination(selection, destination())
                directory(parent, segment)
            }
            parent = directory.uri
            display += directory.name
        }
        // SAF creates a new document; an existing document is never opened for writing.
        val children = children(parent)
        val safeName = nextAgentExportName(fileName, children.mapTo(mutableSetOf()) { it.name })
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(safeName.substringAfterLast('.', "").lowercase(Locale.ROOT))
            ?: "application/octet-stream"
        val destination = synchronized(destinationLock) {
            requireAgentExportDestination(selection, destination())
            create(parent, mime, safeName, children)
        }
        val displayPath = (display + destination.name).joinToString("/")
        return destination.uri to displayPath
    }

    private fun hasGrant(uri: Uri): Boolean = resolver.persistedUriPermissions.any { grant ->
        grant.uri == uri && grant.isReadPermission && grant.isWritePermission
    }

    private fun releaseGrant(uri: Uri) {
        runCatching { resolver.releasePersistableUriPermission(uri, ACCESS_FLAGS) }
    }

    private fun verifiedTreeId(uri: Uri): String? {
        if (uri.scheme != "content" || uri.authority != AUTHORITY || uri.pathSegments.size != 2 ||
            uri.query != null || uri.fragment != null || !DocumentsContract.isTreeUri(uri)) return null
        return DocumentsContract.getTreeDocumentId(uri).takeIf { primaryExportFolderLabel(it) != null }
    }

    private fun ensureCreatable(directory: Uri) {
        val creatable = resolver.query(directory, arrayOf(Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS), null, null, null)?.use { row ->
            row.moveToFirst() && row.getString(0) == Document.MIME_TYPE_DIR && (row.getInt(1) and Document.FLAG_DIR_SUPPORTS_CREATE) != 0
        } ?: false
        if (!creatable) throw IOException("所选文件夹无法创建文件，请选择其他文件夹")
    }

    private fun selectedBase(tree: Uri, documentId: String): Uri {
        val treeId = DocumentsContract.getTreeDocumentId(tree)
        val base = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
        if (treeId == documentId) return base
        val name = documentId.substringAfterLast('/')
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, treeId)
        val entries = children(parent)
        val existing = entries.firstOrNull { it.id == documentId }
        if (existing != null && existing.mime == Document.MIME_TYPE_DIR) return base
        if (entries.any { it.name.equals(name, ignoreCase = true) }) throw WorkspaceConflictException("原 Agent 路径已被占用，请重新选择导出文件夹")
        val restored = create(parent, Document.MIME_TYPE_DIR, name, entries)
        if (restored.id != documentId) {
            runCatching { DocumentsContract.deleteDocument(resolver, restored.uri) }
            throw WorkspaceConflictException("无法恢复原 Agent 路径，请重新选择导出文件夹")
        }
        return base
    }

    private fun hierarchy(binding: WorkspaceBinding, root: File, relative: List<String>): List<String> {
        val project = binding.projectId?.let(workspaces::project)
        val group = if (project != null) {
            val name = WorkspaceFiles.validName(project.name)
            val duplicate = workspaces.state.value.projects.any { it.id != project.id && it.name.equals(project.name, ignoreCase = true) }
            listOf(if (duplicate || name.equals(DEFAULT_GROUP, true)) labelWithId(name, project.id) else name)
        } else {
            val name = WorkspaceFiles.validName(root.name)
            val stable = if (root.parentFile == workspaces.defaultChatsDirectory().canonicalFile) name else labelWithId(name, binding.sessionId)
            listOf(DEFAULT_GROUP, stable)
        }
        return group + relative.dropLast(1)
    }

    private data class Entry(val uri: Uri, val id: String, val name: String, val mime: String)

    private fun children(parent: Uri): List<Entry> {
        val parentId = DocumentsContract.getDocumentId(parent)
        val table = DocumentsContract.buildChildDocumentsUriUsingTree(parent, parentId)
        return resolver.query(table, COLUMNS, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    add(Entry(DocumentsContract.buildDocumentUriUsingTree(parent, id), id, cursor.getString(1).orEmpty(), cursor.getString(2).orEmpty()))
                }
            }
        } ?: throw IOException("无法读取导出目录")
    }

    private fun directory(parent: Uri, name: String): Entry {
        val existing = children(parent)
        val matching = existing.firstOrNull { it.name == name } ?: existing.firstOrNull { it.name.equals(name, ignoreCase = true) }
        if (matching != null && matching.mime == Document.MIME_TYPE_DIR) return matching
        if (matching != null) throw IOException("导出目录中已有同名文件，无法创建文件夹：$name")
        return create(parent, Document.MIME_TYPE_DIR, name, existing)
    }

    private fun create(parent: Uri, mime: String, name: String, prior: List<Entry>): Entry {
        val uri = DocumentsContract.createDocument(resolver, parent, mime, name) ?: throw IOException("无法在导出目录中创建 $name")
        val id = DocumentsContract.getDocumentId(uri)
        if (prior.any { it.id == id }) throw IOException("导出位置已存在：$name")
        val treeDocument = DocumentsContract.buildDocumentUriUsingTree(parent, id)
        try {
            return resolver.query(treeDocument, COLUMNS, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) Entry(treeDocument, id, cursor.getString(1)?.takeIf { it.isNotBlank() } ?: name, cursor.getString(2).orEmpty()) else null
            } ?: throw IOException("无法确认刚创建的文件或文件夹：$name")
        } catch (failure: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, treeDocument) }
            throw failure
        }
    }

    private companion object {
        const val AUTHORITY = "com.android.externalstorage.documents"
        const val TREE_PREF = "tree_uri"
        const val DOCUMENT_PREF = "document_id"
        const val REVISION_PREF = "tree_revision"
        const val DEFAULT_GROUP = "默认对话"
        const val ACCESS_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
    }
}

internal fun primaryExportFolderLabel(documentId: String): String? {
    val relative = documentId.takeIf { it.startsWith("primary:") }?.substringAfter(':') ?: return null
    val segments = relative.split('/')
    if (segments.first().equals("Android", ignoreCase = true) || segments.any { segment ->
        segment.isBlank() || segment == "." || segment == ".." || segment.any { it == '\\' || it == ':' || it.isISOControl() }
    }) return null
    return "/$relative"
}

internal fun exportDocumentLabel(treeId: String, documentId: String): String? {
    val tree = primaryExportFolderLabel(treeId) ?: return null
    val target = primaryExportFolderLabel(documentId) ?: return null
    if (target == tree) return target
    val child = target.removePrefix("$tree/")
    return target.takeIf { child.equals("Agent", ignoreCase = true) || child.equals(DIRECTORY_NAME, true) }
}

/** Comparison only: the model's string never becomes the URI used for file operations. */
internal fun matchesExportFolder(requested: String, selected: String): Boolean {
    val path = requested.trimEnd('/').let {
        val knownPrefix = listOf("/storage/emulated/0/", "/storage/self/primary/", "/sdcard/").firstOrNull(it::startsWith)
        if (knownPrefix != null) it.removePrefix(knownPrefix) else it.removePrefix("/")
    }
    return primaryExportFolderLabel("primary:$path") == selected
}

internal fun requireAgentExportDestination(expected: AgentExportDestination, current: AgentExportDestination?) {
    if (expected != current) throw WorkspaceConflictException("导出文件夹已改变或授权已失效，请重新发起导出")
}

internal fun requireAgentExportBinding(expected: WorkspaceBinding, current: WorkspaceBinding?): WorkspaceBinding {
    if (current != expected) throw WorkspaceConflictException("工作区已改变，请重新打开文件或发起导出")
    return expected
}

internal fun agentExportSegments(path: String): List<String> = path.split('/').also { segments ->
    require(segments.all { it.isNotBlank() && it != "." && it != ".." && it.none { c -> c == '\\' || c.code < 32 } }) {
        "请输入工作区内的相对文件路径"
    }
}

internal fun exportSource(root: File, segments: List<String>): File {
    var source = root
    for (segment in segments) {
        source = File(source, segment)
        require(!Files.isSymbolicLink(source.toPath())) { "不能导出符号链接：${segments.joinToString("/")}" }
    }
    require(WorkspaceFiles.inside(root, source) && source != root) { "文件超出工作区" }
    if (!Files.exists(source.toPath(), LinkOption.NOFOLLOW_LINKS)) throw FileNotFoundException("未找到工作区文件：${segments.joinToString("/")}")
    require(Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS)) { "请选择一个普通文件" }
    return source
}

private data class SourceStamp(val key: Any?, val bytes: Long, val modified: java.nio.file.attribute.FileTime)

private fun stamp(file: File): SourceStamp {
    val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    if (!attrs.isRegularFile) throw IOException("请选择一个普通文件")
    return SourceStamp(attrs.fileKey(), attrs.size(), attrs.lastModifiedTime())
}

internal fun openSource(file: File): InputStream {
    val descriptor = try {
        Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
    } catch (failure: ErrnoException) {
        throw IOException("无法读取工作区原文件", failure)
    }
    try {
        if (!OsConstants.S_ISREG(Os.fstat(descriptor).st_mode)) throw IOException("请选择一个普通文件")
        ParcelFileDescriptor.dup(descriptor).use { duplicate ->
            val actual = File(Os.readlink("/proc/self/fd/${duplicate.fd}"))
            if (actual.canonicalFile != file.absoluteFile) throw IOException("工作区原文件路径已变化")
        }
    } catch (failure: Throwable) {
        runCatching { Os.close(descriptor) }
        throw if (failure is ErrnoException) IOException("无法确认工作区原文件", failure) else failure
    }
    // FileInputStream(FileDescriptor) on Android doesn't own this descriptor.
    return object : FileInputStream(descriptor) {
        override fun close() {
            try { super.close() } finally { Os.close(descriptor) }
        }
    }
}

private suspend fun transferDigest(input: InputStream, output: OutputStream? = null): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    val coroutine = currentCoroutineContext()
    while (true) {
        coroutine.ensureActive()
        val count = input.read(buffer)
        if (count < 0) break
        digest.update(buffer, 0, count)
        output?.write(buffer, 0, count)
    }
    return digest.digest()
}

internal fun nextAgentExportName(name: String, occupied: Set<String>): String {
    val unavailable = occupied.mapTo(mutableSetOf()) { it.lowercase(Locale.ROOT) }
    if (name.lowercase(Locale.ROOT) !in unavailable) return name
    val dot = name.lastIndexOf('.').takeIf { it in 1 until name.lastIndex } ?: name.length
    val stem = name.substring(0, dot)
    val extension = name.substring(dot)
    return generateSequence(2) { it + 1 }.map { number ->
        val tail = " ($number)$extension"
        fitAgentExportName(stem, tail)
    }.first { it.lowercase(Locale.ROOT) !in unavailable }
}

private fun labelWithId(name: String, id: String): String =
    fitAgentExportName(name, "-${id.filter { it.isLetterOrDigit() }.take(12)}")

private fun fitAgentExportName(stem: String, tail: String): String {
    var end = stem.length
    while (end > 0 && (stem.substring(0, end) + tail).toByteArray(Charsets.UTF_8).size > 255) {
        end = stem.offsetByCodePoints(end, -1)
    }
    val name = stem.substring(0, end) + tail
    require(name.toByteArray(Charsets.UTF_8).size <= 255) { "导出文件名太长" }
    return name
}

private fun exportDirectoryIdentity(folder: File): String? = runCatching {
    val stat = Os.lstat(folder.path)
    if (OsConstants.S_ISDIR(stat.st_mode) && stat.st_ino > 0 && folder.canonicalFile == folder.absoluteFile)
        "${stat.st_dev}:${stat.st_ino}" else null
}.getOrNull()

internal fun canReleaseExport(folder: File, recorded: String, current: String?, workspace: File, remaining: WorkspaceIndex): Boolean {
    if (current != recorded || remaining.error != null) return false
    fun protected(path: String) = path.equals(workspace.path, true) || path.equals(folder.path, true) ||
        folder.path.startsWith(path.trimEnd(File.separatorChar) + File.separator, ignoreCase = true)
    return remaining.projects.none { protected(it.path) } &&
        remaining.bindings.values.none { protected(it.rootPath) || it.defaultRoot?.let(::protected) == true } &&
        folder.list()?.isEmpty() == true
}

internal fun ensureExportDirectory(folder: File, onCreated: (File) -> Unit = {}): File {
    if (folder.mkdir()) onCreated(folder)
    else if (!Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) throw IOException("无法创建目录 ${folder.name}")
    return folder
}

internal fun reserveExportFile(root: File, hierarchy: List<String>, name: String, onCreated: (File) -> Unit = {}): File {
    var parent = ensureExportDirectory(root)
    for (part in hierarchy) parent = ensureExportDirectory(File(parent, WorkspaceFiles.validName(part)), onCreated)
    val occupied = parent.list()?.toSet() ?: throw IOException("无法读取导出目录")
    val file = File(parent, nextAgentExportName(WorkspaceFiles.validName(name), occupied))
    if (!file.createNewFile()) throw IOException("文件已存在，请重试")
    return file
}
