package io.github.jackwener.dsh.core.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** A destructive runtime operation was requested while a Linux process still uses the rootfs. */
class LinuxToolsBusyException(message: String = "Linux 工具正在运行，请先结束任务再修复或卸载。") : IllegalStateException(message)

/**
 * Shared lifetime gate for PRoot commands and runtime maintenance.
 *
 * Callers acquire a lease before resolving the installed rootfs and keep it until the child has
 * exited. Maintenance reserves the same gate for its entire duration. Never queue a command
 * behind a repair, or hold a monitor while calling into the installer.
 */
internal class LinuxToolsLifecycleState(
    private val idleCacheReleaseMs: Long = LinuxToolsLifecycle.IDLE_CACHE_RELEASE_MS,
    private val deleteCache: (File) -> Unit = { LinuxFsOps.removeTree(it) },
) : AutoCloseable {
    private val gate = ReentrantLock()
    private val mutableActive = MutableStateFlow(0)
    private val cacheDirectories = LinkedHashSet<File>()
    private val cleanupExecutor = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "linux-tools-cache-cleaner").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private var cleanup: ScheduledFuture<*>? = null
    private var generation = 0L
    private var maintenance = false

    val active: StateFlow<Int> = mutableActive.asStateFlow()

    fun acquire(): Lease = gate.withLock {
        if (maintenance) throw LinuxToolsBusyException("正在维护 Linux，命令未执行。")
        generation++
        cleanup?.cancel(false)
        cleanup = null
        mutableActive.value += 1
        Lease(this)
    }

    fun <T> whileIdle(action: () -> T): T {
        gate.withLock {
            if (mutableActive.value != 0) throw LinuxToolsBusyException()
            if (maintenance) throw LinuxToolsBusyException("正在维护 Linux，请稍后再试。")
            maintenance = true
        }
        return try { action() } finally { gate.withLock { maintenance = false } }
    }

    fun registerCacheDirectory(directory: File) = gate.withLock {
        cacheDirectories += directory.absoluteFile
        if (mutableActive.value == 0) scheduleCleanupLocked()
    }

    private fun release() = gate.withLock {
        check(mutableActive.value > 0) { "Linux command lease underflow" }
        mutableActive.value -= 1
        if (mutableActive.value == 0) scheduleCleanupLocked()
    }

    private fun scheduleCleanupLocked() {
        if (cacheDirectories.isEmpty() || cleanup != null) return
        val scheduled = generation
        cleanup = cleanupExecutor.schedule({
            gate.withLock {
                if (generation != scheduled) return@withLock
                cleanup = null
                if (mutableActive.value != 0) return@withLock
                val removed = mutableListOf<File>()
                cacheDirectories.forEach { directory ->
                    runCatching { deleteCache(directory) }.onSuccess { removed += directory }
                }
                cacheDirectories.removeAll(removed.toSet())
                if (cacheDirectories.isNotEmpty()) scheduleCleanupLocked()
            }
        }, idleCacheReleaseMs, TimeUnit.MILLISECONDS)
    }

    override fun close() {
        gate.withLock {
            cleanup?.cancel(false)
            cleanup = null
        }
        cleanupExecutor.shutdownNow()
    }

    internal class Lease(private val owner: LinuxToolsLifecycleState) : AutoCloseable {
        private val released = AtomicBoolean(false)
        override fun close() {
            if (released.compareAndSet(false, true)) owner.release()
        }
    }
}

/** Process-wide Linux command and maintenance lifecycle. */
object LinuxToolsLifecycle {
    const val IDLE_CACHE_RELEASE_MS = 10 * 60_000L

    private val state = LinuxToolsLifecycleState()

    val active: StateFlow<Int> get() = state.active

    fun <T> whileIdle(action: () -> T): T = state.whileIdle(action)

    internal fun acquire(): LinuxToolsLifecycleState.Lease = state.acquire()

    internal fun registerCacheDirectory(directory: File) = state.registerCacheDirectory(directory)
}
