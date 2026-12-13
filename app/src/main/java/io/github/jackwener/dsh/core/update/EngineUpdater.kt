package io.github.jackwener.dsh.core.update

import android.content.Context
import android.os.StatFs
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.provider.appUserAgent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

enum class EngineUpdatePhase { Idle, Checking, UpToDate, Available, Downloading, Verifying, Waiting, Applying, Installed, Incompatible, Failed }
sealed interface EngineUpdateError {
    data object Network : EngineUpdateError
    data object Dns : EngineUpdateError
    data object Connect : EngineUpdateError
    data object Tls : EngineUpdateError
    data object Timeout : EngineUpdateError
    data class Http(val code: Int) : EngineUpdateError
    data object Package : EngineUpdateError
    data object Space : EngineUpdateError
    data object Start : EngineUpdateError
}
data class EngineUpdateStatus(
    val phase: EngineUpdatePhase = EngineUpdatePhase.Idle,
    val version: String = "",
    val notes: Map<String, String> = emptyMap(),
    val done: Long = 0,
    val total: Long = 0,
    val error: EngineUpdateError? = null,
)

/** Manual, independently signed Agent updates; never uses PackageInstaller or interrupts a run. */
@Singleton
class EngineUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: EngineManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(EngineUpdateStatus(EngineUpdatePhase.Checking))
    val state = mutable.asStateFlow()
    private val current = MutableStateFlow("")
    val currentVersion = current.asStateFlow()
    private var manifest: EngineUpdateManifest? = null
    private var job: Job? = null
    private val net = HttpUpdateNet(appUserAgent(BuildConfig.VERSION_NAME))
    private val indexNet = HttpUpdateNet(appUserAgent(BuildConfig.VERSION_NAME), connectMs = 4_000, readMs = 5_000)
    // DNS resolution may outlive a socket timeout. Only the bounded read runs independently.
    private val indexIo = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        job = scope.launch {
            var failure: EngineUpdateError = EngineUpdateError.Package
            try {
                val pending = withContext(Dispatchers.IO) {
                    refreshVersion()
                    EngineUpdates(context).pending()
                }
                if (pending != null) {
                    manifest = pending
                    failure = EngineUpdateError.Start
                    awaitIdle(pending)
                } else mutable.value = EngineUpdateStatus()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { fail(failure) }
        }
    }

    private suspend fun readIndex(source: EngineIndexSource): String {
        val read = indexIo.async { indexNet.text(source.url, source.accept) }
        try {
            return read.await().also { Log.i("EngineIndex", "${hostOf(source.url)} received index") }
        } catch (e: IOException) {
            val status = (e as? UpdateHttpException)?.code ?: e.javaClass.simpleName
            Log.i("EngineIndex", "${hostOf(source.url)} $status")
            throw e
        } finally { read.cancel() }
    }

    fun checkNow() = checkOffer(approved = null)

    fun download() {
        val approved = manifest ?: return
        checkOffer(approved)
    }

    /** Both initial check and download/retry read the signed index. Only the reviewed offer may run. */
    private fun checkOffer(approved: EngineUpdateManifest?) {
        if (job?.isCompleted == false) return
        job = scope.launch {
            manifest = null
            mutable.value = EngineUpdateStatus(EngineUpdatePhase.Checking)
            var failure: EngineUpdateError = EngineUpdateError.Package
            try {
                val runtime = withContext(Dispatchers.IO) { EngineUpdates(context) }
                val raw = try {
                    fetchEngineIndex(runtime.host.abi, indexUrl = BuildConfig.UPDATE_INDEX_URL, verifyIndex = { raw ->
                        withContext(Dispatchers.IO) {
                            runtime.verifyIndex(raw).also { it.app.requireAtLeast(runtime.host.code) }
                        }
                    }, request = ::readIndex)
                } catch (e: IOException) {
                    fail(engineNetworkError(e))
                    return@launch
                }
                val found = withContext(Dispatchers.IO) {
                    val m = raw?.let(runtime::verify) ?: return@withContext null
                    if (!m.fits(runtime.host)) return@withContext m
                    val active = runtime.selected()
                    m.takeIf { it.newerThan(active?.revision ?: 0, active?.artifact?.sha256 ?: runtime.host.bundledSha) }
                }
                val phase = when {
                    found == null -> EngineUpdatePhase.UpToDate
                    !found.fits(runtime.host) -> EngineUpdatePhase.Incompatible
                    else -> EngineUpdatePhase.Available
                }
                manifest = found?.takeIf { phase == EngineUpdatePhase.Available }
                if (found == null || !found.matchesApproval(approved, runtime.host)) {
                    mutable.value = EngineUpdateStatus(phase, found?.version.orEmpty(), found?.notes.orEmpty())
                    return@launch
                }
                val m = found
                failure = EngineUpdateError.Space
                withContext(Dispatchers.IO) {
                    require(StatFs(context.filesDir.path).availableBytes > m.artifact.size + 512L * 1024 * 1024)
                }
                failure = EngineUpdateError.Network
                mutable.value = EngineUpdateStatus(EngineUpdatePhase.Downloading, m.version, m.notes, total = m.artifact.size)
                val archive = withContext(Dispatchers.IO) {
                    ApkDownloader(net).download(m.artifact, runtime.store.downloads) { done, total ->
                        mutable.value = mutable.value.copy(done = done, total = total)
                    }
                }
                failure = EngineUpdateError.Package
                mutable.value = mutable.value.copy(phase = EngineUpdatePhase.Verifying)
                withContext(Dispatchers.IO) { runtime.store.prepare(m, archive) }
                failure = EngineUpdateError.Start
                awaitIdle(m)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { fail(if (e is AllSourcesFailed && e.failures.any { it.second is DigestMismatch })
                EngineUpdateError.Package else failure) }
        }
    }

    fun cancelDownload() {
        if (mutable.value.phase != EngineUpdatePhase.Downloading) return
        job?.cancel()
        mutable.value = mutable.value.copy(phase = EngineUpdatePhase.Available, done = 0)
    }

    fun retry() {
        if (job?.isCompleted == false) return
        val retryStart = mutable.value.error == EngineUpdateError.Start
        job = scope.launch {
            try {
                val pending = withContext(Dispatchers.IO) { EngineUpdates(context).pending() }
                val installed = if (retryStart) manifest else null
                if (pending != null || installed != null) awaitIdle(pending ?: installed!!) else {
                    // Clear this job first so the normal check/download path can own the operation.
                    job = null
                    if (manifest != null) download() else checkNow()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { fail(EngineUpdateError.Start) }
        }
    }

    private suspend fun awaitIdle(m: EngineUpdateManifest) {
        mutable.value = EngineUpdateStatus(EngineUpdatePhase.Waiting, m.version, m.notes)
        while (true) {
            if (engine.applyPendingEngineUpdate {
                    mutable.value = mutable.value.copy(phase = EngineUpdatePhase.Applying)
                }) break
            delay(1_000)
        }
        withContext(Dispatchers.IO) { refreshVersion() }
        mutable.value = EngineUpdateStatus(EngineUpdatePhase.Installed, m.version)
    }

    private fun refreshVersion() {
        current.value = EngineUpdates(context).selected()?.version
            ?: context.assets.open("engine-version.txt").bufferedReader().use { it.readText().trim() }
    }

    private fun fail(error: EngineUpdateError) {
        mutable.value = mutable.value.copy(phase = EngineUpdatePhase.Failed, error = error)
    }
}
