package io.github.jackwener.dsh.core.platform

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.annotation.SuppressLint
import io.github.jackwener.dsh.core.platform.adb.AdbConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** One Binder per live ADB connection. No TCP listener or independently running daemon. */
internal class LocalAgentShell(private val context: Context, private val scope: CoroutineScope) {
    private val lock = Mutex()
    @Volatile private var current: IShellService? = null
    @Volatile private var transport: AdbConnection? = null

    private val failure = MutableStateFlow<String?>(null)
    val lastFailure = failure.asStateFlow()

    fun owns(service: IShellService, adb: AdbConnection?) = current === service && transport === adb && adb?.isOpen == true

    suspend fun service(adb: AdbConnection, active: () -> Boolean): IShellService = lock.withLock {
        if (!active()) throw IOException("Wireless ADB disconnected before service startup")
        current?.takeIf { transport === adb && it.asBinder().pingBinder() }?.let { return it }
        release()
        val request = ShellRequest()
        if (!pending.compareAndSet(null, request)) throw IOException("Wireless ADB service startup already in progress")
        try {
            val apk = context.applicationInfo.sourceDir
            val authority = "${context.packageName}.localshell"
            val user = Process.myUid() / 100_000
            val start = "CLASSPATH='$apk' exec app_process /system/bin " +
                "io.github.jackwener.dsh.core.platform.LocalShellMain '$authority' ${request.id} $user"
            scope.launch {
                try {
                    val result = adb.exec(start, TimeUnit.DAYS.toMillis(365), 4096)
                    request.binder.completeExceptionally(startupFailure(result))
                } catch (e: Exception) {
                    request.binder.completeExceptionally(IOException("Wireless ADB transport: ${ShellIdentity.describe(e)}", e))
                }
            }
            val service = withTimeoutOrNull(8_000) { request.binder.await() }
                ?: throw IOException("Wireless ADB: timed out waiting for provider to return Binder (8 s)")
            current = service
            transport = adb
            if (!active() || !service.asBinder().pingBinder()) {
                release()
                throw IOException("Wireless ADB: service Binder or connection lost during startup")
            }
            failure.value = null
            service
        } catch (e: IOException) {
            failure.value = e.message
            throw e
        } finally {
            pending.compareAndSet(request, null)
            request.binder.cancel()
        }
    }

    suspend fun stop() = lock.withLock { release(); failure.value = null }

    private suspend fun release() {
        val old = current
        current = null
        transport = null
        if (old != null) withContext(Dispatchers.IO) { runCatching { old.destroy() } }
    }
}

internal fun startupFailure(result: ShellResult): IOException {
    val detail = result.output.lineSequence().firstOrNull { it.startsWith("LocalShell:") }
        ?: result.output.trim().lineSequence().first()
    return IOException("Wireless ADB app_process exited (${result.code})" +
        if (detail.isBlank()) " before Binder attachment" else ": ${detail.take(260)}")
}

private class ShellRequest {
    val id = UUID.randomUUID().toString()
    val binder = CompletableDeferred<IShellService>()
}
private val pending = AtomicReference<ShellRequest?>()

/** Only the system shell can deliver a service during an outstanding local launch. */
class LocalShellProvider : ContentProvider() {
    private val owner = Binder()
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != ShellIdentity.UID || method != "attach") return null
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
        check(Process.myUid() == ShellIdentity.UID)
        @Suppress("DEPRECATION")
        Looper.prepareMainLooper()
        val service = ShellUserService()
        try {
            val owner = attach(args[0], args[1], args[2].toInt(), service)
            owner.linkToDeath({ service.destroy() }, 0)
        } catch (e: Exception) {
            System.err.println("LocalShell: provider attach: ${ShellIdentity.describe(e)}")
            kotlin.system.exitProcess(1)
        }
        Looper.loop()
    }

    // app_process has no registered ApplicationThread. Use the external provider API like
    // Android's content command and attribute the call to shell in the app's Android user.
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "NewApi")
    private fun attach(authority: String, id: String, user: Int, service: IBinder): IBinder {
        val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)
        val api = Class.forName("android.app.IActivityManager")
        val token = Binder()
        val str = String::class.java
        val holder = api.getMethod("getContentProviderExternal", str, Integer.TYPE, IBinder::class.java, str)
            .invoke(am, authority, user, token, "SugarDot") ?: error("provider unavailable")
        try {
            val provider = holder.javaClass.getField("provider").get(holder) ?: error("provider not running")
            val providerApi = Class.forName("android.content.IContentProvider")
            val extras = Bundle().apply { putBinder("service", service) }
            val result = if (Build.VERSION.SDK_INT >= 31) {
                providerApi.getMethod("call", android.content.AttributionSource::class.java, str, str, str, Bundle::class.java)
                    .invoke(provider, ShellIdentity.attributionSource(), authority, "attach", id, extras)
            } else {
                providerApi.getMethod("call", str, str, str, str, str, Bundle::class.java)
                    .invoke(provider, ShellIdentity.PACKAGE, null, authority, "attach", id, extras)
            }
            return (result as? Bundle)?.getBinder("owner") ?: error("provider rejected Binder")
        } finally {
            api.getMethod("removeContentProviderExternalAsUser", str, IBinder::class.java, Integer.TYPE)
                .invoke(am, authority, token, user)
        }
    }
}
