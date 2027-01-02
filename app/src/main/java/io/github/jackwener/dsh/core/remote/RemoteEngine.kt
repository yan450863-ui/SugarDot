package io.github.jackwener.dsh.core.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.engine.EngineCallCancelled
import io.github.jackwener.dsh.core.engine.JsonRpcPeer
import io.github.jackwener.dsh.core.engine.RestartPolicy
import io.github.jackwener.dsh.core.engine.SdkEngine
import io.github.jackwener.dsh.core.session.SessionStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

sealed interface RemoteState {
    data object Idle : RemoteState
    data object Connecting : RemoteState
    data class Connected(val cwd: String, val desktop: Boolean = false, val generation: Int = 0,
                         val phoneModels: Boolean = false, val assistants: Boolean = false,
                         val metrics: Boolean = false, val web: Boolean = false, val relayAddress: RelayAddress? = null) : RemoteState {
        val relayed get() = relayAddress != null
    }
    /** The last connection attempt failed, or the link dropped ([RemoteException.Kind.Disconnected]). */
    data class Failed(val error: RemoteException) : RemoteState
}

/**
 * One computer's dsh as an [SdkEngine] (#51): connects on demand (the first prompt of one of its
 * conversations), keeps the SSH link alive while it is used and closes it after [IDLE_MS] without a run.
 *
 * Only a previously connected, selected DSH pairing may recover automatically.
 * Link recovery never submits a prompt or reruns a turn.
 */
class RemoteEngine internal constructor(
    val hostId: String,
    private val context: Context,
    private val hosts: RemoteHostStore,
    private val sessions: Lazy<SessionStore>,
    private val scope: CoroutineScope,
    private val foreground: () -> Boolean,
    private val onStateChanged: () -> Unit,
) : SdkEngine {
    override val androidExtensions get() = false

    private val mutex = Mutex()
    private val _state = MutableStateFlow<RemoteState>(RemoteState.Idle)
    val state: StateFlow<RemoteState> = _state.asStateFlow()
    internal val desktopLive = kotlinx.coroutines.flow.MutableSharedFlow<Pair<Int, kotlinx.serialization.json.JsonObject>>()
    @Volatile private var runtime: RemoteRuntime? = null
    @Volatile internal var webClient: DshWeb? = null
        private set
    private var connectedHost: RemoteHost? = null // Bound to runtime under mutex.
    @Volatile override var generation: Int = 0; private set
    @Volatile override var retiredGeneration: Int = 0; private set
    @Volatile private var expectedExit = -1
    private var nextGeneration = 0
    @Volatile private var recovery: Job? = null
    @Volatile private var paused = false
    @Volatile private var paired = false
    @Volatile private var keepAlive = false
    private fun active() = foreground() || keepAlive
    private val restarts = RestartPolicy()

    internal fun backgroundMode(enabled: Boolean) {
        keepAlive = enabled
        if (enabled && paired && !paused) {
            RemoteService.start(context)
            restore()
        } else if (!active()) background()
    }

    internal fun background() {
        if (!paired || keepAlive) return
        scope.launch {
            mutex.withLock {
                if (active() || !paired || sessions.get().hasRunning(hostId)) return@withLock
                recovery?.cancel()
                if (runtime != null) teardown(generation)
            }
        }
    }
    private var idleJob: Job? = null
    private val stopEpoch = AtomicLong()
    @Volatile private var connecting: Job? = null
    @Volatile private var netCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var network: Network? = null
    @Volatile private var networkChanged = false

    private fun setState(s: RemoteState) { _state.value = s; onStateChanged() }

    internal suspend fun currentPeer(expected: RemoteHost): RemoteHost? = hosts.get(hostId)?.takeIf { saved ->
        saved.desktopBridge && saved.user == expected.user && saved.hostKeyFingerprint != null &&
            saved.hostKeyFingerprint == expected.hostKeyFingerprint && saved.coopOnly == expected.coopOnly
    }

    override fun sdkIfReady(): JsonRpcPeer? = runtime?.takeIf { it.isOpen }?.peer

    /** A ready channel, connecting first when needed. Throws [RemoteException]. */
    suspend fun sdk(): JsonRpcPeer = sdk(stopEpoch.get(), false)

    private suspend fun sdk(epoch: Long, automatic: Boolean, selecting: Boolean = false): JsonRpcPeer {
        return mutex.withLock {
            if (epoch != stopEpoch.get()) throw CancellationException("Remote connection cancelled")
            if (automatic && (hosts.restoreId() != hostId || !recoveryAllowed(epoch, stopEpoch.get(), paused, active(), state.value)))
                throw CancellationException("Automatic recovery disabled")
            if (!automatic) paused = false
            sdkIfReady()?.let { peer ->
                // Selecting this workspace again can reuse a live link after the previous
                // workspace switch cleared last_connected_dsh. Do not reopen the SDK.
                if (selecting) connectedHost?.let { hosts.rememberConnection(it) }
                peer
            } ?: supervisorScope {
                if (runtime != null) lostLocked(generation, recover = false)
                val attempt = async(start = kotlinx.coroutines.CoroutineStart.LAZY) { connectLocked(epoch) }
                connecting = attempt
                try {
                    if (epoch != stopEpoch.get()) attempt.cancel()
                    attempt.await()
                } finally {
                    connecting = null
                }
            }
        }
    }

    fun connect() {
        if (state.value is RemoteState.Connecting) return
        val epoch = stopEpoch.get()
        scope.launch {
            try {
                val host = hosts.get(hostId)
                if (host?.webHost == true) {
                    connectWeb(host, epoch)
                    return@launch
                }
                if (paired && runtime != null) probe(epoch)
                sdk(epoch, false, selecting = true)
                if (!sessions.get().hasRunning(hostId)) scheduleIdleShutdown()
            } catch (_: RemoteException) {
                // A manual failure remains visible. Only a saved pairing may resume automatically.
            }
        }
    }

    private suspend fun connectWeb(host: RemoteHost, epoch: Long) = mutex.withLock {
        if (epoch != stopEpoch.get() || hosts.get(hostId)?.copy(coopTrusted = host.coopTrusted) != host) return@withLock
        paused = false
        webClient?.close()
        webClient = null
        setState(RemoteState.Connecting)
        val job = currentCoroutineContext()[Job]
        connecting = job
        var next: DshWeb? = null
        try {
            val client = DshWeb.restore(host.webRoot, hosts.secret(host, RemoteHost.Secret.Web))
            next = client
            withContext(Dispatchers.IO) { client.list() }
            if (epoch != stopEpoch.get() || hosts.get(hostId)?.copy(coopTrusted = host.coopTrusted) != host) throw CancellationException()
            generation = ++nextGeneration
            webClient = client
            next = null
            setState(RemoteState.Connected(host.displayName, desktop = true, generation = generation, web = true))
            scheduleIdleShutdown()
        } catch (e: CancellationException) {
            setState(RemoteState.Idle)
            throw e
        } catch (e: Exception) {
            val reason = when ((e as? DesktopFailure)?.reason) {
                "locked" -> RemoteException.Kind.Auth
                "unsupported" -> RemoteException.Kind.Initialize
                else -> RemoteException.Kind.Unreachable
            }
            setState(RemoteState.Failed(RemoteException(reason, "DSH Web")))
        } finally {
            next?.close()
            connecting = null
        }
    }

    internal suspend fun webExpired(client: DshWeb) = mutex.withLock {
        if (webClient !== client) return@withLock
        client.close()
        webClient = null
        setState(RemoteState.Failed(RemoteException(RemoteException.Kind.Auth, "DSH Web")))
    }

    private suspend fun probe(epoch: Long) {
        val rt = runtime ?: return
        val gen = generation
        if (epoch != stopEpoch.get() || paused || !rt.desktop || !rt.isOpen) return
        val ok = try {
            withTimeoutOrNull(5_000) { rt.peer.request("desktop/capabilities"); true } ?: false
        } catch (e: io.github.jackwener.dsh.core.engine.JsonRpcException) {
            e.code != -32000 // An RPC error response still proves that the channel is alive.
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
        if (!ok) mutex.withLock {
            if (epoch == stopEpoch.get() && rt === runtime) lostLocked(gen, recover = false)
        }
    }

    @Synchronized
    internal fun restore(checkLive: Boolean = false, delayMs: Long = 0) {
        if (paused || !active() || recovery?.isActive == true || !state.value.mayReconnect()) return
        val epoch = stopEpoch.get()
        recovery = scope.launch {
            if (delayMs > 0) delay(delayMs)
            if (epoch != stopEpoch.get() || paused || hosts.restoreId() != hostId) return@launch
            if (checkLive) probe(epoch)
            var wait = 0L
            while (isActive) {
                if (wait > 0) delay(wait)
                if (!recoveryAllowed(epoch, stopEpoch.get(), paused, active(), state.value)) return@launch
                try {
                    sdk(epoch, true)
                    if (!sessions.get().hasRunning(hostId)) scheduleIdleShutdown()
                    return@launch
                } catch (e: RemoteException) {
                    if (!e.kind.transientLinkError()) return@launch
                    wait = (wait * 2 + 1000).coerceAtMost(30_000L)
                }
            }
        }
    }

    override fun markSessionOpened() {}

    private suspend fun connectLocked(epoch: Long): JsonRpcPeer {
        val host = hosts.get(hostId) ?: throw RemoteException(RemoteException.Kind.HostMissing, "host $hostId was removed")
        if (host.webHost) throw RemoteException(RemoteException.Kind.Initialize, "DSH Web")
        setState(RemoteState.Connecting)
        paired = host.canRestoreDsh()
        keepAlive = paired && host.keepAlive
        val gen = ++nextGeneration
        try {
            awaitNetwork()
            val t0 = System.currentTimeMillis()
            val rt = RemoteRuntime.start(hosts.target(host), hosts.launch(host), scope,
                onRequest = { m, p -> sessions.get().onServerRequest(m, p, gen, this) },
                onNotification = { m, p ->
                    if (m == "desktop/live") desktopLive.emit(gen to p)
                    else sessions.get().onNotification(m, p, gen, this)
                },
                onClosed = { onGone(gen) })
            try {
                if (paired) hosts.rememberConnection(host)
                currentCoroutineContext().ensureActive()
                if (epoch != stopEpoch.get()) throw CancellationException("Connection stopped")
                if (!rt.isOpen) throw RemoteException(RemoteException.Kind.Disconnected, "closed during initialization")
            } catch (e: Throwable) {
                scope.launch(Dispatchers.IO) { rt.close() }
                throw e
            }
            runtime = rt
            connectedHost = host
            generation = gen
            Log.i(TAG, "host $hostId gen $gen connected in ${System.currentTimeMillis() - t0} ms (cwd ${rt.cwd})")
            setState(RemoteState.Connected(rt.cwd, rt.desktop, gen, rt.phoneModels, rt.assistants, rt.metrics, relayAddress = rt.relayAddress))
            scope.launch { hosts.rememberProject(host, rt.cwd) }
            watchNetwork()
            if (!paired || keepAlive) RemoteService.start(context)
            if (rt.relayAddress != null) watchLan(rt, host)
            scope.launch { delay(RestartPolicy.STABLE_MS); if (generation == gen && runtime === rt) restarts.recordHealthy() }
            return rt.peer
        } catch (e: RemoteException) {
            if (!currentCoroutineContext().isActive) { setState(RemoteState.Idle); currentCoroutineContext().ensureActive() }
            Log.w(TAG, "host $hostId: connect failed (${e.kind}): ${e.message}")
            if (paired && !e.kind.transientLinkError()) hosts.forgetConnection(hostId)
            if (paired && e.kind.transientLinkError() && netCallback == null) watchNetwork()
            setState(RemoteState.Failed(e))
            if (paired && e.kind.transientLinkError()) restore(delayMs = 1000L)
            throw e
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) { setState(RemoteState.Idle); throw e }
            val r = RemoteException(RemoteException.Kind.Other, e.message ?: e.javaClass.simpleName, cause = e)
            if (paired) hosts.forgetConnection(hostId)
            setState(RemoteState.Failed(r))
            throw r
        }
    }

    // Probe with the saved SSH key before replacing a working relay on the same network.
    private fun watchLan(rt: RemoteRuntime, host: RemoteHost) = scope.launch(Dispatchers.IO) {
        while (runtime === rt && isActive) {
            delay(30_000)
            if (runtime !== rt || !active() || hosts.restoreId() != hostId) return@launch
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: continue
            if (cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true) continue
            val local = hosts.target(host).copy(relayGrant = null)
            val verified = runCatching {
                SshConnection.open(local, "sugardot/check-v1").use { it.stdout.readNBytes(3).decodeToString() == "OK\n" }
            }.getOrDefault(false)
            if (verified) mutex.withLock {
                if (runtime === rt && active() && !paused) {
                    networkChanged = true
                    lostLocked(generation)
                }
            }
        }
    }

    /** No network at all: wait a little for one (the phone is switching), then give up as offline. */
    private suspend fun awaitNetwork() {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        if (cm.activeNetwork != null) return
        withTimeoutOrNull(NETWORK_WAIT_MS) { while (cm.activeNetwork == null) delay(500) }
            ?: throw RemoteException(RemoteException.Kind.Offline, "no network")
    }

    /** Reconnects when the default network changes under a live link (its socket is bound to the old one). */
    private fun watchNetwork() {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        unwatchNetwork()
        network = cm.activeNetwork
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(n: Network) {
                val callback = this
                scope.launch {
                    mutex.withLock {
                        if (netCallback !== callback || network != n || !paired) return@withLock
                        network = null
                        if (runtime != null) {
                            networkChanged = true
                            lostLocked(generation)
                        }
                    }
                }
            }

            override fun onAvailable(n: Network) {
                val callback = this
                scope.launch {
                    mutex.withLock {
                        if (netCallback !== callback) return@withLock
                        val previous = network
                        network = n
                        if (n == previous) return@withLock
                        if (runtime != null && previous != null) {
                            networkChanged = true
                            lostLocked(generation)
                        } else if (runtime == null && paired) restore()
                    }
                }
            }
        }
        netCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onFailure { netCallback = null; Log.w(TAG, "network callback", it) }
    }

    private fun unwatchNetwork() {
        val cb = netCallback ?: return
        netCallback = null
        runCatching { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
    }

    private fun onGone(gen: Int) {
        scope.launch { mutex.withLock { lostLocked(gen) } }
    }

    // Serialize retirement, state and session cleanup with installation of the next peer.
    private suspend fun lostLocked(gen: Int, recover: Boolean = true) {
        if (!currentLoss(gen, generation, expectedExit, runtime != null)) return
        val delayMs = if (networkChanged) NETWORK_SWITCH_RETRY_MS else restarts.recordFailure()
        networkChanged = false
        teardown(gen)
        setState(RemoteState.Failed(RemoteException(RemoteException.Kind.Disconnected, "connection lost")))
        try {
            sessions.get().onEngineLost(gen, null, this)
        } finally {
            setState(RemoteState.Failed(RemoteException(RemoteException.Kind.Unreachable, "connection lost")))
            if (paired && !paused) {
                watchNetwork()
                if (recover) restore(delayMs = delayMs ?: 30_000L)
            }
        }
    }

    private fun teardown(gen: Int) {
        retiredGeneration = maxOf(retiredGeneration, gen)
        val rt = runtime
        runtime = null
        connectedHost = null
        rt?.peer?.cancelRequests(EngineCallCancelled("remote generation $gen ended"))
        unwatchNetwork()
        if (rt != null) scope.launch(Dispatchers.IO) { rt.close() }
        if (_state.value is RemoteState.Connected) setState(RemoteState.Idle)
    }

    override fun cancelIdleShutdown() { idleJob?.cancel() }

    override fun scheduleIdleShutdown() {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(IDLE_MS)
            if (sessions.get().hasRunning(hostId)) return@launch
            // Also retain the selected desktop when background operation is enabled.
            if (paired && active() && hosts.restoreId() == hostId) {
                scheduleIdleShutdown()
                return@launch
            }
            closeLink(manual = false)
        }
    }

    /** Ends the remote dsh (`shutdown`, then the link). Its running turns end; SessionStore marks them stopped. */
    override suspend fun stop() = closeLink(manual = true)

    internal fun cancelRecovery() {
        paused = true
        stopEpoch.incrementAndGet()
        recovery?.cancel()
        connecting?.cancel()
    }

    private suspend fun closeLink(manual: Boolean) {
        if (idleJob != currentCoroutineContext()[Job]) cancelIdleShutdown()
        if (manual) cancelRecovery()
        mutex.withLock {
            if (!manual && (sessions.get().hasRunning(hostId) || paired && active() && hosts.restoreId() == hostId)) return@withLock
            if (manual) hosts.forgetConnection(hostId)
            webClient?.close()
            webClient = null
            unwatchNetwork()
            val rt = runtime
            if (rt != null) {
                expectedExit = generation
                if (!paired) runCatching { withTimeout(3_000) { rt.peer.request("shutdown") } }
                teardown(generation)
            }
            setState(RemoteState.Idle)
        }
    }

    /** Disconnects and forgets the last error (the host entry changed, or it was deleted). */
    suspend fun reset() { stop(); setState(RemoteState.Idle) }

    companion object {
        private const val TAG = "RemoteEngine"
        /** A remote dsh costs nothing on the phone but a socket; it stays a while for the next message. */
        const val IDLE_MS = 10 * 60_000L
        const val NETWORK_WAIT_MS = 20_000L
        const val NETWORK_SWITCH_RETRY_MS = 1_000L
    }
}

/** The remote engines, one per host entry, created on first use. */
@Singleton
class RemoteEngines @Inject constructor(
    @ApplicationContext private val context: Context,
    private val hosts: RemoteHostStore,
    private val sessions: Lazy<SessionStore>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e("RemoteEngines", "remote task crashed", e) })
    internal val lanFiles by lazy { LanFiles(context, hosts) }
    private val engines = ConcurrentHashMap<String, RemoteEngine>()
    @Volatile private var foreground = false
    fun onForeground() {
        foreground = true
        scope.launch { hosts.restoreId()?.let { engine(it).restore(checkLive = true) } }
    }
    internal val inForeground get() = foreground
    fun onBackground() {
        foreground = false
        engines.values.forEach { it.background() }
    }
    private val _states = MutableStateFlow<Map<String, RemoteState>>(emptyMap())
    /** Connection state per host id (the drawer's and the top bar's status). */
    val states: StateFlow<Map<String, RemoteState>> = _states.asStateFlow()

    init {
        // MINA looks for ~/.ssh files and OS specifics; on Android, home is the app's own directory.
        org.apache.sshd.common.util.OsUtils.setAndroid(true)
        // Only the net.i2p Ed25519 provider: Android's stripped platform "BC" must not pass for BouncyCastle, and there is no SunJCE.
        System.setProperty("org.apache.sshd.security.registrars", "org.apache.sshd.common.util.security.eddsa.EdDSASecurityProviderRegistrar")
        org.apache.sshd.common.util.io.PathUtils.setUserHomeFolderResolver { context.filesDir.toPath() }
    }

    fun engine(hostId: String): RemoteEngine = engines.getOrPut(hostId) {
        RemoteEngine(hostId, context, hosts, sessions, scope, { foreground }) { _states.update { m -> m + (hostId to (engines[hostId]?.state?.value ?: RemoteState.Idle)) } }
    }

    fun existing(hostId: String): RemoteEngine? = engines[hostId]

    fun disconnect(hostId: String): Job {
        engine(hostId).cancelRecovery()
        return scope.launch { sessions.get().stopRemote(hostId) }
    }


    /** The entry changed (address, credential, directory, model) or was deleted: the next prompt connects anew. */
    suspend fun reset(hostId: String) { engines[hostId]?.reset() }

    /**
     * 测试连接 with the editor's (maybe unsaved) values: connect, start dsh, `initialize`, shut down.
     * Returns the remote working directory. Host key problems come back as [RemoteException]s carrying the key.
     */
    suspend fun test(target: SshTarget, launch: RemoteRuntime.Launch): String = withContext(Dispatchers.IO) {
        val rt = RemoteRuntime.start(target, launch.copy(instance = launch.instance + "-test"), scope, { m, _ -> throw io.github.jackwener.dsh.core.engine.JsonRpcException(-32601, m) }, { _, _ -> }, {})
        try {
            runCatching { withTimeout(3_000) { rt.peer.request("shutdown") } }
            rt.cwd
        } finally { rt.close() }
    }
}
