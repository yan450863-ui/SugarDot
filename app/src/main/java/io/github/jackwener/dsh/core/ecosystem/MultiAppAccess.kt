package io.github.jackwener.dsh.core.ecosystem

import android.content.Context
import android.content.pm.PackageManager
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.browser.BrowserFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

data class ConnectedApp(val name: String, val packageName: String, val version: String?, val trusted: Boolean,
    val stopped: Boolean = false, val installedAt: Long = 0L, val updatedAt: Long = 0L) {
    internal fun sameInstallation(other: ConnectedApp) = copy(stopped = other.stopped) == other
}

internal sealed interface PeerStatus {
    data class Available(val reply: Bundle) : PeerStatus
    data object Unsupported : PeerStatus
    data object Unreachable : PeerStatus
    data object ProviderUnavailable : PeerStatus
    data object PermissionDenied : PeerStatus
}

// The provider resolved to the trusted package. A missing client can mean the OS blocked startup.
@Suppress("DEPRECATION")
internal fun parsePeerStatus(bundle: Bundle?, packageName: String): PeerStatus = when {
    bundle == null -> PeerStatus.ProviderUnavailable
    bundle.get("schemaVersion") != 1 || bundle.getString("packageName") != packageName ||
        bundle.get("enabled") !is Boolean || bundle.getString("versionName").isNullOrBlank() -> PeerStatus.Unsupported
    else -> PeerStatus.Available(bundle)
}

@Singleton
class MultiAppAccess @Inject constructor(@ApplicationContext private val context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val mutableEnabled = MutableStateFlow(preferences.getBoolean("enabled", false))
    val enabled = mutableEnabled.asStateFlow()
    private val mutableModelSharing = MutableStateFlow(preferences.getBoolean("model-sharing", false))
    val modelSharing = mutableModelSharing.asStateFlow()
    private val peerWorker = java.util.concurrent.ThreadPoolExecutor(0, 2, 15, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue(), java.util.concurrent.ThreadFactory { action -> Thread(action, "multi-app-status").apply { isDaemon = true } })

    suspend fun peerStatus(packageName: String): Bundle? = (probe(packageName) as? PeerStatus.Available)?.reply

    internal suspend fun probe(packageName: String): PeerStatus {
        if (!enabled.value || !apps().any { it.packageName == packageName && it.trusted }) return PeerStatus.PermissionDenied
        val authority = "$packageName.multiapp"
        val provider = context.packageManager.resolveContentProvider(authority, 0) ?: return PeerStatus.Unsupported
        if (provider.packageName != packageName) return PeerStatus.PermissionDenied
        val reply = withTimeoutOrNull(1_500L) {
            suspendCancellableCoroutine<PeerStatus> { continuation ->
                try {
                    peerWorker.execute {
                        val status = try {
                            val bundle = context.contentResolver.call(Uri.parse("content://$authority"), "status", null, null)
                            parsePeerStatus(bundle, packageName)
                        } catch (_: SecurityException) { PeerStatus.PermissionDenied }
                        catch (_: IllegalArgumentException) { PeerStatus.ProviderUnavailable }
                        catch (_: Exception) { PeerStatus.Unreachable }
                        if (continuation.isActive) continuation.resumeWith(Result.success(status))
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) { continuation.resumeWith(Result.success(PeerStatus.Unreachable)) }
            }
        }
        return if (enabled.value) reply ?: PeerStatus.Unreachable else PeerStatus.PermissionDenied
    }

    fun setModelSharing(value: Boolean) {
        check(preferences.edit().putBoolean("model-sharing", value).commit()) { "无法保存授权" }
        mutableModelSharing.value = value
    }

    // Display history only. Never use this record to grant a capability or skip a live check.
    private fun ConnectedApp.identity() = "$version:$installedAt:$updatedAt"
    internal fun previouslyVerified(app: ConnectedApp): Boolean = enabled.value && app.trusted &&
        app.installedAt > 0 && preferences.getString("verified:${app.packageName}", null) == app.identity()

    @Synchronized internal fun recordLink(app: ConnectedApp, verified: Boolean) {
        val key = "verified:${app.packageName}"
        val value = if (enabled.value && verified && app.trusted) app.identity() else null
        if (preferences.getString(key, null) != value) preferences.edit().putString(key, value).apply()
    }

    @Synchronized fun setEnabled(value: Boolean) {
        val edit = preferences.edit().putBoolean("enabled", value)
        if (!value) preferences.all.keys.filter { it.startsWith("verified:") }.forEach { edit.remove(it) }
        check(edit.commit()) { "无法保存联通设置" }
        mutableEnabled.value = value
    }

    fun requireEnabled() {
        if (!enabled.value) throw BrowserFailure("multi_app_disabled", "多应用联通已关闭，请在设置 → 多应用联通中开启。")
    }

    fun apps(): List<ConnectedApp> = listOf("SugarDot" to context.packageName,
        "简应用" to "cn.jianapp.offline", "简浏览器" to "cn.jianbrowser.smartcookielab").map { (name, packageName) ->
        @Suppress("DEPRECATION")
        val info = runCatching { context.packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        ConnectedApp(name, packageName, info?.versionName,
            info != null && context.packageManager.checkSignatures(context.packageName, packageName) == PackageManager.SIGNATURE_MATCH,
            (info?.applicationInfo?.flags ?: 0) and android.content.pm.ApplicationInfo.FLAG_STOPPED != 0,
            info?.firstInstallTime ?: 0L, info?.lastUpdateTime ?: 0L)
    }

    companion object { const val PREFERENCES = "multi-app-connectivity" }
}
