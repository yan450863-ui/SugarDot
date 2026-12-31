package io.github.jackwener.dsh.core.platform.adb

import android.content.Context
import android.net.ssl.SSLSockets
import android.os.Build
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.platform.IShellService
import io.github.jackwener.dsh.core.platform.LocalAgentShell
import io.github.jackwener.dsh.core.platform.ShellResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLSocket

/** Where DSH's own wireless-debugging ADB channel (#71) stands. */
sealed interface LocalAdbState {
    /** Android 10: no wireless debugging (pairing needs Android 11+). */
    data object Unsupported : LocalAdbState
    data object NotPaired : LocalAdbState
    /** Paired, switched off by the user (断开): never connects until turned on again. */
    data object Off : LocalAdbState
    data object Connecting : LocalAdbState
    /** Only published after a live shell probe on the current transport. */
    data class Ready(val uid: Int) : LocalAdbState
    /** Paired and on, but the last attempt failed. */
    data class Unreachable(val issue: Issue, val detail: String?) : LocalAdbState

    enum class Issue {
        /** No adbd service found / connection refused: wireless debugging is off (or Wi-Fi is). */
        WirelessDebuggingOff,
        /** adbd rejected the key: the pairing was removed on the phone. */
        PairingRemoved,
        Failed,
    }

    companion object {
        /** The state after a failed connect: what the user can do about [e]. */
        fun failed(e: Throwable?): LocalAdbState = when (e) {
            is AdbNotPairedException -> Unreachable(Issue.PairingRemoved, e.message)
            is NoPortException, is java.net.ConnectException -> Unreachable(Issue.WirelessDebuggingOff, e.message)
            else -> Unreachable(Issue.Failed, e?.message ?: e?.javaClass?.simpleName)
        }
    }

    val ready get() = this is Ready
    fun shellReady(shizukuReady: Boolean) = ready || (!pairedOn && shizukuReady)
    val needsPairing get() = this == NotPaired || (this is Unreachable && issue == Issue.PairingRemoved)
    val resumeOnStart get() = this == Connecting || (this is Unreachable && issue != Issue.PairingRemoved)
    /** Set up and switched on (it may still fail to connect right now). */
    val pairedOn get() = this is Ready || this is Unreachable || this == Connecting
    /** Model-facing reason. */
    val reason: String get() = when (this) {
        Unsupported -> "DSH's own ADB channel needs Android 11+"
        NotPaired -> "DSH's own ADB channel (wireless debugging) is not paired"
        Off -> "DSH's own ADB channel is switched off"
        Connecting -> "DSH's own ADB channel is connecting"
        is Ready -> "DSH's own ADB channel is ready"
        is Unreachable -> when (issue) {
            Issue.WirelessDebuggingOff -> "wireless debugging is off (DSH's ADB channel cannot connect)"
            Issue.PairingRemoved -> "the phone no longer trusts DSH's ADB key (pair again)"
            Issue.Failed -> "DSH's ADB channel failed" + (detail?.let { ": $it" } ?: "")
        }
    }
}

/** No wireless-debugging service answered (mDNS found nothing, or the known ports are closed). */
class NoPortException(message: String) : IOException(message)

/** The pairing flow the settings card and the notification drive; null = not pairing. */
data class AdbPairingFlow(
    /** The pairing service's port from mDNS (the dialog is open), or null while waiting for it. */
    val port: Int? = null,
    val busy: Boolean = false,
    val error: AdbPairingException.Kind? = null,
    val errorDetail: String? = null,
)

/**
 * A Shizuku-free shell user (uid 2000) through the phone's own adbd (#71): pair once with the
 * wireless-debugging code (SPAKE2 over TLS, [AdbPairing]), then connect to 127.0.0.1 on the TLS
 * port ([AdbConnection], port from mDNS or typed by the user) with DSH's key, which lives only in
 * app-private storage. Keep the connection while the process is alive. Only the user's
 * pairing and on/off choice survive process death. Never change the system debugging switch.
 */
@Singleton
class LocalAdb @Inject constructor(@ApplicationContext private val context: Context) {
    private val prefs = context.getSharedPreferences("local_adb", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectLock = Mutex()
    @Volatile private var conn: AdbConnection? = null
    @Volatile private var lastFailureAt = 0L
    private val agent = LocalAgentShell(context, scope)
    private var pairingMdns: AdbMdns? = null
    private var pairingTimeout: Job? = null

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<LocalAdbState> = _state.asStateFlow()
    private val _pairing = MutableStateFlow<AdbPairingFlow?>(null)
    val pairing: StateFlow<AdbPairingFlow?> = _pairing.asStateFlow()

    val supported: Boolean get() = Build.VERSION.SDK_INT >= 30
    private val paired get() = prefs.getBoolean(KEY_PAIRED, false)
    private val enabled get() = prefs.getBoolean(KEY_ENABLED, true)

    init {
        // Back from Settings (wireless debugging turned on?): try again without a tap.
        scope.launch(Dispatchers.Main) {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    if (_state.value.resumeOnStart) scope.launch { connect() }
                }
            })
        }
    }

    private fun initialState(): LocalAdbState = when {
        Build.VERSION.SDK_INT < 30 -> LocalAdbState.Unsupported
        !prefs.getBoolean(KEY_PAIRED, false) -> LocalAdbState.NotPaired
        !prefs.getBoolean(KEY_ENABLED, true) -> LocalAdbState.Off
        else -> LocalAdbState.Connecting
    }

    private val key: AdbKey by lazy {
        AdbKey.loadOrCreate(File(context.noBackupFilesDir, "adb/adbkey"), "DSH@" + (Build.MODEL ?: "android").replace(' ', '_'))
    }

    // ---- shell ------------------------------------------------------------------------------

    /**
     * True when a command can run now, connecting if needed. A failed attempt is not repeated for
     * [RETRY_AFTER_MS] (tools fall back instead of each waiting for a timeout); [force] skips that.
     */
    suspend fun ensureConnected(force: Boolean = false): Boolean {
        if (!supported || !paired || !enabled) return false
        if (conn?.isOpen == true) return true
        if (_state.value.needsPairing) return false
        if (!force && _state.value is LocalAdbState.Unreachable && System.currentTimeMillis() - lastFailureAt < RETRY_AFTER_MS) return false
        return connect() != null
    }

    /** Runs [command] as the shell user; throws [IOException] when the channel is not usable. */
    suspend fun exec(command: String, timeoutMs: Long): ShellResult {
        repeat(2) { attempt ->
            if (!ensureConnected(force = attempt > 0)) throw IOException(_state.value.reason)
            val c = conn ?: return@repeat
            try {
                return withContext(Dispatchers.IO) { c.exec(command, timeoutMs) }
            } catch (_: AdbClosedException) {
                // Closed (adbd restart) before the command went out: once more on a new connection.
            }
        }
        throw IOException(_state.value.reason)
    }

    internal suspend fun shellService(): IShellService {
        if (!ensureConnected()) throw IOException(_state.value.reason)
        val current = conn ?: throw IOException("Wireless ADB disconnected before service startup")
        return agent.service(current) { enabled && conn === current && current.isOpen }
    }

    val serviceFailure = agent.lastFailure
    internal fun owns(service: IShellService) = enabled && agent.owns(service, conn)

    // ---- connect / disconnect ---------------------------------------------------------------

    /** Connects (port: [manualPort], else the last one, else mDNS); null when it failed (see [state]). */
    suspend fun connect(manualPort: Int? = null, userInitiated: Boolean = false): AdbConnection? {
        if (userInitiated && supported && paired) prefs.edit().putBoolean(KEY_ENABLED, true).apply()
        // The connection belongs to the app. Leaving the settings page only cancels the wait.
        return scope.async { connectLocked(manualPort, userInitiated) }.await()
    }

    private suspend fun connectLocked(manualPort: Int?, userInitiated: Boolean): AdbConnection? = connectLock.withLock {
        if (!supported || !paired || !enabled) return null
        conn?.takeIf { it.isOpen }?.let { return it }
        if (conn != null) { conn = null; agent.stop() }
        if (!userInitiated && _state.value.needsPairing) return null
        _state.value = LocalAdbState.Connecting
        val result = runCatching {
            val opened = open(manualPort)
            try {
                val probe = opened.exec("id -u", 10_000)
                if (probe.code != 0 || probe.output.trim() != "2000") throw IOException("ADB shell not ready")
                opened
            } catch (e: Exception) {
                opened.close()
                throw e
            }
        }
        val c = result.getOrNull()
        if (!enabled) {
            c?.close()
            return null
        }
        if (c == null) {
            val e = result.exceptionOrNull()
            Log.i(TAG, "connect failed: $e")
            lastFailureAt = System.currentTimeMillis()
            _state.value = LocalAdbState.failed(e)
            return null
        }
        conn = c
        c.onClosed = { err -> onLost(c, err) }
        if (!c.isOpen) {
            onLost(c, null)
            return null
        }
        _state.value = LocalAdbState.Ready(2000)
        return c
    }

    private fun onLost(c: AdbConnection, err: Throwable?) {
        scope.launch {
            connectLock.withLock {
                if (conn !== c) return@launch
                conn = null
                agent.stop()
                if (!enabled) return@launch
                Log.i(TAG, "connection lost: $err")
                _state.value = LocalAdbState.Connecting
            }
            delay(1_000)
            connect()
        }
    }

    /** 断开: closes the connection and stays off until the user connects again. */
    fun disconnect() {
        prefs.edit().putBoolean(KEY_ENABLED, false).apply()
        _state.value = if (paired) LocalAdbState.Off else LocalAdbState.NotPaired
        scope.launch {
            connectLock.withLock {
                conn?.let { it.onClosed = null; it.close() }
                conn = null
                agent.stop()
            }
        }
    }

    private suspend fun open(manualPort: Int?): AdbConnection {
        val candidates = buildList {
            manualPort?.let { add(it) }
            prefs.getInt(KEY_PORT, 0).takeIf { it > 0 && it != manualPort }?.let { add(it) }
        }
        var last: Exception? = null
        for (port in candidates) {
            try { return openOn(port) } catch (e: AdbNotPairedException) { throw e } catch (e: IOException) { last = e }
        }
        if (manualPort != null) throw last ?: NoPortException("port $manualPort did not answer")
        val port = findConnectPort(MDNS_WAIT_MS)
            ?: throw NoPortException("no wireless-debugging service found (is it on, with Wi-Fi connected?)")
        return openOn(port)
    }

    private fun openOn(port: Int): AdbConnection =
        AdbConnection.open(LOCALHOST, port, key).also { prefs.edit().putInt(KEY_PORT, port).apply() }

    private suspend fun findConnectPort(waitMs: Long): Int? = withContext(Dispatchers.Main) {
        val found = MutableStateFlow<Int?>(null)
        val mdns = AdbMdns(context, AdbMdns.TLS_CONNECT) { p -> if (p != null) found.value = p }.start()
        try { withTimeoutOrNull(waitMs) { found.first { it != null } } } finally { mdns.stop() }
    }

    // ---- pairing ----------------------------------------------------------------------------

    /** Starts listening for the pairing dialog's service (mDNS) and shows the code-entry notification. */
    fun startPairing() {
        if (!supported) return
        stopPairingDiscovery()
        _pairing.value = AdbPairingFlow()
        pairingMdns = AdbMdns(context, AdbMdns.TLS_PAIRING) { port ->
            _pairing.update { it?.copy(port = port ?: it.port) }
            if (port != null) AdbPairingNotifier.showCodeEntry(context, port)
        }.also { m -> scope.launch(Dispatchers.Main) { m.start() } }
        AdbPairingNotifier.showWaiting(context)
        pairingTimeout?.cancel()
        pairingTimeout = scope.launch { delay(PAIRING_WINDOW_MS); if (_pairing.value?.busy == false) cancelPairing() }
    }

    fun cancelPairing() {
        stopPairingDiscovery()
        pairingTimeout?.cancel()
        _pairing.value = null
        AdbPairingNotifier.cancel(context)
    }

    private fun stopPairingDiscovery() {
        val m = pairingMdns ?: return
        pairingMdns = null
        scope.launch(Dispatchers.Main) { m.stop() }
    }

    /**
     * Pairs with [code] on [port] (else the port mDNS found), then connects. Returns true on success;
     * failures land in [pairing] (and the notification) so the user can retry.
     */
    suspend fun pair(code: String, port: Int? = null): Boolean {
        val digits = code.filter { it.isDigit() }
        val p = port ?: _pairing.value?.port
        if (_pairing.value == null) _pairing.value = AdbPairingFlow(port = p)
        if (p == null) {
            fail(AdbPairingException.Kind.NoService, "pairing port unknown")
            return false
        }
        _pairing.update { it?.copy(busy = true, error = null, errorDetail = null) }
        AdbPairingNotifier.showBusy(context)
        val err = runCatching {
            withContext(Dispatchers.IO) { AdbPairing(key, ::exportKeyingMaterial).pair(LOCALHOST, p, digits) }
        }.exceptionOrNull()
        if (err != null) {
            val e = err as? AdbPairingException ?: AdbPairingException(AdbPairingException.Kind.Other, err.message ?: err.javaClass.simpleName, err)
            Log.i(TAG, "pairing failed: ${e.kind} ${e.message}")
            fail(e.kind, e.message)
            return false
        }
        prefs.edit().putBoolean(KEY_PAIRED, true).putBoolean(KEY_ENABLED, true).remove(KEY_PORT).apply()
        stopPairingDiscovery()
        pairingTimeout?.cancel()
        _pairing.value = null
        // A fresh pairing supersedes the old PairingRemoved state before any tool checks the route.
        if (_state.value.needsPairing) _state.value = LocalAdbState.Connecting
        val c = connect(userInitiated = true)
        AdbPairingNotifier.showDone(context, connected = c != null)
        return true
    }

    private fun fail(kind: AdbPairingException.Kind, detail: String?) {
        _pairing.update { (it ?: AdbPairingFlow()).copy(busy = false, error = kind, errorDetail = detail) }
        AdbPairingNotifier.showFailed(context, kind, _pairing.value?.port)
    }

    /** RFC 5705 exporter: public on Android 12+, Conscrypt's own method on Android 11. */
    private fun exportKeyingMaterial(socket: SSLSocket, label: String, length: Int): ByteArray =
        if (Build.VERSION.SDK_INT >= 31) SSLSockets.exportKeyingMaterial(socket, label, null, length)
            ?: throw AdbPairingException(AdbPairingException.Kind.Unsupported, "TLS key export returned nothing")
        else try {
            Class.forName("com.android.org.conscrypt.Conscrypt")
                .getMethod("exportKeyingMaterial", SSLSocket::class.java, String::class.java, ByteArray::class.java, Int::class.javaPrimitiveType)
                .invoke(null, socket, label, null, length) as ByteArray
        } catch (e: ReflectiveOperationException) {
            throw AdbPairingException(AdbPairingException.Kind.Unsupported, "this Android 11 build does not expose TLS key export: ${e.message}", e)
        }

    /** One line for 诊断信息. */
    fun describe(): String = _state.value.reason + (serviceFailure.value?.let { "; $it" } ?: "") + (if (paired) "; last port ${prefs.getInt(KEY_PORT, 0).takeIf { it > 0 } ?: "-"}" else "")

    companion object {
        private const val TAG = "LocalAdb"
        const val LOCALHOST = "127.0.0.1"
        private const val KEY_PAIRED = "paired"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_PORT = "port"
        private const val RETRY_AFTER_MS = 20_000L
        private const val MDNS_WAIT_MS = 4_000L
        private const val PAIRING_WINDOW_MS = 10 * 60_000L
    }
}
