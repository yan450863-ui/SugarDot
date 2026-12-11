package io.github.jackwener.dsh.core.engine

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException

internal enum class FileKind { NONE, FILE, DIRECTORY, SYMLINK, OTHER }

internal object LinuxFsOps : FsOps {
    override fun lstat(file: File): FileKind {
        val stat = try {
            Os.lstat(file.path)
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return FileKind.NONE
            throw IOException("lstat ${file.name}: ${error.message}", error)
        }
        return when {
            OsConstants.S_ISREG(stat.st_mode) -> FileKind.FILE
            OsConstants.S_ISDIR(stat.st_mode) -> FileKind.DIRECTORY
            OsConstants.S_ISLNK(stat.st_mode) -> FileKind.SYMLINK
            else -> FileKind.OTHER
        }
    }

    override fun symlink(target: String, link: File) {
        Os.symlink(target, link.path)
    }

    override fun chmod(file: File, mode: Int) {
        Os.chmod(file.path, mode)
    }

    fun removeTree(file: File) {
        when (lstat(file)) {
            FileKind.NONE -> return
            FileKind.DIRECTORY -> {
                chmod(file, 0b111_000_000)
                val children = file.listFiles() ?: throw IOException("不能读取运行环境目录 ${file.name}")
                children.forEach(::removeTree)
            }
            else -> Unit
        }
        if (!file.delete()) throw IOException("不能清理运行环境文件 ${file.name}")
    }
}

internal interface FsOps {
    fun lstat(file: File): FileKind
    fun symlink(target: String, link: File)
    fun chmod(file: File, mode: Int)
}
