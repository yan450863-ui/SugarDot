package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.channels.OverlappingFileLockException

/** The v1 rootfs is independent of the current Linux tools and of the bind-mounted workspaces. */
internal object LegacyLinux {
    private val mutex = Mutex()

    suspend fun inspect(context: Context): LegacyLinuxInfo = access(context) { it.inspect() }

    /** Use a user-selected CreateDocument("application/zip") URI outside SugarDot. */
    suspend fun export(context: Context, destination: Uri) {
        validateLegacyLinuxDestination(context.packageName, destination.scheme, destination.authority)
        access(context) { store ->
            store.export {
                context.contentResolver.openOutputStream(destination, "wt")
                    ?: throw IOException("无法打开 Linux v1 导出文件")
            }
        }
    }

    suspend fun clear(context: Context, confirmed: Boolean) {
        if (!confirmed) return
        access(context) { it.clear(confirmed) }
    }

    private suspend fun <T> access(context: Context, action: (LegacyLinuxStore) -> T): T =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                try {
                    AndroidLegacyDirectory.files(context.filesDir).use { files ->
                        action(LegacyLinuxStore(files) { ensureActive() })
                    }
                } catch (error: ErrnoException) {
                    throw IOException("无法安全访问 Linux v1 环境", error)
                } catch (error: OverlappingFileLockException) {
                    throw IOException("Linux v1 环境正在使用，请稍后再试", error)
                }
            }
        }
}

/**
 * Android's public Os API has no openat. Resolve exactly one name against a pinned directory fd,
 * never the original path through a possibly replaced ancestor. Only the kernel fd reference is
 * dereferenced. All names from disk are single components, opened with O_NOFOLLOW or lstat/readlink.
 */
private class AndroidLegacyDirectory(
    private val fd: ParcelFileDescriptor,
    override val metadata: LegacyLinuxStat,
) : LegacyLinuxDirectory {
    private val directory = File("/proc/self/fd/${fd.fd}")

    override fun close() = fd.close()

    override fun names(): List<String> = directory.list()?.toList()
        ?: throw IOException("无法列出 Linux v1 目录")

    override fun stat(name: String): LegacyLinuxStat? = try {
        Os.lstat(child(name)).metadata()
    } catch (error: ErrnoException) {
        if (error.errno != OsConstants.ENOENT) throw error
        null
    }

    override fun directory(name: String, expected: LegacyLinuxStat): LegacyLinuxDirectory =
        AndroidLegacyDirectory(open(child(name), expected), expected)

    override fun input(name: String, expected: LegacyLinuxStat): InputStream =
        ParcelFileDescriptor.AutoCloseInputStream(open(child(name), expected))

    override fun readLink(name: String): String = Os.readlink(child(name))

    override fun lock(name: String, expected: LegacyLinuxStat): Closeable {
        // The v1 installer already created this file. Never create, truncate or remove it here.
        val stream = ParcelFileDescriptor.AutoCloseOutputStream(open(child(name), expected, OsConstants.O_RDWR))
        try {
            val lock = stream.channel.tryLock() ?: throw IOException("Linux v1 正在安装，请稍后再试")
            return Closeable { stream.use { lock.release() } }
        } catch (error: Throwable) {
            stream.close()
            throw error
        }
    }

    override fun makeWritable() {
        val mode = metadata.mode and 0xFFF
        if (mode and 0b111_000_000 != 0b111_000_000) {
            Os.fchmod(fd.fileDescriptor, mode or 0b111_000_000)
        }
    }

    // remove(3) unlinks a symlink itself, or removes an already empty directory.
    override fun remove(name: String) = Os.remove(child(name))

    private fun child(name: String): String {
        require(name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\u0000' !in name)
        return File(directory, name).path
    }

    companion object {
        fun files(filesDir: File): LegacyLinuxDirectory {
            val stat = Os.lstat(filesDir.path).metadata()
            if (stat.kind != LegacyLinuxKind.DIRECTORY || stat.uid != Process.myUid()) {
                throw IOException("应用数据目录异常")
            }
            return AndroidLegacyDirectory(open(filesDir.path, stat), stat)
        }

        private fun open(path: String, expected: LegacyLinuxStat, access: Int = OsConstants.O_RDONLY): ParcelFileDescriptor {
            val flags = access or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC or OsConstants.O_NONBLOCK
            val raw = Os.open(path, flags, 0)
            try {
                if (Os.fstat(raw).metadata() != expected) throw IOException("Linux v1 文件已变化，请重试")
                return ParcelFileDescriptor.dup(raw)
            } finally {
                Os.close(raw)
            }
        }

        private fun StructStat.metadata() = LegacyLinuxStat(
            kind = when {
                OsConstants.S_ISREG(st_mode) -> LegacyLinuxKind.FILE
                OsConstants.S_ISDIR(st_mode) -> LegacyLinuxKind.DIRECTORY
                OsConstants.S_ISLNK(st_mode) -> LegacyLinuxKind.SYMLINK
                else -> LegacyLinuxKind.OTHER
            },
            device = st_dev, inode = st_ino, links = st_nlink, size = st_size,
            mode = st_mode, uid = st_uid, gid = st_gid,
            modified = st_mtim.tv_sec, modifiedNanos = st_mtim.tv_nsec,
            changed = st_ctim.tv_sec, changedNanos = st_ctim.tv_nsec,
        )
    }
}
