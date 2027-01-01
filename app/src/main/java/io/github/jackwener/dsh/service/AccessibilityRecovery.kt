package io.github.jackwener.dsh.service

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import io.github.jackwener.dsh.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal object AccessibilityRecovery {
    private const val PID = "connected_pid"
    private const val SERVICES = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    private fun prefs(c: Context) = c.getSharedPreferences("accessibility_recovery", Context.MODE_PRIVATE)
    fun granted(c: Context) = c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
    fun enabled(c: Context) = prefs(c).getInt(PID, 0) != 0

    fun setEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putInt(PID, if (enabled) Process.myPid() else 0).apply()
    }

    fun connected(c: Context) {
        if (enabled(c)) setEnabled(c, granted(c))
    }

    fun disconnected(c: Context) {
        // A normal removal while the process is alive cancels consent. A killed process gets no callback.
        if (enabled(c) && missingServiceList(c) != null) setEnabled(c, false)
    }

    internal fun wasSwipe(pid: Int, exitPid: Int, reason: Int, description: String?) =
        pid > 0 && exitPid == pid && reason == ApplicationExitInfo.REASON_USER_REQUESTED &&
            description?.endsWith("due to SwipeUpClean") == true

    internal fun restoredList(current: String?, own: String): String? {
        val entries = current.orEmpty().split(':').filter { it.isNotBlank() }
        if (own in entries) return null
        return (entries + own).joinToString(":")
    }

    private fun missingServiceList(c: Context): String? {
        val own = ComponentName(c, DshAccessibilityService::class.java).flattenToString()
        return restoredList(Settings.Secure.getString(c.contentResolver, SERVICES), own)
    }

    suspend fun onLaunch(c: Context): Int? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 30) return@withContext null
        val pid = prefs(c).getInt(PID, 0)
        if (pid == 0 || pid == Process.myPid() || DshAccessibilityService.connected.value) return@withContext null
        val exit = runCatching {
            c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(c.packageName, 0, 16)
                .firstOrNull { it.processName == c.packageName }
        }.getOrNull()
        val list = missingServiceList(c) ?: return@withContext null
        if (prefs(c).getInt(PID, 0) != pid) return@withContext null
        if (exit == null || !wasSwipe(pid, exit.pid, exit.reason, exit.description) || !granted(c)) {
            setEnabled(c, false)
            return@withContext null
        }
        val written = runCatching { Settings.Secure.putString(c.contentResolver, SERVICES, list) }.getOrDefault(false)
        if (!written) {
            setEnabled(c, false)
            return@withContext R.string.screen_restore_failed
        }
        if (withTimeoutOrNull(4000) { DshAccessibilityService.connected.first { it } } == true)
            R.string.screen_restored else R.string.screen_waiting_hint
    }
}
