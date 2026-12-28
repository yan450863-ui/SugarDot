package io.github.jackwener.dsh

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.HiltAndroidApp
import io.github.jackwener.dsh.core.capability.AgentScreen
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.platform.AppLanguage
import io.github.jackwener.dsh.core.platform.Notifications
import io.github.jackwener.dsh.core.trigger.TriggerEvents
import io.github.jackwener.dsh.core.trigger.TriggerHub
import io.github.jackwener.dsh.service.FloatingBallService
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class DshApp : Application() {
    @Inject lateinit var triggers: dagger.Lazy<TriggerHub>
    @Inject lateinit var settings: dagger.Lazy<SettingsRepository>
    @Inject lateinit var secrets: dagger.Lazy<io.github.jackwener.dsh.core.data.SecretStore>
    @Inject lateinit var agentScreen: dagger.Lazy<AgentScreen>
    @Inject lateinit var updater: dagger.Lazy<io.github.jackwener.dsh.core.update.AppUpdater>
    @Inject lateinit var engine: dagger.Lazy<io.github.jackwener.dsh.core.engine.EngineManager>
    private var initialized = false

    override fun onCreate() {
        super.onCreate()
        // Every process (the :engine one posts its notification too): the in-app language choice.
        AppLanguage.applyToProcess(this)
        if (!isMainProcess()) return
        if (getSystemService(android.os.UserManager::class.java)?.isUserUnlocked == true) {
            io.github.jackwener.dsh.core.mainchat.ChatRecords.initializeAccess(this)
        }
        Notifications.createChannels(this)
        registerActivityLifecycleCallbacks(ballRestoreCallbacks)
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) { initializeFeatures() }
        })
        if (io.github.jackwener.dsh.core.platform.AutoStart.allowed(this)) initializeFeatures()
    }

    private fun initializeFeatures() {
        if (initialized || io.github.jackwener.dsh.core.platform.AutoStart.stopped(this)) return
        initialized = true
        importDebugKey()
        TriggerEvents.init(this)
        // Known update, post-install cleanup and checks when the app enters the foreground.
        runCatching { updater.get().start() }.onFailure { android.util.Log.e("DshApp", "updater start failed", it) }
        // Startup work must never crash the process (a bad stored rule used to kill every app start).
        val guard = CoroutineExceptionHandler { _, e -> android.util.Log.e("DshApp", "startup task failed", e) }
        val startup = CoroutineScope(SupervisorJob() + Dispatchers.Default + guard)
        startup.launch(Dispatchers.IO) { io.github.jackwener.dsh.feature.conversation.PhotoStore.clean(this@DshApp) }
        startup.launch {
            // Register the foreground observer even if booted directly into a quick panel.
            engine.get().keepAlive()
        }
        startup.launch {
            // Import :engine crash records (ApplicationExitInfo / tombstones) from earlier runs.
            runCatching { engine.get().collectExits() }
            runCatching { triggers.get().sync() }.onFailure { android.util.Log.e("DshApp", "automation sync failed", it) }
            runCatching { agentScreen.get().restoreLeftoverMutes() }
        }
    }

    private val ballRestoreCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityPostResumed(activity: Activity) {
            if (!Settings.canDrawOverlays(this@DshApp) || FloatingBallService.isRunning()) return
            val owner = activity as? LifecycleOwner ?: return
            // Permission screens can return without a new process lifecycle event. Restore only from a resumed UI.
            owner.lifecycleScope.launch(Dispatchers.Main) {
                val enabled = try {
                    settings.get().current().floatingBall
                } catch (e: java.io.IOException) {
                    Log.w("DshApp", "Could not read floating ball setting", e)
                    return@launch
                }
                if (enabled && owner.lifecycle.currentState == Lifecycle.State.RESUMED &&
                    !FloatingBallService.isRunning() && Settings.canDrawOverlays(this@DshApp)
                ) {
                    FloatingBallService.setEnabled(this@DshApp, true)
                }
            }
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Android 10–12: a configuration change resets the process locale to the system's.
        AppLanguage.applyToProcess(this)
    }

    /** Debug builds only: device tests provision the key with `run-as <pkg> sh -c 'cat > files/debug.key'`. */
    private fun importDebugKey() {
        if (!BuildConfig.DEBUG) return
        val f = java.io.File(filesDir, "debug.key")
        if (!f.exists()) return
        f.readText().trim().takeIf { it.isNotEmpty() }?.let { secrets.get().write(it) }
        f.delete()
    }

    private fun isMainProcess() = getProcessName() == packageName
}
