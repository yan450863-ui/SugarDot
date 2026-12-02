package io.github.jackwener.dsh.core.engine

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.LocalServerSocket
import android.net.LocalSocket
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
import java.io.Closeable
import java.io.FileDescriptor
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class EngineService : Service() {
    @Volatile private var started = false
    @Volatile private var engineProcess: java.lang.Process? = null
    @Volatile private var runtime: LinuxEngineLauncher.Started? = null
    private val resources = CopyOnWriteArrayList<Closeable>()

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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A null intent is Android re-creating a 引擎常驻 (sticky) service after its process was killed:
        // the process has no Node yet, so ask :main (cold-starting it if needed) to start the engine again.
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

        override fun start(env: Bundle): Bundle = synchronized(this) {
            check(!started) { "engine already started in this process" }
            started = true
            try {
                val rootfs = LinuxRuntimeInstaller.install(this@EngineService)
                val engineDir = EngineInstaller.install(this@EngineService)
                val stdin = ParcelFileDescriptor.createPipe().also { resources.addAll(it) }
                val stdout = ParcelFileDescriptor.createPipe().also { resources.addAll(it) }
                val nodeSide = FileDescriptor()
                val appSide = FileDescriptor()
                Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0, nodeSide, appSide)
                val bridgeIn = ParcelFileDescriptor.dup(nodeSide).also { resources.add(it) }
                val bridgeOut = ParcelFileDescriptor.dup(nodeSide).also { resources.add(it) }
                Os.close(nodeSide)
                val bridgeApp = ParcelFileDescriptor.dup(appSide).also { resources.add(it) }
                Os.close(appSide)
                val bridgeName = "dsh-${Process.myUid()}-${UUID.randomUUID()}"
                val server = LocalServerSocket(bridgeName).also { resources.add(it) }
                runCatching { MainMemory.start(this@EngineService, env) }.getOrNull()?.let(resources::add)
                val launched = LinuxEngineLauncher.start(this@EngineService, env, rootfs, engineDir,
                    bridgeName, EngineDiagnostics.rotateLogs(this@EngineService))
                runtime = launched
                val process = launched.process
                engineProcess = process
                pump("sdk-in", ParcelFileDescriptor.AutoCloseInputStream(stdin[0]), process.outputStream)
                val sdkOutput = pump("sdk-out", process.inputStream, ParcelFileDescriptor.AutoCloseOutputStream(stdout[1]))
                thread(name = "linux-bridge", isDaemon = true) {
                    runCatching {
                        val socket = acceptOwnProcess(server).also { resources.add(it) }
                        server.close()
                        pump("bridge-in", socket.inputStream, ParcelFileDescriptor.AutoCloseOutputStream(bridgeOut))
                        pump("bridge-out", ParcelFileDescriptor.AutoCloseInputStream(bridgeIn), socket.outputStream)
                    }.onFailure {
                        if (process.isAlive) {
                            Log.e(TAG, "Linux capability bridge failed", it)
                            launched.stop()
                        }
                    }
                }
                thread(name = "linux-engine", isDaemon = true) {
                    val code = process.waitFor()
                    sdkOutput.join(2_000)
                    Log.i(TAG, "Linux engine exited with $code")
                    if (code == 0) EngineDiagnostics.markCleanExit(this@EngineService, Process.myPid())
                    closeChannels()
                    stopSelf()
                    Process.killProcess(Process.myPid())
                }
                Bundle().apply {
                    putParcelable("sdk_in", stdin[1])
                    putParcelable("sdk_out", stdout[0])
                    putParcelable("bridge", bridgeApp)
                }
            } catch (error: Exception) {
                runtime?.stop()
                closeChannels()
                throw error
            }
        }
    }

    private fun acceptOwnProcess(server: LocalServerSocket): LocalSocket {
        while (true) {
            val socket = server.accept()
            if (socket.peerCredentials.uid == Process.myUid()) return socket
            socket.close()
        }
    }

    private fun pump(name: String, input: InputStream, output: OutputStream): Thread {
        resources.add(input)
        resources.add(output)
        return thread(name = "linux-$name", isDaemon = true) {
            runCatching {
                input.use { source ->
                    output.use { target ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val count = source.read(buffer)
                            if (count < 0) break
                            target.write(buffer, 0, count)
                            target.flush()
                        }
                    }
                }
            }
                .onFailure { if (engineProcess?.isAlive == true) Log.w(TAG, "$name closed", it) }
        }
    }

    private fun closeChannels() {
        resources.forEach { runCatching { it.close() } }
        resources.clear()
    }

    override fun onDestroy() {
        engineProcess?.let { process ->
            runtime?.stop()
            thread(name = "linux-stop", isDaemon = true) {
                if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly()
                closeChannels()
            }
        } ?: closeChannels()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private companion object { const val TAG = "EngineService" }
}
