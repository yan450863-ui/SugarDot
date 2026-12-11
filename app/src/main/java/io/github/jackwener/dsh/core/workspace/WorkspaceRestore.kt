package io.github.jackwener.dsh.core.workspace

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID

enum class FileVerification { Matches, Changed, Unrecorded }

object WorkspaceRestore {
    fun verify(root: File, change: WorkspaceChange): FileVerification {
        val file = WorkspaceFiles.resolve(root, change.relativePath)
        if (change.kind == "deleted") return if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) FileVerification.Changed else FileVerification.Matches
        val expected = change.afterHash ?: change.afterText?.toByteArray()?.let(WorkspaceFiles::digest) ?: return FileVerification.Unrecorded
        if (Files.isSymbolicLink(file.toPath()) || !file.isFile || file.length() > WorkspaceFiles.TEXT_LIMIT) return FileVerification.Changed
        return if (WorkspaceFiles.digest(file.readBytes()) == expected) FileVerification.Matches else FileVerification.Changed
    }

    @Synchronized
    fun restore(root: File, change: WorkspaceChange) {
        require(verify(root, change) == FileVerification.Matches) { "当前文件已变化或未保存完整内容，请先核对，避免覆盖后续修改" }
        val file = WorkspaceFiles.resolve(root, change.relativePath)
        when (change.kind) {
            "added" -> {
                val trash = WorkspaceFiles.resolve(root, ".sugardot-trash/${UUID.randomUUID()}")
                check(trash.mkdirs()) { "无法创建项目回收目录" }
                Files.move(file.toPath(), File(trash, file.name).toPath(), StandardCopyOption.ATOMIC_MOVE)
            }
            "modified", "deleted" -> {
                val text = requireNotNull(change.beforeText) { "未保留修改前的完整文本，无法恢复" }
                val expected = change.beforeHash ?: WorkspaceFiles.digest(text.toByteArray())
                require(WorkspaceFiles.digest(text.toByteArray()) == expected) { "保存的原文不完整，无法恢复" }
                require(file.parentFile?.isDirectory == true || file.parentFile?.mkdirs() == true) { "无法创建原文件夹" }
                val after = if (change.kind == "deleted") null else change.afterHash ?: change.afterText?.toByteArray()?.let(WorkspaceFiles::digest)
                WorkspaceFiles.writeText(root, change.relativePath, text, after)
                check(WorkspaceFiles.digest(file.readBytes()) == expected) { "恢复后内容核对失败" }
            }
            else -> error("不支持的改动类型")
        }
    }
}
