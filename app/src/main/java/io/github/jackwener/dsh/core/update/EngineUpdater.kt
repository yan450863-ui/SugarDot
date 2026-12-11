package io.github.jackwener.dsh.core.update

import android.content.Context
import android.os.StatFs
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
enum class EngineUpdateError { Network, Package, Space, Start }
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

    init {
        job = scope.launch {
            var failure = EngineUpdateError.Package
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

    fun checkNow() {
        if (job?.isCompleted == false) return
        job = scope.launch {
            manifest = null
            mutable.value = EngineUpdateStatus(EngineUpdatePhase.Checking)
            var failure = EngineUpdateError.Network
            try {
                val raw = withContext(Dispatchers.IO) {
                    try { net.text(EngineUpdateManifest.source(EngineUpdates(context).host.abi)) }
                    catch (e: IOException) { if (e.message == "HTTP 404") null else throw e }
                }
                failure = EngineUpdateError.Package
                val found = withContext(Dispatchers.IO) {
                    val runtime = EngineUpdates(context)
                    val m = raw?.let(runtime::verify)
                    val active = runtime.selected()
                    when {
                        m == null -> null
                        !m.fits(runtime.host) -> m
                        m.newerThan(active?.revision ?: 0, active?.artifact?.sha256 ?: runtime.host.bundledSha) -> m
                        else -> null
                    }
                }
                manifest = found
                val phase = when {
                    found == null -> EngineUpdatePhase.UpToDate
                    !withContext(Dispatchers.IO) { found.fits(EngineUpdates(context).host) } -> EngineUpdatePhase.Incompatible
                    else -> EngineUpdatePhase.Available
                }
                mutable.value = EngineUpdateStatus(phase, found?.version.orEmpty(), found?.notes.orEmpty())
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { fail(failure) }
        }
    }

    fun download() {
        if (job?.isCompleted == false) return
        val m = manifest ?: return
        job = scope.launch {
            var failure = EngineUpdateError.Package
            try {
                val runtime = withContext(Dispatchers.IO) { EngineUpdates(context) }
                require(m.fits(runtime.host))
                val active = withContext(Dispatchers.IO) { runtime.selected() }
                if (!m.newerThan(active?.revision ?: 0, active?.artifact?.sha256 ?: runtime.host.bundledSha)) {
                    withContext(Dispatchers.IO) { refreshVersion() }
                    mutable.value = EngineUpdateStatus(EngineUpdatePhase.UpToDate)
                    return@launch
                }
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
