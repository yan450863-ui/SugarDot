package io.github.jackwener.dsh.core.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

/** In-memory receipts only. A process restart or an installation never replays a command. */
internal class LinuxToolJobs(
    private val installedRoot: () -> File?,
    private val requestInstall: () -> Unit,
    private val start: (File, LinuxToolWorkspace, String) -> LinuxEngineLauncher.Started,
    private val retentionMs: Long = LinuxToolsLifecycle.IDLE_CACHE_RELEASE_MS,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val entries = linkedMapOf<String, Entry>()
    // Keep only a task identifier. Dismissing the install sheet must never turn into a retry.
    private val promptedTasks = mutableMapOf<String, Long>()

    internal data class Result(val status: String, val exitCode: Int? = null, val error: String? = null, val message: String? = null)

    internal class Entry(val session: String, val call: String, val cwd: String) {
        val id = "linux-${UUID.randomUUID()}"
        val output = LinuxToolOutput()
        val ready = CompletableDeferred<Unit>()
        lateinit var worker: Job
        @Volatile var result = Result("running")
    }

    suspend fun execute(
        session: String, task: Long, call: String, workspace: LinuxToolWorkspace, command: String, timeoutMs: Long,
        background: Boolean, onStarted: (Entry) -> Unit = {}, stillAuthorized: suspend () -> Boolean,
    ): Entry {
        val entry = Entry(session, call, workspace.cwd.path)
        val caller = currentCoroutineContext()
        synchronized(entries) {
            require(entries.values.none { it.session == session && it.call == call }) { "此调用已有回执，命令不会重复执行。" }
            if (entries.size >= 24) {
                val oldest = entries.values.firstOrNull { it.worker.isCompleted }
                    ?: throw LinuxToolsBusyException("正在执行的 Linux 命令过多，本次未执行。")
                entries.remove(oldest.id)
            }
            if (entries.values.count { !it.worker.isCompleted } >= 4) {
                throw LinuxToolsBusyException("已有 4 条 Linux 命令在运行，本次未执行。")
            }
            entry.worker = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    entry.result = LinuxToolsLifecycle.acquire().use {
                        if (!stillAuthorized()) return@use Result("not_executed", error = "not_authorized",
                            message = "会话权限或工作目录已变化，命令未执行。")
                        val root = installedRoot()
                        caller.ensureActive()
                        currentCoroutineContext().ensureActive()
                        if (root == null) {
                            return@use Result("not_executed", error = "linux_not_installed",
                                message = "Linux v2 尚未安装。本次命令未执行，也不会自动重放。请等待用户安装并重新发起，勿重复调用。")
                        }
                        val exit = withTimeoutOrNull(timeoutMs) {
                            runInterruptible {
                                caller.ensureActive()
                                val ready = EngineMetrics.shared.beginLinuxStart()
                                runLinuxProcess(start(root, workspace, command), entry.output) {
                                    ready()
                                    onStarted(entry)
                                    entry.ready.complete(Unit)
                                }
                            }
                        }
                        when (exit) {
                            null -> Result("timeout", error = "timeout", message = "Linux 命令超时，已停止。请先检查已产生的结果。")
                            0 -> Result("exited", exit)
                            else -> Result("exited", exit, "linux_exit", "Linux 命令退出码为 $exit。")
                        }
                    }
                    // Release maintenance exclusion before the UI can start installing.
                    if (entry.result.error == "linux_not_installed") {
                        caller.ensureActive()
                        currentCoroutineContext().ensureActive()
                        if (synchronized(entries) { promptedTasks.put(session, task) != task }) requestInstall()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (busy: LinuxToolsBusyException) {
                    entry.result = Result("not_executed", error = "linux_busy", message = busy.message)
                } catch (e: Exception) {
                    entry.result = Result("failed", error = "linux_failed", message =
                        "Linux 命令未能正常完成，请检查执行结果后再决定是否重试。${e.message.orEmpty().take(300)}")
                }
            }
            entries[entry.id] = entry
            entry.worker.invokeOnCompletion { cause ->
                if (cause != null) entry.result = Result("cancelled", error = "cancelled", message = "Linux 命令已取消。")
                entry.ready.complete(Unit)
                expire(entry.id)
            }
        }
        try {
            caller.ensureActive()
            entry.worker.start()
            if (background) entry.ready.await() else entry.worker.join()
            caller.ensureActive()
            return entry
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { entry.worker.cancelAndJoin() }
            throw cancelled
        }
    }

    private fun expire(id: String) {
        scope.launch {
            delay(retentionMs)
            synchronized(entries) { entries.remove(id) }
        }
    }

    fun find(session: String, id: String): Entry? = synchronized(entries) { entries[id]?.takeIf { it.session == session } }

    fun forget(session: String) {
        cancel(session)
        synchronized(entries) {
            promptedTasks.remove(session)
            entries.values.removeAll { it.session == session }
        }
    }

    /** The capability channel may cancel by call, a whole session tree, or a retired engine. */
    fun cancel(session: String?, call: String? = null) {
        val workers = synchronized(entries) {
            entries.values.filter {
                (session == null || session == it.session || (call == null && it.session.startsWith("$session/"))) &&
                    (call == null || call == it.call)
            }.map { it.worker }
        }
        workers.forEach { it.cancel() }
    }
}
