package io.github.jackwener.dsh.core.ecosystem

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.browser.BrowserAttachmentApproval
import io.github.jackwener.dsh.core.browser.browserDownloadClient
import io.github.jackwener.dsh.core.browser.downloadAttachment
import io.github.jackwener.dsh.core.browser.publicAttachmentUrl
import io.github.jackwener.dsh.core.browser.BrowserAttachmentOffer
import io.github.jackwener.dsh.core.browser.BrowserDownloadTarget
import io.github.jackwener.dsh.core.browser.BrowserFailure
import io.github.jackwener.dsh.core.browser.DOWNLOAD_DIRECTORY
import io.github.jackwener.dsh.core.browser.publishBrowserDownload
import io.github.jackwener.dsh.core.workspace.WorkspaceBinding
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONObject

@Serializable
internal enum class DownloadPhase { Queued, Checking, Downloading, Saving, Complete, Failed, AuthorizationRequired, Uncertain }

@Serializable
internal data class BackgroundDownload(
    val id: String,
    val requestId: String,
    val binding: WorkspaceBinding,
    val turnKey: String,
    val url: String,
    val name: String,
    val phase: DownloadPhase = DownloadPhase.Queued,
    val taskId: String? = null,
    val hostComplete: Boolean = false,
    val progress: Int? = null,
    val file: String? = null,
    val bytes: Long? = null,
    val error: String? = null,
    val completedAt: Long? = null,
    val checkedAt: Long? = null,
    val builtIn: Boolean = false, // Older journal entries belong to Jian App.
) {
    val pending get() = phase in setOf(DownloadPhase.Queued, DownloadPhase.Checking, DownloadPhase.Downloading, DownloadPhase.Saving)

    // No taskId means there is no read-only host lookup. Never replay an uncertain submission.
    val canReconcile get() = taskId != null && (phase == DownloadPhase.Uncertain || phase == DownloadPhase.AuthorizationRequired)

    fun receipt() = JSONObject().put("downloadId", id).put("source", if (builtIn) "built_in" else "jian_app").put("status", phase.name.lowercase())
        .put("progress", progress).put("path", file).put("bytes", bytes).put("message", error)
        .apply {
            if (phase == DownloadPhase.Uncertain) put("nextAction", if (taskId == null)
                "No host task ID was returned. Check Jian App manually. Do not submit another download."
                else "Check the original downloadId with jian_download_status. Do not submit another download.")
            if (phase == DownloadPhase.AuthorizationRequired) put("nextAction",
                "Open this file's row in SugarDot → Background tasks and select Authorize in Jian App. The same task resumes on return. Use jian_download_status with this downloadId; do not submit the file again.")
        }
}

@Singleton
class BackgroundDownloads @Inject constructor(
    @ApplicationContext context: Context,
    private val host: JianDownloadClient,
    private val workspaces: WorkspaceRepository,
) {
    private val preferences = context.getSharedPreferences("download-center", Context.MODE_PRIVATE)
    private val usePeer = MutableStateFlow(preferences.getBoolean("prefer-jian", false))
    internal val preferJian = usePeer.asStateFlow()
    internal fun setPreferJian(value: Boolean) {
        preferences.edit().putBoolean("prefer-jian", value).apply()
        usePeer.value = value
    }

    private val client by lazy { browserDownloadClient() }
    private val journal = AtomicFile(File(context.noBackupFilesDir, "background-downloads.json"))
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val rows = MutableStateFlow(emptyList<BackgroundDownload>())
    internal val tasks = rows.asStateFlow()
    private val workers = mutableSetOf<String>()
    private val manualRetries = ConcurrentHashMap.newKeySet<String>()
    private val authorization = Mutex()
    private var loaded = false

    internal fun restore() {
        scope.launch {
            try {
                lock.withLock {
                    load()
                    rows.value.filter { it.pending }.forEach { task ->
                        // Never re-submit an interrupted transfer after process death.
                        if (task.builtIn) write(task.copy(phase = DownloadPhase.Failed, progress = null,
                            error = "下载中断，请检查下载目录后重试。")) else start(task)
                    }
                }
            } catch (failure: Exception) {
                Log.w(TAG, "Could not restore download tasks", failure)
            }
        }
    }

    internal suspend fun prior(sessionId: String, id: String, expectedUrl: String? = null): JSONObject? = withContext(Dispatchers.IO) {
        lock.withLock {
            load()
            rows.value.firstOrNull { it.id == id && it.binding.sessionId == sessionId }?.let { task ->
                if (expectedUrl != null && task.url != expectedUrl) {
                    throw BrowserFailure("download_request_conflict", "This request ID already belongs to another attachment.")
                }
                task.receipt()
            }
        }
    }

    /** Status lookups may resume polling an accepted task, but never submit or request a grant. */
    internal suspend fun status(sessionId: String, id: String): JSONObject? = withContext(Dispatchers.IO) {
        val receipt = lock.withLock {
            load()
            val row = rows.value.firstOrNull { it.id == id && it.binding.sessionId == sessionId } ?: return@withContext null
            if (row.canReconcile && id !in manualRetries && id !in workers) {
                val checking = row.copy(phase = DownloadPhase.Checking, error = null, checkedAt = System.currentTimeMillis())
                write(checking)
                start(checking)
            }
            row.receipt()
        }
        waitForReceipt(sessionId, id, receipt)
    }

    internal suspend fun waitForReceipt(sessionId: String, id: String, current: JSONObject): JSONObject {
        return withTimeoutOrNull(15_000L) {
            tasks.first { list -> list.none { it.id == id && it.binding.sessionId == sessionId && it.pending } }
            prior(sessionId, id)
        } ?: prior(sessionId, id) ?: current
    }

    internal suspend fun enqueue(offer: BrowserAttachmentOffer, approval: BrowserAttachmentApproval): JSONObject = withContext(Dispatchers.IO) {
        lock.withLock {
            load()
            val task = rows.value.firstOrNull { it.id == offer.id } ?: BackgroundDownload(
                offer.id, offer.id, offer.binding, approval.turnKey, offer.url.toString(), offer.name, builtIn = approval.builtIn,
            ).also { write(it) }
            if (task.binding != offer.binding || task.url != offer.url.toString())
                throw BrowserFailure("download_request_conflict", "该编号已用于其他附件或对话。")
            if (task.pending) start(task, approval.record)
            task.receipt()
        }
    }

    internal suspend fun retry(id: String) {
        if (!manualRetries.add(id)) return
        try {
            var original = withContext(Dispatchers.IO) { lock.withLock { load(); rows.value.firstOrNull { it.id == id } } } ?: return
            if (original.phase !in setOf(DownloadPhase.AuthorizationRequired, DownloadPhase.Failed, DownloadPhase.Uncertain)) return
            if (original.phase == DownloadPhase.Uncertain && !original.canReconcile) return
            if (original.phase == DownloadPhase.AuthorizationRequired) {
                // A single host permission covers this capability. Never open two prompts at once.
                if (!authorization.tryLock()) {
                    withContext(Dispatchers.IO) { lock.withLock { write(original.copy(error = "已有授权请求在等待处理，请先完成该请求。")) } }
                    return
                }
                try {
                    withContext(Dispatchers.IO) { lock.withLock {
                        original = original.copy(error = "正在等待简应用的授权结果…", checkedAt = System.currentTimeMillis())
                        write(original)
                    } }
                    try { host.authorizeBackground() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) {
                        val reason = (error as? BrowserFailure)?.message ?: "未能完成下载授权，请在简应用中检查联通和公开附件权限。"
                        withContext(Dispatchers.IO) { lock.withLock {
                            write(original.copy(error = reason, checkedAt = System.currentTimeMillis()))
                        } }
                        return
                    }
                } finally {
                    authorization.unlock()
                }
            }
            withContext(Dispatchers.IO) {
                lock.withLock {
                    if (id in workers || rows.value.firstOrNull { it.id == id } != original) return@withLock
                    val newRequest = original.phase == DownloadPhase.Failed && !original.hostComplete
                    val task = original.copy(
                        requestId = if (newRequest) UUID.randomUUID().toString() else original.requestId,
                        taskId = if (newRequest) null else original.taskId,
                        phase = if (newRequest || original.taskId == null) DownloadPhase.Queued else DownloadPhase.Checking,
                        error = null, progress = null, checkedAt = System.currentTimeMillis(),
                    )
                    write(task)
                    start(task)
                }
            }
        } finally {
            manualRetries.remove(id)
        }
    }

    private fun load() {
        if (loaded) return
        try {
            rows.value = json.decodeFromString(journal.readFully().decodeToString())
        } catch (_: java.io.FileNotFoundException) {
            rows.value = emptyList()
        }
        loaded = true
    }

    private fun write(task: BackgroundDownload) {
        val current = rows.value
        val updated = if (current.none { it.id == task.id }) listOf(task) + current
        else current.map { if (it.id == task.id) task else it }
        val stream = journal.startWrite()
        try {
            stream.write(json.encodeToString(updated).encodeToByteArray())
            journal.finishWrite(stream)
        } catch (failure: Exception) {
            journal.failWrite(stream)
            throw failure
        }
        rows.value = updated
    }

    private fun start(initial: BackgroundDownload, record: (suspend (String) -> Unit)? = null) {
        if (!workers.add(initial.id)) return
        scope.launch {
            var current = initial
            var registered = true
            suspend fun update(next: BackgroundDownload) {
                if (next == current) return
                lock.withLock { write(next) }
                current = next
            }
            try {
                val job = currentCoroutineContext()
                fun checkWorkspace() {
                    job.ensureActive()
                    if (workspaces.binding(initial.binding.sessionId) != initial.binding ||
                        !workspaces.isPrivateWorkspace(initial.binding.rootPath)) {
                        throw BrowserFailure("download_workspace_changed", "The conversation workspace has changed.")
                    }
                }
                if (current.taskId == null) checkWorkspace()
                if (initial.builtIn) {
                    val url = publicAttachmentUrl(initial.url) ?: throw BrowserFailure("invalid_attachment_url", "下载地址无效。")
                    val target = BrowserDownloadTarget(initial.binding.sessionId, initial.binding.rootPath)
                    update(current.copy(phase = DownloadPhase.Downloading))
                    var bytes = 0L
                    publishBrowserDownload(target, initial.name, ::checkWorkspace, write = { staged ->
                        var last = -1
                        Files.newOutputStream(staged.toPath(), WRITE, NOFOLLOW_LINKS).use { output ->
                            bytes = client.downloadAttachment(url, output) { received, total ->
                                if (received == 0L && total > staged.usableSpace) throw BrowserFailure("download_space", "存储空间不足。")
                                if (total > 0) {
                                    val percent = (received * 100 / total).toInt().coerceAtMost(99)
                                    if (percent != last) {
                                        last = percent
                                        checkWorkspace()
                                        rows.update { list -> list.map { if (it.id == initial.id) it.copy(progress = percent) else it } }
                                    }
                                }
                            }
                        }
                        update(current.copy(phase = DownloadPhase.Saving))
                    }, record = { file ->
                        update(current.copy(phase = DownloadPhase.Complete, file = "$DOWNLOAD_DIRECTORY/${file.name}",
                            bytes = bytes, completedAt = System.currentTimeMillis()))
                    })
                    // Failure to append the optional chat event must not mark a published file as failed.
                    try { record?.invoke(checkNotNull(current.file)) }
                    catch (e: Exception) { Log.w(TAG, "Could not append the download event", e) }
                    return@launch
                }
                val task = current.taskId ?: run {
                    if (current.phase != DownloadPhase.Queued) throw unknownResult()
                    host.availabilityProblem()?.let { throw DownloadState(DownloadPhase.Failed, it) }
                    // Persist the handoff before IPC. Recovery of an interrupted call cannot replay it.
                    update(current.copy(phase = DownloadPhase.Checking))
                    val reply = host.enqueueBackground(current.requestId, current.url, current.name)
                    val snapshot = taskSnapshot(reply)
                    val id = snapshot.optString("taskId")
                    if (!validId(id) || snapshot.optString("requestId") != current.requestId) throw unknownResult()
                    update(current.copy(taskId = id))
                    id
                }
                var lastChange = SystemClock.elapsedRealtime()
                var lastHostState: String? = null
                while (true) {
                    val snapshot = taskSnapshot(host.backgroundStatus(task), admitted = true)
                    if (snapshot.optString("taskId") != task || snapshot.optString("requestId") != current.requestId) {
                        throw unknownResult()
                    }
                    val state = snapshot.optString("state")
                    when (state) {
                        "ACCEPTED", "QUEUED", "PAUSED", "RUNNING" -> {
                            val step = if (state == "RUNNING") DownloadPhase.Downloading else DownloadPhase.Queued
                            val progress = snapshot.optInt("progress", -1).takeIf { it in 0..100 }
                            val now = SystemClock.elapsedRealtime()
                            if (state != lastHostState || progress != current.progress) lastChange = now
                            lastHostState = state
                            val limit = if (state == "RUNNING") 10 * 60_000L else 2 * 60_000L
                            if (now - lastChange >= limit) throw DownloadState(DownloadPhase.Uncertain,
                                "下载状态长时间未更新，可按原编号核对。")
                            update(current.copy(phase = step, progress = progress))
                            delay(1_500)
                        }
                        "FAILED", "CANCELLED" -> throw DownloadState(DownloadPhase.Failed, detail(snapshot, "下载已失败或取消，未保存文件。"))
                        "COMPLETED" -> {
                            update(current.copy(phase = DownloadPhase.Saving, hostComplete = true, progress = null))
                            val target = BrowserDownloadTarget(initial.binding.sessionId, initial.binding.rootPath)
                            var bytes = 0L
                            publishBrowserDownload(target, current.name, ::checkWorkspace, write = { staged ->
                                Files.newOutputStream(staged.toPath(), WRITE, NOFOLLOW_LINKS).use { bytes = host.copyOutput(task, snapshot, it) }
                            }, record = { file ->
                                update(current.copy(phase = DownloadPhase.Complete, file = "$DOWNLOAD_DIRECTORY/${file.name}",
                                    bytes = bytes, completedAt = System.currentTimeMillis()))
                            })
                            break
                        }
                        else -> throw unknownResult()
                    }
                }
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                lock.withLock {
                    workers.remove(initial.id)
                    registered = false
                    write(current.copy(phase = DownloadPhase.Uncertain,
                        error = if (current.taskId == null) "简应用响应超时，未收到任务编号。请到简应用核对，请勿重复提交。"
                        else "简应用响应超时，可按原任务编号重新核对。", progress = null,
                        checkedAt = System.currentTimeMillis()))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val phase = (failure as? DownloadState)?.phase ?: if (current.builtIn || current.hostComplete) DownloadPhase.Failed else DownloadPhase.Uncertain
                try {
                    lock.withLock {
                        workers.remove(initial.id)
                        registered = false
                        write(current.copy(phase = phase, error = if (current.builtIn && failure !is BrowserFailure)
                            "下载中断，请检查网络和剩余存储空间后重试。" else failure.message?.take(240) ?: "无法确认下载结果，请检查多应用联通。",
                            progress = null, checkedAt = System.currentTimeMillis()))
                    }
                } catch (saveFailure: Exception) {
                    Log.w(TAG, "Could not persist download status", saveFailure)
                }
            } finally {
                if (registered) lock.withLock { workers.remove(initial.id) }
            }
        }
    }

    internal fun taskSnapshot(reply: JSONObject, admitted: Boolean = false): JSONObject {
        when (reply.optString("code")) {
            "TASK_NOT_FOUND" -> throw DownloadState(DownloadPhase.Uncertain,
                "简应用未找到原任务（${reply.optString("code")}）。请检查是否更换应用或清除过数据，再按原编号核对。")
            "AUTHORIZATION_REQUIRED" -> throw DownloadState(DownloadPhase.AuthorizationRequired, detail(reply, "请在简应用授权公开附件下载。"))
            "LINK_DISABLED" -> throw DownloadState(DownloadPhase.Uncertain, "简应用中的多应用联通已关闭。请开启后核对原任务。")
            "BUSY", "INTERRUPTED", "INTERNAL_ERROR" -> throw DownloadState(DownloadPhase.Uncertain,
                detail(reply, "简应用暂时无法确认任务状态，请稍后核对原任务。"))
            "REQUEST_CONFLICT" -> throw DownloadState(DownloadPhase.Uncertain, "请求编号已用于其他内容，请在简应用核对原任务（REQUEST_CONFLICT）。")
            "INVALID_INPUT", "INVALID_REQUEST", "CAPABILITY_UNAVAILABLE", "MODULE_NOT_INSTALLED", "DENIED", "UNAUTHORIZED" ->
                throw DownloadState(if (admitted) DownloadPhase.Uncertain else DownloadPhase.Failed,
                    detail(reply, "简应用拒绝了下载请求，请核对权限和配套版本。"))
            "OK" -> return reply.optJSONObject("task")?.takeIf { it.optString("capabilityId") == "download.public.attachment" }
                ?: throw unknownResult()
            else -> throw DownloadState(DownloadPhase.Uncertain, detail(reply, "下载回执缺失或不匹配，请在简应用核对原任务，切勿重复提交。"))
        }
    }

    private fun detail(reply: JSONObject, fallback: String): String {
        val code = reply.optString("code").takeIf { it.matches(Regex("[A-Z_]{1,64}")) }
        return reply.optString("message").trim().take(180).ifBlank { fallback } + (code?.let { "（$it）" } ?: "")
    }
    private fun validId(id: String) = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
    private fun unknownResult() = DownloadState(DownloadPhase.Uncertain, "下载回执缺失或不匹配，请在简应用核对原任务，切勿重复提交。")
    internal class DownloadState(val phase: DownloadPhase, message: String) : Exception(message)

    private companion object { const val TAG = "BackgroundDownloads" }
}
