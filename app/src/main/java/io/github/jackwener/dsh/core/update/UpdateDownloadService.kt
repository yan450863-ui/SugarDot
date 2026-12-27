package io.github.jackwener.dsh.core.update

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.text.format.Formatter
import android.util.Log
import androidx.core.app.NotificationCompat
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.MainActivity
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.platform.Notifications
import kotlinx.coroutines.*
import javax.inject.Inject

internal val UpdateState.transferring get() = this is UpdateState.Downloading || this is UpdateState.Verifying

internal fun UpdateState.Downloading.amount(context: Context): String {
    val completed = Formatter.formatShortFileSize(context, done)
    val value = percent ?: return context.getString(R.string.upd_received, completed)
    return context.getString(R.string.upd_progress, completed, Formatter.formatShortFileSize(context, total)) + "  ·  $value%"
}

/** This service follows the app-scoped transfer. Opening or closing a window never owns the job. */
@AndroidEntryPoint
internal class UpdateDownloadService : Service() {
    @Inject lateinit var updater: AppUpdater
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var tracker: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        tracker?.cancel()
        try {
            startForeground(ID, notification(updater.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Download service unavailable", e)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        tracker = scope.launch {
            var last = 0L
            updater.state.collect { state ->
                if (!state.transferring) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelfResult(startId)
                    cancel()
                } else {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (state is UpdateState.Verifying || now - last >= 500) {
                        last = now
                        runCatching { getSystemService(NotificationManager::class.java).notify(ID, notification(state)) }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(state: UpdateState): android.app.Notification {
        val active = state as? UpdateState.Downloading
        val percent = active?.percent
        return NotificationCompat.Builder(this, Notifications.CHANNEL_UPDATES)
            .setSmallIcon(R.drawable.ic_stat_dsh)
            .setContentTitle(if (active == null) getString(R.string.upd_verifying) else getString(R.string.upd_downloading, active.m.versionName))
            .setContentText(active?.let { listOfNotNull(it.source ?: getString(R.string.upd_preparing), it.amount(this)).joinToString(" · ") })
            .setCategory(NotificationCompat.CATEGORY_PROGRESS).setOnlyAlertOnce(true).setSilent(true)
            .setProgress(100, percent ?: 0, percent == null).setOngoing(true).setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open(this)).build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        updater.transferTimeout()
        stopSelfResult(startId)
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "UpdateDownload"
        private const val ID = 8
        const val VIEW_UPDATE = "io.github.jackwener.dsh.VIEW_UPDATE"

        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, UpdateDownloadService::class.java)) }
                .onFailure { Log.w(TAG, "Could not start download service", it) }
        }

        fun open(context: Context): PendingIntent = PendingIntent.getActivity(context, ID,
            Intent(context, MainActivity::class.java).setAction(VIEW_UPDATE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
