package io.github.jackwener.dsh.core.ecosystem

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONObject

@Serializable
internal enum class DownloadPhase { Queued, Downloading, Saving, Complete, Failed, AuthorizationRequired, Uncertain }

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
) {
    val pending get() = phase in setOf(DownloadPhase.Queued, DownloadPhase.Downloading, DownloadPhase.Saving)

    fun receipt() = JSONObject().put("downloadId", id).put("source", "jian_app").put("status", phase.name.lowercase())
        .put("path", file).put("bytes", bytes).put("message", error)
        .apply {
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
                    rows.value.filter { it.pending }.forEach(::start)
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

    internal suspend fun waitForReceipt(sessionId: String, id: String, current: JSONObject): JSONObject {
        return withTimeoutOrNull(15_000L) {
            tasks.first { list -> list.none { it.id == id && it.binding.sessionId == sessionId && it.pending } }
            prior(sessionId, id)
        } ?: prior(sessionId, id) ?: current
    }

    internal suspend fun enqueue(offer: BrowserAttachmentOffer, turnKey: String): JSONObject? = withContext(Dispatchers.IO) {
        if (!host.supportsBackgroundDownload()) return@withContext null
        lock.withLock {
            load()
            val task = rows.value.firstOrNull { it.id == offer.id } ?: BackgroundDownload(
                offer.id, offer.id, offer.binding, turnKey, offer.url.toString(), offer.name,
            ).also { write(it) }
            if (task.pending) start(task)
            task.receipt()
        }
    }

    internal suspend fun retry(id: String) {
        if (!manualRetries.add(id)) return
        try {
            val original = rows.value.firstOrNull { it.id == id } ?: return
            if (original.phase !in setOf(DownloadPhase.AuthorizationRequired, DownloadPhase.Failed, DownloadPhase.Uncertain)) return
            if (original.phase == DownloadPhase.AuthorizationRequired) {
                // A single host permission covers this capability. Never open two prompts at once.
                if (!authorization.tryLock()) return
                try {
                    val authorized = try { host.authorizeBackground() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { false }
                    if (!authorized) return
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
                        phase = DownloadPhase.Queued, error = null, progress = null,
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

    private fun start(initial: BackgroundDownload) {
        if (!workers.add(initial.id)) return
        scope.launch {
            var current = initial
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
                val task = current.taskId ?: run {
                    if (!host.supportsBackgroundDownload()) throw DownloadState(DownloadPhase.Uncertain, "Jian Downloader is unavailable.")
                    val reply = host.enqueueBackground(current.requestId, current.url, current.name)
                    val snapshot = taskSnapshot(reply)
                    val id = snapshot.optString("taskId")
                    if (!validId(id) || snapshot.optString("requestId") != current.requestId) throw unknownResult()
                    update(current.copy(taskId = id))
                    id
                }
                while (true) {
                    val snapshot = taskSnapshot(host.backgroundStatus(task), admitted = true)
                    if (snapshot.optString("taskId") != task || snapshot.optString("requestId") != current.requestId) {
                        throw unknownResult()
                    }
                    when (snapshot.optString("state")) {
                        "ACCEPTED", "QUEUED", "PAUSED", "RUNNING" -> {
                            val step = if (snapshot.optString("state") == "RUNNING") DownloadPhase.Downloading else DownloadPhase.Queued
                            update(current.copy(phase = step, progress = snapshot.optInt("progress", -1).takeIf { it in 0..100 }))
                            delay(1_500)
                        }
                        "FAILED", "CANCELLED" -> throw DownloadState(DownloadPhase.Failed, detail(snapshot, "The download ended without a file."))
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
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val phase = (failure as? DownloadState)?.phase ?: if (current.hostComplete) DownloadPhase.Failed else DownloadPhase.Uncertain
                try {
                    update(current.copy(phase = phase, error = failure.message?.take(240) ?: "Unable to confirm the download.", progress = null))
                } catch (saveFailure: Exception) {
                    Log.w(TAG, "Could not persist download status", saveFailure)
                }
            } finally {
                lock.withLock { workers.remove(initial.id) }
            }
        }
    }

    private fun taskSnapshot(reply: JSONObject, admitted: Boolean = false): JSONObject {
        when (reply.optString("code")) {
            "AUTHORIZATION_REQUIRED" -> throw DownloadState(DownloadPhase.AuthorizationRequired, detail(reply, "Authorize downloads in Jian App."))
            "INVALID_INPUT", "INVALID_REQUEST", "CAPABILITY_UNAVAILABLE", "MODULE_NOT_INSTALLED", "DENIED", "UNAUTHORIZED" ->
                throw DownloadState(if (admitted) DownloadPhase.Uncertain else DownloadPhase.Failed,
                    detail(reply, "Jian Downloader refused the request."))
            "OK" -> return reply.optJSONObject("task")?.takeIf { it.optString("capabilityId") == "download.public.attachment" }
                ?: throw unknownResult()
            else -> throw DownloadState(DownloadPhase.Uncertain, detail(reply, "Unable to confirm the download. Check using the original request."))
        }
    }

    private fun detail(reply: JSONObject, fallback: String) = reply.optString("message").trim().take(220).ifBlank { fallback }
    private fun validId(id: String) = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
    private fun unknownResult() = DownloadState(DownloadPhase.Uncertain, "Unable to confirm the download. Check using the original request.")
    private class DownloadState(val phase: DownloadPhase, message: String) : Exception(message)

    private companion object { const val TAG = "BackgroundDownloads" }
}
