package io.github.jackwener.dsh.core.workspace

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import io.github.jackwener.dsh.core.platform.Workspace
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class WorkspaceFileEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val size: Long,
    val modifiedAt: Long,
    val isSymlink: Boolean = false,
)

data class WorkspaceText(val text: String, val revision: String?, val exists: Boolean, val truncated: Boolean = false)

object WorkspaceFiles {
    const val TEXT_LIMIT = 256 * 1024
    const val RULE_LIMIT = 1024 * 1024
    private val hiddenDirectories = setOf("node_modules", ".venv", "__pycache__", ".gradle", ".cache")

    fun validName(name: String): String {
        val value = name.trim()
        require(value.isNotEmpty() && value != "." && value != ".." && value.length <= 180) { "请输入有效名称" }
        require(value.none { it == '/' || it == '\\' || it.code < 32 }) { "名称不能包含路径分隔符或控制字符" }
        return value
    }

    fun inside(root: File, file: File): Boolean {
        val parent = root.canonicalPath
        val target = file.canonicalPath
        return target == parent || target.startsWith(parent + File.separator)
    }

    fun resolve(root: File, relativePath: String): File {
        require(!File(relativePath).isAbsolute && relativePath.split('/', '\\').none { it == ".." }) { "文件路径超出工作目录" }
        val target = File(root, relativePath)
        require(inside(root, target)) { "文件链接指向工作目录之外" }
        return target
    }

    fun list(root: File, relativePath: String, showHidden: Boolean): List<WorkspaceFileEntry> {
        val directory = resolve(root, relativePath)
        require(directory.isDirectory) { "文件夹不存在" }
        val files = directory.listFiles() ?: throw WorkspaceAccessException("无法读取文件夹")
        return files.filter { showHidden || (!it.name.startsWith('.') && it.name !in hiddenDirectories) }
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenByDescending { it.lastModified() }.thenBy { it.name.lowercase() })
            .map { entry(root, it) }
    }

    fun readText(root: File, relativePath: String, maxBytes: Int = TEXT_LIMIT): WorkspaceText {
        require(maxBytes in 1..RULE_LIMIT) { "文本读取上限无效" }
        val file = resolve(root, relativePath)
        if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return WorkspaceText("", null, false)
        require(file.isFile) { "请选择文本文件" }
        val bytes = file.inputStream().use { readLimited(it, maxBytes + 1) }
        if (bytes.any { it == 0.toByte() }) throw IOException("此文件为二进制，请使用其他应用打开")
        val truncated = bytes.size > maxBytes
        val content = bytes.copyOf(minOf(bytes.size, maxBytes))
        return WorkspaceText(content.toString(Charsets.UTF_8), if (truncated) null else digest(content), true, truncated)
    }

    @Synchronized
    fun writeText(root: File, relativePath: String, text: String, expectedRevision: String?, maxBytes: Int = TEXT_LIMIT): WorkspaceText {
        val file = resolve(root, relativePath)
        require(file.path != root.path) { "不能写入工作目录本身" }
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= maxBytes) { "文本超过编辑大小限制" }
        val current = readText(root, relativePath, maxBytes)
        if (current.truncated || current.revision != expectedRevision) throw WorkspaceConflictException("文件已被修改，请重新载入或另存副本")
        val parent = file.parentFile ?: throw IOException("文件路径无效")
        require(parent.isDirectory) { "父文件夹不存在" }
        require(!Files.isSymbolicLink(file.toPath())) { "请直接编辑链接的目标文件" }
        val temporary = File.createTempFile(".dsh-edit-", ".tmp", parent)
        try {
            temporary.outputStream().use { output -> output.write(bytes); output.fd.sync() }
            val beforeCommit = readText(root, relativePath, maxBytes)
            if (beforeCommit.truncated || beforeCommit.revision != expectedRevision) throw WorkspaceConflictException("文件保存期间被其他任务修改，请重新载入")
            require(inside(root, file)) { "文件路径已改变" }
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
        return WorkspaceText(text, digest(bytes), true)
    }

    @Synchronized
    fun createFolder(root: File, parentPath: String, name: String): WorkspaceFileEntry {
        val parent = resolve(root, parentPath)
        require(parent.isDirectory) { "父文件夹不存在" }
        val target = File(parent, validName(name))
        if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) throw WorkspaceConflictException("同名文件已经存在")
        if (!target.mkdir()) throw IOException("无法创建文件夹")
        return entry(root, target)
    }

    @Synchronized
    fun createFile(root: File, parentPath: String, name: String, text: String = ""): WorkspaceFileEntry {
        val parent = resolve(root, parentPath)
        require(parent.isDirectory) { "父文件夹不存在" }
        val target = File(parent, validName(name))
        val relative = target.relativeTo(root).invariantSeparatorsPath
        writeText(root, relative, text, null)
        return entry(root, target)
    }

    @Synchronized
    fun rename(root: File, relativePath: String, newName: String): WorkspaceFileEntry {
        val source = resolve(root, relativePath)
        require(source.canonicalPath != root.canonicalPath) { "请通过项目管理修改项目名称" }
        require(Files.exists(source.toPath(), LinkOption.NOFOLLOW_LINKS)) { "文件已不存在" }
        val target = File(source.parentFile, validName(newName))
        if (target.path == source.path) return entry(root, source)
        if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) throw WorkspaceConflictException("同名文件已经存在")
        if (!source.renameTo(target)) throw IOException("无法重命名文件")
        return entry(root, target)
    }

    @Synchronized
    fun delete(root: File, relativePath: String) {
        val target = resolve(root, relativePath)
        require(target.canonicalPath != root.canonicalPath) { "不能在文件列表中删除整个项目目录" }
        removeTree(root, target)
    }

    private fun removeTree(root: File, target: File) {
        if (Files.isSymbolicLink(target.toPath())) {
            Files.delete(target.toPath())
            return
        }
        require(inside(root, target)) { "删除目标超出工作目录" }
        if (target.isDirectory) {
            val children = target.listFiles() ?: throw IOException("无法读取待删除目录")
            children.forEach { removeTree(root, it) }
        }
        if (target.exists() && !target.delete()) throw IOException("无法删除 ${target.name}")
    }

    @Synchronized
    fun importUri(context: Context, root: File, uri: Uri, relativeDirectory: String): WorkspaceFileEntry {
        val directory = resolve(root, relativeDirectory)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("无法创建附件目录")
        val displayed = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: "导入文件_${System.currentTimeMillis()}"
        val safe = validName(displayed.replace('/', '_').replace('\\', '_').filter { it.code >= 32 })
        val temporary = File.createTempFile(".dsh-import-", ".tmp", directory)
        try {
            val source = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
            source.use { input -> temporary.outputStream().use { output -> input.copyTo(output); output.fd.sync() } }
            var counter = 0
            var target: File
            do {
                val name = if (counter == 0) safe else {
                    val dot = safe.lastIndexOf('.').takeIf { it > 0 } ?: safe.length
                    safe.substring(0, dot) + " ($counter)" + safe.substring(dot)
                }
                target = File(directory, name)
                counter++
            } while (!target.createNewFile())
            try {
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (error: Throwable) {
                target.delete()
                throw error
            }
            return entry(root, target)
        } finally {
            temporary.delete()
        }
    }

    fun uriFor(context: Context, root: File, relativePath: String): Uri {
        val file = resolve(root, relativePath)
        require(file.isFile) { "请选择文件" }
        val privateHome = Workspace.home(context)
        val document = Workspace.docIdOf(privateHome, file)
        return if (document != null) DocumentsContract.buildDocumentUri(Workspace.authority(context), document)
        else FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }

    fun export(context: Context, root: File, relativePath: String, destination: Uri) {
        val source = resolve(root, relativePath)
        require(source.exists()) { "文件已不存在" }
        val snapshot = File.createTempFile("workspace-export-", ".tmp", context.cacheDir)
        try {
            snapshot.outputStream().use { stream ->
                if (source.isFile) source.inputStream().use { it.copyTo(stream) }
                else ZipOutputStream(stream).use { zip ->
                    source.walkTopDown().onEnter { inside(root, it) && !Files.isSymbolicLink(it.toPath()) }.forEach { file ->
                        if (file == source || Files.isSymbolicLink(file.toPath())) return@forEach
                        require(inside(root, file)) { "导出遇到外部链接" }
                        val name = file.relativeTo(source).invariantSeparatorsPath + if (file.isDirectory) "/" else ""
                        zip.putNextEntry(ZipEntry(name))
                        if (file.isFile) file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            val output = context.contentResolver.openOutputStream(destination, "wt") ?: throw IOException("无法写入导出位置")
            output.use { stream -> snapshot.inputStream().use { it.copyTo(stream) } }
        } finally {
            snapshot.delete()
        }
    }

    private fun entry(root: File, file: File) = WorkspaceFileEntry(file.name, file.relativeTo(root).invariantSeparatorsPath,
        file.isDirectory, if (file.isFile) file.length() else 0, file.lastModified(), Files.isSymbolicLink(file.toPath()))

    fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    internal fun readLimited(input: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream(minOf(limit, 8192))
        val buffer = ByteArray(minOf(limit, 8192))
        while (output.size() < limit) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size()))
            if (count < 0) break
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
