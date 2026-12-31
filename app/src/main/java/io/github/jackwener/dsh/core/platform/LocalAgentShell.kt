package io.github.jackwener.dsh.core.platform

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.util.Log
import io.github.jackwener.dsh.core.platform.adb.AdbConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** One Binder per live ADB connection. No TCP listener or independently running daemon. */
internal class LocalAgentShell(private val context: Context, private val scope: CoroutineScope) {
    private val lock = Mutex()
    private var current: IShellService? = null
    private var transport: AdbConnection? = null

    suspend fun service(adb: AdbConnection, active: () -> Boolean): IShellService? = lock.withLock {
        if (!active()) return null
        current?.takeIf { transport === adb && it.asBinder().pingBinder() }?.let { return it }
        release()
        val request = ShellRequest()
        if (!pending.compareAndSet(null, request)) return null
        try {
            val apk = context.applicationInfo.sourceDir
            val uri = "content://${context.packageName}.localshell"
            val start = "CLASSPATH='$apk' exec app_process /system/bin " +
                "io.github.jackwener.dsh.core.platform.LocalShellMain '$uri' ${request.id}"
            scope.launch {
                try {
                    val result = adb.exec(start, TimeUnit.DAYS.toMillis(365), 512)
                    if (!request.binder.isCompleted) Log.w(TAG, "Shell startup: ${result.code} ${result.output}")
                } catch (e: Exception) {
                    if (!request.binder.isCompleted) Log.w(TAG, "Shell transport ended", e)
                } finally {
                    request.binder.complete(null)
                }
            }
            val service = withTimeoutOrNull(8_000) { request.binder.await() } ?: return null
            current = service
            transport = adb
            if (!active()) release()
            current
        } finally {
            pending.compareAndSet(request, null)
            request.binder.cancel()
        }
    }

    suspend fun stop() = lock.withLock { release() }

    private suspend fun release() {
        val old = current
        current = null
        transport = null
        if (old != null) withContext(Dispatchers.IO) { runCatching { old.destroy() } }
    }
}

private const val TAG = "LocalAgentShell"
private class ShellRequest {
    val id = UUID.randomUUID().toString()
    val binder = CompletableDeferred<IShellService?>()
}
private val pending = AtomicReference<ShellRequest?>()

/** Only the system shell can deliver a service during an outstanding local launch. */
class LocalShellProvider : ContentProvider() {
    private val owner = Binder()
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != 2000 || method != "attach") return null
        val request = pending.get()?.takeIf { it.id == arg } ?: return null
        val service = IShellService.Stub.asInterface(extras?.getBinder("service")) ?: return null
        if (!request.binder.complete(service)) return null
        return Bundle().apply { putBinder("owner", owner) }
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}

/** The ADB stream owns this process. Closing the app process also releases all displays. */
object LocalShellMain {
    @JvmStatic fun main(args: Array<String>) {
        check(Process.myUid() == 2000)
        @Suppress("DEPRECATION")
        Looper.prepareMainLooper()
        val context = ShellContext.create()
        val service = ShellUserService()
        val request = Bundle().apply { putBinder("service", service) }
        val owner = context.contentResolver.call(Uri.parse(args[0]), "attach", args[1], request)
            ?.getBinder("owner") ?: return
        owner.linkToDeath({ service.destroy() }, 0)
        Looper.loop()
    }
}
