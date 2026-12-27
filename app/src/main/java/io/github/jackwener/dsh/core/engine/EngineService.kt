package io.github.jackwener.dsh.core.engine

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.core.app.NotificationCompat
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.platform.Notifications
import io.github.jackwener.dsh.core.trigger.BootReceiver
import io.github.jackwener.dsh.engine.NodeRuntime
import java.io.FileDescriptor

class EngineService : Service() {
    @Volatile private var started = false
    override fun onCreate() {
        super.onCreate()
        val n: Notification = NotificationCompat.Builder(this, Notifications.CHANNEL_ENGINE)
            .setSmallIcon(R.drawable.ic_stat_dsh)
            .setContentTitle(getString(R.string.engine_running))
            .setOngoing(true)
            .setSilent(true)
            // Without a content intent a tap did nothing (#39): open the running conversation.
            .setContentIntent(Notifications.openRunning(this))
            .build()
        // Background-start denials surface in EngineManager.bind(); never crash the process here.
        runCatching { startForeground(Notifications.ID_ENGINE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
            .onFailure { Log.w(TAG, "startForeground refused", it) }
    }

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        io.github.jackwener.dsh.core.platform.AutoStart.taskRemoved(this, rootIntent)
        super.onTaskRemoved(rootIntent)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A null intent is Android re-creating a 引擎常驻 (sticky) service after its process was killed:
        // the process has no Node yet, so ask :main (cold-starting it if needed) to start the engine again.
        if (io.github.jackwener.dsh.core.platform.AutoStart.stopped(this)) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (intent == null) {
            if (!io.github.jackwener.dsh.core.platform.AutoStart.allowed(this)) {
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
            Log.i(TAG, "re-created by the system; asking the app to restore the engine")
            runCatching { sendBroadcast(Intent(this, BootReceiver::class.java).setAction(EngineKeepAlive.ACTION_RESTORE)) }
                .onFailure { Log.w(TAG, "restore broadcast failed", it) }
            return START_STICKY
        }
        return EngineKeepAlive.startMode(intent.getBooleanExtra(EngineKeepAlive.EXTRA_KEEP_ALIVE, false) &&
            io.github.jackwener.dsh.core.platform.AutoStart.allowed(this))
    }

    private val binder = object : IEngineService.Stub() {
        override fun isRunning() = started

        override fun start(env: Bundle): Array<ParcelFileDescriptor> = synchronized(this) {
            check(!started) { "engine already started in this process" }
            started = true
            val runId = env.getString(EngineRunJournal.RUN_ID)
            env.remove(EngineRunJournal.RUN_ID)
            val owned = mutableListOf<ParcelFileDescriptor>()
            fun own(fd: ParcelFileDescriptor) = fd.also { owned.add(it) }
            try {
                val engine = EngineInstaller.install(this@EngineService)
                val log = EngineDiagnostics.rotateLogs(this@EngineService)
                val launch = EngineRuntimeEnv.prepare(this@EngineService, env, engine)
                val input = ParcelFileDescriptor.createPipe().onEach { own(it) }
                val output = ParcelFileDescriptor.createPipe().onEach { own(it) }
                val error = own(ParcelFileDescriptor.open(log, ParcelFileDescriptor.MODE_CREATE or
                    ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE))
                val node = FileDescriptor()
                val app = FileDescriptor()
                Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0, node, app)
                val nodeSide: ParcelFileDescriptor
                val appSide: ParcelFileDescriptor
                try {
                    nodeSide = own(ParcelFileDescriptor.dup(node))
                    appSide = own(ParcelFileDescriptor.dup(app))
                } finally {
                    Os.close(node)
                    Os.close(app)
                }
                val environment = launch.environment + "DSH_BRIDGE_FD=${nodeSide.fd}".toByteArray()
                val reply = arrayOf(input[1], output[0], appSide)
                Thread(null, {
                    val code = runCatching {
                        nodeSide.detachFd()
                        NodeRuntime.nativeStart(launch.args, input[0].detachFd(), output[1].detachFd(), error.detachFd(), environment)
                    }.onFailure { Log.e(TAG, "Native Node failed", it) }.getOrDefault(-1)
                    EngineRunJournal.record(this@EngineService, runId, EngineRunJournal.Phase.ChildExited,
                        if (code == 0) "child_completed" else "child_failed", code, log.takeIf { code != 0 })
                    stopSelf()
                    // V8 may only initialize once. A subsequent bind gets a clean process.
                    Process.killProcess(Process.myPid())
                }, "node-main", 16L * 1024 * 1024).start()
                reply
            } catch (failure: Throwable) {
                owned.forEach { runCatching { it.close() } }
                stopSelf()
                throw failure
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder
    private companion object { const val TAG = "EngineService" }
}
