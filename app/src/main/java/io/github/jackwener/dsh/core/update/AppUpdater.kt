package io.github.jackwener.dsh.core.update

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.platform.AppVisibility
import io.github.jackwener.dsh.core.platform.Notifications
import io.github.jackwener.dsh.core.provider.appUserAgent
import io.github.jackwener.dsh.core.session.SessionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Where the app's own update stands (the prompt dialog and 设置 → 关于 draw it). */
sealed interface UpdateState {
    /** No newer release known. */
    data object None : UpdateState
    /** Open immediately with cached or bundled notes, then refresh in place. */
    data class History(val m: UpdateManifest?) : UpdateState
    /** [signerOk] false: the release is signed by another key than this install (a self-built / debug build): manual download only. */
    data class Available(val m: UpdateManifest, val signerOk: Boolean) : UpdateState
    data class Downloading(val m: UpdateManifest, val done: Long, val total: Long,
                           val source: String? = null, val retry: Boolean = false) : UpdateState {
        val percent get() = if (total > 0) (done.coerceIn(0, total) * 100 / total).toInt() else null
    }
    data class Verifying(val m: UpdateManifest) : UpdateState
    /** Downloaded and verified; [cancelled]: the system install dialog was dismissed once. */
    data class Ready(val m: UpdateManifest, val file: File, val cancelled: Boolean = false) : UpdateState
    /** Sent to 安装未知应用; the install resumes by itself when the user comes back with it allowed. */
    data class AwaitingUnknownSources(val m: UpdateManifest, val file: File) : UpdateState
    data class Installing(val m: UpdateManifest) : UpdateState
    data class Failed(val m: UpdateManifest, val failure: UpdateFailure) : UpdateState

    val manifest: UpdateManifest? get() = when (this) {
        None -> null
        is Available -> m; is History -> m; is Downloading -> m; is Verifying -> m; is Ready -> m
        is AwaitingUnknownSources -> m; is Installing -> m; is Failed -> m
    }
}

sealed interface UpdateFailure {
    data class Network(val detail: String) : UpdateFailure
    data class NoSpace(val needed: Long) : UpdateFailure
    data class InvalidPackage(val failure: LocalUpdateFailure) : UpdateFailure
    data object UnknownSourcesDenied : UpdateFailure
    data class Install(val status: Int, val message: String?) : UpdateFailure
}

/** The outcome of the last check (设置 → 关于 shows it with its time). */
sealed interface CheckResult {
    data object UpToDate : CheckResult
    data class Found(val versionName: String) : CheckResult
    data class Unsupported(val versionName: String, val minSdk: Int) : CheckResult
    data class Skipped(val versionName: String) : CheckResult
    data class Failed(val detail: String) : CheckResult
}

data class LastCheck(val at: Long, val result: CheckResult)

/**
 * The in-app updater for this sideloaded app (GitHub Releases, not Play), after F-Droid / NewPipe
 * / Obtainium: [UpdateManifest] from the project's latest GitHub Release, a foreground
 * check and a prompt with 更新 / 稍后 / 跳过此版本, a resumable download
 * ([ApkDownloader]) verified by SHA-256 and by package, versionCode and signer against the
 * installed app ([ApkCheck]), then a [PackageInstaller] session.
 * A successful install replaces (kills) this process; the next start cleans the download up.
 */
@Singleton
class AppUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val sessions: dagger.Lazy<SessionStore>,
) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.None)
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()
    private val _lastCheck = MutableStateFlow<LastCheck?>(null)
    val lastCheck: StateFlow<LastCheck?> = _lastCheck.asStateFlow()
    /** The prompt dialog is up (found by a check, or a download finished); 稍后 / closing hides it. */
    private val _prompt = MutableStateFlow(false)
    val prompt: StateFlow<Boolean> = _prompt.asStateFlow()
    private val _localState = MutableStateFlow<LocalUpdateState>(LocalUpdateState.Idle)
    val localState: StateFlow<LocalUpdateState> = _localState.asStateFlow()
    private val _localPrompt = MutableStateFlow(false)
    val localPrompt: StateFlow<Boolean> = _localPrompt.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** Blocking HTTP runs here, awaited from [scope]: a cancelled race returns at once instead of waiting out socket timeouts. */
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences("app_update", Context.MODE_PRIVATE)
    private val net by lazy { HttpUpdateNet(appUserAgent(BuildConfig.VERSION_NAME)) }
    private val downloader by lazy { ApkDownloader(HttpUpdateNet(appUserAgent(BuildConfig.VERSION_NAME),
        connectMs = 8_000, readMs = 20_000, releaseOnly = true), retries = 2) }
    private val dir get() = File(context.cacheDir, "update")
    private val localFile get() = File(context.cacheDir, "selected-update.apk")
    internal val localApkSize get() = localFile.length()
    private var download: Job? = null
    private var host = WeakReference<Activity>(null)
    private var started = false

    val installedVersionCode: Long get() = BuildConfig.VERSION_CODE.toLong()
    val localOnly: Boolean get() = BuildConfig.DEBUG || BuildConfig.BETA_RELAY_URL.isNotBlank() ||
        BuildConfig.APP_ABI != UpdateManifest.ARM64 || context.packageName != UpdateManifest.SUGARDOT_PACKAGE

    /** Restores a known update and watches foreground entries. */
    fun start() {
        if (started) return
        started = true
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = onStatus(i)
        }, IntentFilter(ACTION_LOCAL_STATUS).apply { if (!localOnly) addAction(ACTION_STATUS) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        // A staged file belongs to the process that verified it. Clear it after a restart/update.
        localFile.delete()
        if (localOnly) return
        _lastCheck.value = readLastCheck()
        restore()
        scope.launch {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) { resumeAfterSettings(); autoCheck() }
            })
        }
    }

    /** A found update from an earlier run (no network needed to show it again); stale ones and their files go. */
    private fun restore() {
        val m = prefs.getString(KEY_MANIFEST, null)?.let { runCatching { UpdateManifest.parseGitHub(it) }.getOrNull() }
        if (m == null || m.versionCode < minimumCode() || Offer.of(m, installedVersionCode, Build.VERSION.SDK_INT, null) != Offer.Offer) {
            prefs.edit().remove(KEY_MANIFEST).apply()
            scope.launch(Dispatchers.IO) { dir.deleteRecursively() }
            return
        }
        if (m.versionCode == skippedCode()) return
        val offer = UpdateState.Available(m, signerOk(m))
        _state.value = offer
        if (offer.signerOk) scope.launch(Dispatchers.IO) {
            // A process restart must not discard a finished download or install it automatically.
            val file = downloader.finalFile(dir, m.apk)
            if (file.isFile && file.length() == m.apk.size && runCatching {
                    Sha256.of(file) == m.apk.sha256 && LocalApkUpdate.verify(context, file, m.versionCode).isNotBlank()
                }.getOrDefault(false)) {
                _state.compareAndSet(offer, UpdateState.Ready(m, file))
            }
        }
    }

    private fun skippedCode(): Long? = prefs.getLong(KEY_SKIPPED, 0L).takeIf { it > 0 }

    private fun autoCheck() = scope.launch {
        val preferences = settings.current()
        if (!preferences.autoUpdateCheck && !preferences.patchUpdateReminder) return@launch
        check(manual = false)
    }

    /** 检查更新 (manual): also offers a version skipped before. */
    fun checkNow() { if (!localOnly) scope.launch { check(manual = true) } }

    fun showHistory() {
        if (_state.value != UpdateState.None) return showPrompt()
        val cached = prefs.getString(KEY_HISTORY, null)?.let { runCatching { UpdateManifest.parseGitHub(it) }.getOrNull() }
        val history = UpdateState.History(cached?.takeIf { it.versionCode == installedVersionCode })
        _state.value = history
        _prompt.value = true
        if (!localOnly) scope.launch { check(manual = true, history = history) }
    }

    private fun minimumCode() = maxOf(installedVersionCode, prefs.getLong(KEY_HIGHEST_CODE, 0L), skippedCode() ?: 0L,
        _state.value.manifest?.takeIf(::signerOk)?.versionCode ?: 0L)

    private suspend fun latestManifest(): UpdateManifest {
        val manifest = fetchAppManifest(minimumCode(), indexUrl = BuildConfig.UPDATE_INDEX_URL, acceptMirror = ::signerOk, verifyIndex = { raw ->
            withContext(Dispatchers.IO) { verifyUpdateIndex(raw, updateSigningKeys(context)) }
        }) { url, accept ->
            val read = io.async { net.text(url, accept) }
            try { read.await() } finally { read.cancel() }
        }
        // A foreground check and a download confirmation can finish out of order.
        manifest.requireAtLeast(minimumCode())
        if (signerOk(manifest)) prefs.edit().putLong(KEY_HIGHEST_CODE, manifest.versionCode)
            .putString(KEY_HISTORY, manifest.raw).apply()
        Log.i(TAG, "SugarDot update ${manifest.versionName} (${manifest.versionCode})")
        return manifest
    }

    private fun recordOffer(m: UpdateManifest, manual: Boolean): Offer {
        val offer = Offer.of(m, installedVersionCode, Build.VERSION.SDK_INT, if (manual) null else skippedCode())
        record(when (offer) {
            Offer.Offer -> CheckResult.Found(m.versionName)
            Offer.NotNewer -> CheckResult.UpToDate
            Offer.Unsupported -> CheckResult.Unsupported(m.versionName, m.minSdk)
            Offer.Skipped -> CheckResult.Skipped(m.versionName)
        })
        return offer
    }

    private suspend fun check(manual: Boolean, history: UpdateState.History? = null) {
        if (_checking.value || _state.value.transferring) return
        if (!manual && (_state.value is UpdateState.Ready || _state.value is UpdateState.Failed)) return
        _checking.value = true
        try {
            val m = latestManifest()
            // A late response may populate the cache, but must not reopen a dismissed dialog.
            if (history != null && _state.value !== history) return
            val offer = recordOffer(m, manual)
            // A download / install of this version in progress stays; a newer release replaces an older offer.
            val cur = _state.value
            if (cur.transferring || cur is UpdateState.Installing || cur is UpdateState.AwaitingUnknownSources) return
            if (offer != Offer.Offer) {
                if ((manual || cur is UpdateState.History) && offer == Offer.NotNewer) {
                    _state.value = UpdateState.History(m)
                    _prompt.value = true
                    return
                }
                if (cur.manifest?.matchesOffer(m) == false) {
                    prefs.edit().remove(KEY_MANIFEST).apply()
                    _state.value = UpdateState.None
                    _prompt.value = false
                }
                return
            }
            prefs.edit().putString(KEY_MANIFEST, m.raw).apply()
            if (cur is UpdateState.History || cur.manifest?.matchesOffer(m) != true || cur is UpdateState.Available) {
                _state.value = UpdateState.Available(m, signerOk(m))
            }
            val show = if (manual) true else {
                val preferences = settings.current()
                val enabled = if (UpdatePolicy.isPatchRelease(BuildConfig.VERSION_NAME, m.versionName))
                    preferences.patchUpdateReminder else preferences.autoUpdateCheck
                enabled && UpdatePolicy.promptDue(prefs.getLong(KEY_SNOOZED, 0L), System.currentTimeMillis())
            }
            if (show && !_state.value.transferring) {
                _prompt.value = true
                if (!manual && !AppVisibility.isForeground) notifyFound(m)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Throwable) {
            Log.w(TAG, "update check failed", e)
            record(CheckResult.Failed(appCheckError(e)))
        } finally { _checking.value = false }
    }

    private fun signerOk(m: UpdateManifest) = ApkCheck.manifestSignerMatches(ApkCheck.installed(context), m.signerSha256)

    private fun notifyFound(m: UpdateManifest) = runCatching {
        Notifications.post(context, Notifications.CHANNEL_UPDATES, Notifications.ID_UPDATE,
            context.getString(R.string.upd_notif_title, m.versionName), context.getString(R.string.upd_notif_text), null,
            Notifications.openSection(context, "About"))
    }

    // ── prompt ──
    fun showPrompt() {
        if (_state.value == UpdateState.None) return
        _prompt.value = true
        context.getSystemService(android.app.NotificationManager::class.java).cancel(Notifications.ID_UPDATE)
    }
    /** 稍后: leave the update in settings and suppress the automatic prompt for a day. */
    fun later() { _prompt.value = false; prefs.edit().putLong(KEY_SNOOZED, System.currentTimeMillis()).apply() }
    /** Hides the dialog without snoozing (a download keeps going; 设置 → 关于 shows it). */
    fun hidePrompt() {
        _prompt.value = false
        // Closing history must leave the next manual check free to fetch a new manifest.
        if (_state.value is UpdateState.History) _state.value = UpdateState.None
    }
    /** 跳过此版本: never offered automatically again (检查更新 still shows it). */
    fun skip() {
        val m = (_state.value as? UpdateState.Available)?.m ?: return
        prefs.edit().putLong(KEY_SKIPPED, m.versionCode).remove(KEY_MANIFEST).apply()
        _state.value = UpdateState.None
        _prompt.value = false
        record(CheckResult.Skipped(m.versionName))
        scope.launch(Dispatchers.IO) { dir.deleteRecursively() }
    }

    // ── download ──
    /** Revalidate even on retry: a restored prompt can be several releases old. */
    private suspend fun confirmLatest(approved: UpdateManifest): Boolean {
        val fresh = try { latestManifest() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val reason = appCheckError(e)
            record(CheckResult.Failed(reason))
            _state.value = UpdateState.Failed(approved, UpdateFailure.Network(reason))
            return false
        }
        if (recordOffer(fresh, manual = true) != Offer.Offer) {
            prefs.edit().remove(KEY_MANIFEST).apply()
            _state.value = UpdateState.None
            _prompt.value = false
            return false
        }
        if (fresh.matchesOffer(approved)) return true
        prefs.edit().putString(KEY_MANIFEST, fresh.raw).apply()
        _state.value = UpdateState.Available(fresh, signerOk(fresh))
        // A changed offer always needs fresh consent. Keep a minimized download minimized.
        return false
    }

    fun startDownload() {
        val cur = _state.value
        val m = cur.manifest ?: return
        if (cur !is UpdateState.Available && cur !is UpdateState.Failed) return
        if (localOnly || !signerOk(m) || download?.isCompleted == false) return
        _state.value = UpdateState.Downloading(m, 0, m.apk.size)
        // Start while this tap still gives us foreground-service launch eligibility.
        UpdateDownloadService.start(context)
        download = scope.launch {
            try {
                if (!confirmLatest(m)) return@launch
                val part = withContext(Dispatchers.IO) {
                    downloader.partFile(dir, m.releaseApk()).length().takeIf { it in 0..m.apk.size } ?: 0L
                }
                _state.value = UpdateState.Downloading(m, part, m.apk.size)
                val needed = m.apk.size + (m.apk.size - part).coerceAtLeast(0) + SPACE_MARGIN
                if (withContext(Dispatchers.IO) { freeBytes() } < needed) { _state.value = UpdateState.Failed(m, UpdateFailure.NoSpace(needed)); return@launch }
                val file = withContext(Dispatchers.IO) {
                    var shownAt = 0L
                    var firstBuffer = true
                    downloader.download(m.releaseApk(), dir, onProgress = { done, total ->
                        val now = android.os.SystemClock.elapsedRealtime()
                        val current = _state.value as? UpdateState.Downloading
                        if (current?.m === m && (firstBuffer || done <= current.done || done == total || now - shownAt >= 200)) {
                            shownAt = now
                            if (done > current.done) firstBuffer = false
                            _state.compareAndSet(current, current.copy(done = done, total = total))
                        }
                    }, onAttempt = { url, attempt ->
                        firstBuffer = true
                        val current = _state.value as? UpdateState.Downloading
                        val name = if (url.startsWith(ATOM_ASSETS)) "AtomGit" else "GitHub"
                        if (current?.m === m) _state.compareAndSet(current, current.copy(source = name, retry = attempt > 0))
                    })
                }
                _state.value = UpdateState.Verifying(m)
                try {
                    withContext(Dispatchers.IO) { LocalApkUpdate.verify(context, file, m.versionCode) }
                } catch (e: LocalApkUpdate.Rejected) {
                    Log.w(TAG, "downloaded APK refused: ${e.failure}")
                    withContext(Dispatchers.IO) { file.delete() }
                    _state.value = UpdateState.Failed(m, UpdateFailure.InvalidPackage(e.failure))
                    return@launch
                }
                _state.value = UpdateState.Ready(m, file)
            } catch (e: CancellationException) {
                // 取消 goes back to the offer; skip() / a newer release have set their own state already.
                if (_state.value.let { it is UpdateState.Downloading || it is UpdateState.Verifying }) _state.value = UpdateState.Available(m, true)
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "update download failed", e)
                val detail = if (e is AllSourcesFailed && e.failures.any { it.second is DigestMismatch })
                    context.getString(R.string.upd_bad_digest) else appCheckError(e)
                _state.value = UpdateState.Failed(m, UpdateFailure.Network(detail))
            } finally {
                if (!_prompt.value || !AppVisibility.isForeground) notifyTransferResult(_state.value)
            }
        }
    }

    /** Space a download may use: free space plus cache the system would clear for it. */
    private fun freeBytes(): Long {
        dir.mkdirs()
        return runCatching {
            val sm = context.getSystemService(android.os.storage.StorageManager::class.java)
            sm.getAllocatableBytes(sm.getUuidForPath(dir))
        }.getOrElse { dir.usableSpace }
    }

    /** 取消: stops the transfer; the part stays, so 更新 later resumes it. */
    fun cancelDownload() { if (_state.value is UpdateState.Downloading) download?.cancel() }

    internal fun transferTimeout() {
        val cur = _state.value
        if (!cur.transferring) return
        _state.value = UpdateState.Failed(requireNotNull(cur.manifest), UpdateFailure.Network(context.getString(R.string.upd_interrupted)))
        download?.cancel()
    }

    private fun notifyTransferResult(result: UpdateState) {
        val title = when (result) {
            is UpdateState.Ready -> context.getString(R.string.upd_ready_title, result.m.versionName)
            is UpdateState.Failed -> context.getString(R.string.upd_failed_title)
            else -> return
        }
        runCatching {
            Notifications.post(context, Notifications.CHANNEL_UPDATES, Notifications.ID_UPDATE, title,
                context.getString(if (result is UpdateState.Ready) R.string.upd_open_install else R.string.upd_open_retry),
                null, UpdateDownloadService.open(context))
        }
    }

    // ── local update ──
    fun selectLocalApk(uri: Uri) {
        if (_localState.value is LocalUpdateState.Reading ||
            _localState.value is LocalUpdateState.AwaitingPermission || _localState.value is LocalUpdateState.Installing) return
        _localState.value = LocalUpdateState.Reading
        _localPrompt.value = true
        scope.launch {
            _localState.value = withContext(Dispatchers.IO) {
                try {
                    localFile.delete()
                    // Keep room for the system installer's second copy of the APK.
                    val budget = (context.cacheDir.usableSpace - SPACE_MARGIN) / 2
                    LocalApkUpdate.stage(context, uri, localFile, budget)
                } catch (e: Exception) {
                    localFile.delete()
                    if (e is CancellationException) throw e
                    LocalUpdateState.Failed((e as? LocalApkUpdate.Rejected)?.failure ?: LocalUpdateFailure.Read)
                }
            }
        }
    }

    fun showLocalPrompt() { _localPrompt.value = true }
    fun hideLocalPrompt() { _localPrompt.value = false }

    fun discardLocalApk() {
        if (_localState.value !is LocalUpdateState.Ready && _localState.value !is LocalUpdateState.Failed) return
        localFile.delete()
        _localState.value = LocalUpdateState.Idle
        hideLocalPrompt()
    }

    fun installLocal(activity: Activity, requestPermission: (Intent) -> Unit) {
        val cur = _localState.value as? LocalUpdateState.Ready ?: return
        if (_state.value is UpdateState.Installing || _state.value is UpdateState.AwaitingUnknownSources) return
        host = WeakReference(activity)
        if (agentBusy()) return
        if (context.packageManager.canRequestPackageInstalls()) return commitLocal(cur.versionName)
        _localState.value = LocalUpdateState.AwaitingPermission(cur.versionName)
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        if (runCatching { requestPermission(intent) }.isFailure) {
            failLocalInstall(LocalUpdateFailure.Install(PackageInstaller.STATUS_FAILURE_BLOCKED, null))
        }
    }

    fun onLocalPermissionReturn(activity: Activity?) {
        val awaiting = _localState.value as? LocalUpdateState.AwaitingPermission ?: return
        if (activity != null) host = WeakReference(activity)
        when {
            !context.packageManager.canRequestPackageInstalls() -> failLocalInstall(LocalUpdateFailure.UnknownSourcesDenied)
            agentBusy() -> {
                _localState.value = LocalUpdateState.Ready(awaiting.versionName)
                _localPrompt.value = true
            }
            else -> commitLocal(awaiting.versionName)
        }
    }

    private fun commitLocal(versionName: String) {
        val attempt = UUID.randomUUID().toString()
        _localState.value = LocalUpdateState.Installing(versionName, attempt)
        _localPrompt.value = true
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { writeAndCommit(localFile, localAttempt = attempt) } }
                .onFailure {
                    Log.w(TAG, "local install session failed", it)
                    failLocalInstall(LocalUpdateFailure.Install(PackageInstaller.STATUS_FAILURE, it.message))
                }
        }
    }

    private fun failLocalInstall(failure: LocalUpdateFailure) {
        localFile.delete()
        _localState.value = LocalUpdateState.Failed(failure)
        _localPrompt.value = true
    }

    // ── install ──
    /** A conversation or automation run is in progress (installing ends it: the process is replaced). */
    fun agentBusy(): Boolean = runCatching { sessions.get().hasRunning() }.getOrDefault(true)

    /** 安装: asks for 安装未知应用 first when needed. [stopRuns]: the user confirmed ending the running task. */
    fun install(activity: Activity, stopRuns: Boolean) {
        val cur = _state.value as? UpdateState.Ready ?: return
        if (_localState.value is LocalUpdateState.Installing || _localState.value is LocalUpdateState.AwaitingPermission) return
        host = WeakReference(activity)
        if (!context.packageManager.canRequestPackageInstalls()) {
            prefs.edit().putLong(KEY_AWAITING, System.currentTimeMillis()).apply()
            _state.value = UpdateState.AwaitingUnknownSources(cur.m, cur.file)
            val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            if (runCatching { activity.startActivity(settings) }.isFailure) {
                prefs.edit().remove(KEY_AWAITING).apply()
                _state.value = UpdateState.Failed(cur.m, UpdateFailure.Install(PackageInstaller.STATUS_FAILURE_BLOCKED, null))
            }
            return
        }
        startSession(cur.m, cur.file, stopRuns)
    }

    private fun resumeAfterSettings() {
        val since = prefs.getLong(KEY_AWAITING, 0L)
        if (since == 0L) return
        prefs.edit().remove(KEY_AWAITING).apply()
        val cur = _state.value as? UpdateState.AwaitingUnknownSources ?: return
        when {
            System.currentTimeMillis() - since > RESUME_WINDOW_MS || agentBusy() -> _state.value = UpdateState.Ready(cur.m, cur.file)
            context.packageManager.canRequestPackageInstalls() -> startSession(cur.m, cur.file)
            else -> _state.value = UpdateState.Failed(cur.m, UpdateFailure.UnknownSourcesDenied)
        }
    }

    private fun startSession(m: UpdateManifest, file: File, stopRuns: Boolean = false) {
        _state.value = UpdateState.Installing(m)
        _prompt.value = true
        scope.launch {
            try {
                // A permission round trip invalidates the previous confirmation. Never end a
                // newly started run on return from Settings, or commit while a remote run remains.
                if (stopRuns && sessions.get().hasRunning(null)) sessions.get().restartEngine()
                if (sessions.get().hasRunning()) {
                    _state.value = UpdateState.Ready(m, file)
                    return@launch
                }
                withContext(Dispatchers.IO) { writeAndCommit(file) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (it: Exception) {
                Log.w(TAG, "install session failed", it)
                _state.value = UpdateState.Failed(m, UpdateFailure.Install(PackageInstaller.STATUS_FAILURE, it.message))
            }
        }
    }

    private fun writeAndCommit(file: File, localAttempt: String? = null) {
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(
                PackageInstaller.SessionParams.USER_ACTION_REQUIRED
            )
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                file.inputStream().use { input ->
                    session.openWrite("base.apk", 0, file.length()).use { out -> input.copyTo(out, 1 shl 16); session.fsync(out) }
                }
                val action = if (localAttempt != null) ACTION_LOCAL_STATUS else ACTION_STATUS
                val status = Intent(action).setPackage(context.packageName)
                if (localAttempt != null) status.putExtra(EXTRA_UPDATE_ATTEMPT, localAttempt)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(context, id, status, flags).intentSender)
            }
        } catch (t: Throwable) {
            runCatching { installer.abandonSession(id) }
            throw t
        }
    }

    private fun onStatus(i: Intent) {
        val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        Log.i(TAG, "install status $status ${message.orEmpty()}")
        if (i.action == ACTION_LOCAL_STATUS) {
            val installing = _localState.value as? LocalUpdateState.Installing ?: return
            if (installing.attempt != i.getStringExtra(EXTRA_UPDATE_ATTEMPT)) return
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> if (!launchSystemConfirm(i)) {
                    failLocalInstall(LocalUpdateFailure.Install(status, message))
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    localFile.delete()
                    _localState.value = LocalUpdateState.Idle
                    hideLocalPrompt()
                }
                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    _localState.value = LocalUpdateState.Ready(installing.versionName, cancelled = true)
                    _localPrompt.value = true
                }
                else -> failLocalInstall(LocalUpdateFailure.Install(status, message))
            }
            return
        }
        val m = _state.value.manifest ?: return
            val file = downloader.finalFile(dir, m.releaseApk())
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> if (!launchSystemConfirm(i)) {
                _state.value = UpdateState.Failed(m, UpdateFailure.Install(status, message))
            }
            // Usually never seen: the update replaces this process first.
            PackageInstaller.STATUS_SUCCESS -> _state.value = UpdateState.None
            PackageInstaller.STATUS_FAILURE_ABORTED -> _state.value = UpdateState.Ready(m, file, cancelled = true)
            else -> {
                if (status == PackageInstaller.STATUS_FAILURE_INVALID || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) file.delete()
                _state.value = UpdateState.Failed(m, UpdateFailure.Install(status, message))
            }
        }
    }

    private fun launchSystemConfirm(status: Intent): Boolean {
        val confirm = IntentCompat.getParcelableExtra(status, Intent.EXTRA_INTENT, Intent::class.java) ?: return false
        val activity = host.get()?.takeUnless { it.isFinishing || it.isDestroyed }
        return runCatching {
            if (activity != null) activity.startActivity(confirm)
            else context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }

    // ── last check ──
    private fun record(r: CheckResult) {
        val lc = LastCheck(System.currentTimeMillis(), r)
        _lastCheck.value = lc
        val (kind, a, b) = when (r) {
            CheckResult.UpToDate -> Triple("uptodate", "", "")
            is CheckResult.Found -> Triple("found", r.versionName, "")
            is CheckResult.Unsupported -> Triple("unsupported", r.versionName, r.minSdk.toString())
            is CheckResult.Skipped -> Triple("skipped", r.versionName, "")
            is CheckResult.Failed -> Triple("failed", r.detail.take(300), "")
        }
        prefs.edit().putLong(KEY_LAST_AT, lc.at).putString(KEY_LAST_KIND, kind).putString(KEY_LAST_A, a).putString(KEY_LAST_B, b).apply()
    }

    private fun readLastCheck(): LastCheck? {
        val at = prefs.getLong(KEY_LAST_AT, 0L).takeIf { it > 0 } ?: return null
        val a = prefs.getString(KEY_LAST_A, "").orEmpty()
        val b = prefs.getString(KEY_LAST_B, "").orEmpty()
        val r = when (prefs.getString(KEY_LAST_KIND, null)) {
            "uptodate" -> CheckResult.UpToDate
            "found" -> CheckResult.Found(a)
            "unsupported" -> CheckResult.Unsupported(a, b.toIntOrNull() ?: 0)
            "skipped" -> CheckResult.Skipped(a)
            "failed" -> CheckResult.Failed(a)
            else -> return null
        }
        return LastCheck(at, r)
    }

    companion object {
        private const val TAG = "AppUpdater"
        private const val ACTION_STATUS = "io.github.jackwener.dsh.APP_UPDATE_STATUS"
        private const val ACTION_LOCAL_STATUS = "io.github.jackwener.dsh.LOCAL_UPDATE_STATUS"
        private const val EXTRA_UPDATE_ATTEMPT = "local_update_attempt"
        private const val KEY_MANIFEST = "manifest"
        private const val KEY_HISTORY = "release_notes"
        private const val KEY_HIGHEST_CODE = "highest_official_version_code"
        private const val KEY_SKIPPED = "skipped_version_code"
        private const val KEY_SNOOZED = "snoozed_at"
        private const val KEY_AWAITING = "awaiting_unknown_sources"
        private const val KEY_LAST_AT = "last_check_at"
        private const val KEY_LAST_KIND = "last_check_kind"
        private const val KEY_LAST_A = "last_check_a"
        private const val KEY_LAST_B = "last_check_b"
        private const val RESUME_WINDOW_MS = 10 * 60_000L
        /** Free space kept beyond the APK (the session copies it once more while installing). */
        private const val SPACE_MARGIN = 50_000_000L
    }
}

/** Classifies the release and applies the user's reminder snooze. */
object UpdatePolicy {
    const val DAY_MS = 24 * 3600_000L
    private val version = Regex("""[vV]?(\d+)\.(\d+)(?:\.(\d+))?(?:[+-].*)?""")

    fun isPatchRelease(installed: String, offered: String): Boolean {
        val before = version.matchEntire(installed)?.groupValues ?: return false
        val after = version.matchEntire(offered)?.groupValues ?: return false
        return before[1] == after[1] && before[2] == after[2] &&
            (after[3].toIntOrNull() ?: 0) > (before[3].toIntOrNull() ?: 0)
    }

    /** 稍后 hides the prompt for a day; the update stays in 设置 → 关于. */
    fun promptDue(snoozedAt: Long, now: Long): Boolean = snoozedAt <= 0 || now - snoozedAt >= DAY_MS || now < snoozedAt
}
