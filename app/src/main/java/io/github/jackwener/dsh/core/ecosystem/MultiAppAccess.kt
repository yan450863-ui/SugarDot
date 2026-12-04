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

data class ConnectedApp(val name: String, val packageName: String, val version: String?, val trusted: Boolean)

@Singleton
class MultiAppAccess @Inject constructor(@ApplicationContext private val context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val mutableEnabled = MutableStateFlow(preferences.getBoolean("enabled", false))
    val enabled = mutableEnabled.asStateFlow()
    private val mutableModelSharing = MutableStateFlow(preferences.getBoolean("model-sharing", false))
    val modelSharing = mutableModelSharing.asStateFlow()
    private val peerWorker = java.util.concurrent.ThreadPoolExecutor(0, 2, 15, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue(), java.util.concurrent.ThreadFactory { action -> Thread(action, "multi-app-status").apply { isDaemon = true } })

    suspend fun peerStatus(packageName: String): Bundle? {
        require(apps().any { it.packageName == packageName && it.trusted })
        val reply = withTimeoutOrNull(1_500L) {
            suspendCancellableCoroutine<Bundle?> { continuation ->
                try {
                    peerWorker.execute {
                        val status = runCatching { context.contentResolver.call(Uri.parse("content://$packageName.multiapp"), "status", null, null) }.getOrNull()
                        if (continuation.isActive) continuation.resumeWith(Result.success(status))
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) { continuation.resumeWith(Result.success(null)) }
            }
        }
        return reply?.takeIf { it.getInt("schemaVersion") == 1 && it.getString("packageName") == packageName && it.containsKey("enabled") && it.containsKey("versionName") }
    }

    fun setModelSharing(value: Boolean) {
        check(preferences.edit().putBoolean("model-sharing", value).commit()) { "无法保存授权" }
        mutableModelSharing.value = value
    }

    fun setEnabled(value: Boolean) {
        check(preferences.edit().putBoolean("enabled", value).commit()) { "无法保存联通设置" }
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
            info != null && context.packageManager.checkSignatures(context.packageName, packageName) == PackageManager.SIGNATURE_MATCH)
    }

    companion object { const val PREFERENCES = "multi-app-connectivity" }
}
