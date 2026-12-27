package io.github.jackwener.dsh.core.platform

import android.app.ActivityManager
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import io.github.jackwener.dsh.core.trigger.BootReceiver
import io.github.jackwener.dsh.core.trigger.TriggerReceiver
import io.github.jackwener.dsh.feature.settings.KeepAliveLauncher
import io.github.jackwener.dsh.feature.settings.RomKeepAlive

/** The opt-in lives in PackageManager so :engine sees revocations immediately. */
object AutoStart {
    private fun receiver(c: Context) = ComponentName(c, BootReceiver::class.java)

    fun requested(c: Context) = c.packageManager.getComponentEnabledSetting(receiver(c)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    // A file is visible immediately to both the UI and :engine processes.
    private fun marker(c: Context) = java.io.File(c.noBackupFilesDir, "user-exited")
    fun stopped(c: Context) = marker(c).exists()
    fun reopen(c: Context) { marker(c).delete() }
    fun taskRemoved(c: Context, root: android.content.Intent?) {
        if (root?.component?.className != io.github.jackwener.dsh.MainActivity::class.java.name) return
        if (!marker(c).createNewFile()) return
        c.sendBroadcast(android.content.Intent(c, UserExitReceiver::class.java))
    }

    fun allowed(c: Context): Boolean {
        return !stopped(c) && requested(c) && systemAllows(c)
    }

    fun systemAllows(c: Context): Boolean {
        val restricted = runCatching { c.getSystemService(ActivityManager::class.java).isBackgroundRestricted }.getOrDefault(true)
        if (restricted) return false
        val vendor = KeepAliveLauncher.rom.vendor
        val vendorGrant = if (vendor == RomKeepAlive.Vendor.Xiaomi) {
            // Xiaomi OP_AUTO_START. A missing or inaccessible vendor API is an unknown grant.
            runCatching {
                val method = AppOpsManager::class.java.getMethod("checkOpNoThrow", Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType, String::class.java)
                method.invoke(c.getSystemService(AppOpsManager::class.java), 10008, Process.myUid(), c.packageName) == AppOpsManager.MODE_ALLOWED
            }.getOrNull()
        } else null
        return verifiedGrant(vendor, vendorGrant)
    }

    internal fun verifiedGrant(vendor: RomKeepAlive.Vendor, vendorGrant: Boolean?): Boolean = when (vendor) {
        RomKeepAlive.Vendor.Google, RomKeepAlive.Vendor.Motorola, RomKeepAlive.Vendor.Samsung -> true
        else -> vendorGrant == true
    }

    fun setRequested(c: Context, enabled: Boolean) {
        val pm = c.packageManager
        fun set(component: ComponentName, on: Boolean) = pm.setComponentEnabledSetting(component,
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)
        val allow = enabled && systemAllows(c)
        set(receiver(c), allow)
        set(ComponentName(c, TriggerReceiver::class.java), allow)
    }
}
