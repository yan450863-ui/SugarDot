package io.github.jackwener.dsh.core.engine

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.account.AccountRepository
import io.github.jackwener.dsh.core.capability.CapabilityHub
import io.github.jackwener.dsh.core.data.SecretStore
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.image.ImageGatewayStatus
import io.github.jackwener.dsh.core.image.ImageRoutingRepository
import io.github.jackwener.dsh.core.image.imageRoutingPayload
import io.github.jackwener.dsh.core.platform.AppVisibility
import io.github.jackwener.dsh.core.provider.ReasoningLevels
import io.github.jackwener.dsh.core.provider.readProviderKey
import io.github.jackwener.dsh.core.provider.renderProfilePatch
import io.github.jackwener.dsh.core.search.SearchEngineInputs
import io.github.jackwener.dsh.core.search.SearchSettings
import io.github.jackwener.dsh.core.magpie.UNAVAILABLE_MODEL
import io.github.jackwener.dsh.core.magpie.chatPlugin
import io.github.jackwener.dsh.core.magpie.UNAVAILABLE_PROVIDER
import io.github.jackwener.dsh.core.magpie.retiredMagpieRoute
import io.github.jackwener.dsh.core.session.SessionCompaction
import io.github.jackwener.dsh.core.session.SessionModel
import io.github.jackwener.dsh.core.session.SessionModels
import io.github.jackwener.dsh.core.session.SessionStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import io.github.jackwener.dsh.core.data.FunctionPlan
import io.github.jackwener.dsh.core.data.subagentPlan
import io.github.jackwener.dsh.core.data.textPlan
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

sealed interface EngineState {
    data object Stopped : EngineState
    data object Starting : EngineState
    data object Ready : EngineState
    data class Failed(val message: String) : EngineState
}

/** Neither a DeepSeek API key nor a DeepSeek account login: the engine is up, but no model route can authenticate. */
class NoCredentialsException : Exception("No DeepSeek API key and not signed in to a DeepSeek account")
class EngineStartException(message: String, val log: String?, cause: Throwable, internal val retryInMs: Long? = null) : Exception(message, cause)
/** Android refused to start the engine's foreground service from the background (Android 12+). */
class EngineBackgroundStartException(cause: Throwable) : Exception("foreground service start not allowed from the background", cause)

/**
 * A model route: provider + model + effort ([effort] is the Effort id for DeepSeek, a level the engine
 * reported for a third-party model (#46), or "" to send none: the model's own default). The process-wide
 * one (`initialize`) is the default; each conversation sends its own (`android/session/model`, #53).
 */
data class EngineRoute(val provider: String, val model: String, val effort: String) {
    val isDeepSeek: Boolean get() = provider.startsWith("deepseek-")
}

/** The selected third-party route could not be initialized (engine fell back to DeepSeek). */
class RouteUnavailableException(message: String, val settingsPending: Boolean = false) : Exception(message)

/**
 * Owns the `:engine` process from the app side: prewarms it in the foreground, wires the SDK and capability
 * channels, and shuts it down after idling. See docs/ENGINE-CONTRACT.md.
 *
 * Credentials: an API key (passed as `DEEPSEEK_API_KEY` at process start) or a DeepSeek account
 * login (held by the engine itself). An explicit sign-in method never falls back to the other;
 * for old automatic settings, use the API key first. The engine can start without either.
 *
 * Third-party providers (Settings → 模型服务): the app writes its settings layer
 * `$DSH_HOME/android/app-layer.patch.yml` (a launcher overlay; llm-service-lite providers, see
 * core/provider/Providers.kt) before each start and passes each provider key as
 * `DSH_ANDROID_KEY_<ID>`. Both are read once at process start, so a change to either (the
 * [profileFingerprint]) restarts the engine when it is idle, like a route change.
 */
@Singleton
class EngineManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
    private val capabilities: Lazy<CapabilityHub>,
    private val sessions: Lazy<SessionStore>,
    private val account: Lazy<AccountRepository>,
    private val searchSettings: io.github.jackwener.dsh.core.search.SearchRepository,
    private val imageRouting: ImageRoutingRepository,
    private val magpie: io.github.jackwener.dsh.core.magpie.MagpieGateway,
) : SdkEngine {
    override val androidExtensions get() = true
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> Log.e(TAG, "engine task crashed", e) })
    private val mutex = Mutex()
    private val _state = MutableStateFlow<EngineState>(EngineState.Stopped)
    val state: StateFlow<EngineState> = _state.asStateFlow()

    private var sdk: JsonRpcPeer? = null
    private var bridge: JsonRpcPeer? = null
    private var connection: ServiceConnection? = null
    @Volatile private var idleJob: Job? = null
    private val warmUpLock = Any()
    private var warmUpJob: Job? = null
    @Volatile private var manuallyStopped = false
    var startupMillis: Long = 0; private set

    /** Incremented on every engine start; sessions must be resumed once per generation. */
    @Volatile override var generation: Int = 0; private set
    /**
     * Highest generation that has been torn down (stopped, crashed or failed to start). Anything a
     * retired generation still delivers describes a process that no longer exists.
     */
    @Volatile override var retiredGeneration: Int = 0; private set
    private val _route = MutableStateFlow<EngineRoute?>(null)
    /** Route of the running engine (null while stopped). A settings change that differs waits until no run is active. */
    val route: StateFlow<EngineRoute?> = _route.asStateFlow()
    private var activeRoute: EngineRoute?
        get() = _route.value
        set(v) { _route.value = v }
    /** Device time zone the running engine was started with (TZ is read once, at process start). */
    @Volatile private var startedTz: String = TimeZone.getDefault().id
    /** DSH_ANDROID_LOCALE the running process got (approval texts, account pages, extension labels follow the app language). */
    @Volatile private var startedLocale: String = Locale.getDefault().toLanguageTag()
    /** Android's proxy when the running engine started (EngineProxy: its environment is read once, at process start). */
    @Volatile private var startedProxy: NetworkEnvironment.Snapshot? = null
    /** 兼容模式 / 引擎启动参数 the running engine started with (#66). */
    @Volatile private var startedNodeOptions: String = ""
    /** Whether an SDK session was opened in this generation (then a route change needs a restart). */
    @Volatile private var sessionsOpened = false
    @Volatile private var death: CompletableDeferred<Unit>? = null
    /** Generation we asked to exit; its channel closing is not a crash. */
    @Volatile private var expectedExit = -1
    @Volatile private var activeRunId: String? = null
    /** Backoff + circuit breaker for unexpected engine exits (see RestartPolicy). */
    val restarts = RestartPolicy()

    internal val nativeDeepSeekAvailable = flow {
        emitAll(combine(settings.settings, account.get().state) { st, a ->
            officialDeepSeekRoute(st.deepSeekAuth, deepSeekKey(st) != null, a.signedIn) != null
        }.distinctUntilChanged())
    }

    private fun deepSeekKey(st: io.github.jackwener.dsh.core.data.Settings): String? =
        secrets.readProviderKey(io.github.jackwener.dsh.core.provider.nativeDeepSeekProvider(st.deepSeekProvider, secrets.read() != null))
            ?.takeIf { it.isNotBlank() }

    private fun deepSeekRoute(st: io.github.jackwener.dsh.core.data.Settings): String =
        officialDeepSeekRoute(st.deepSeekAuth, deepSeekKey(st) != null, account.get().signedIn).orEmpty()

    /** The default model's route (`initialize`; conversations send their own, [sessionRoute]). */
    private fun wantedRoute(st: io.github.jackwener.dsh.core.data.Settings): EngineRoute =
        SessionModels.route(runnableDefault(st, SessionModels.default(st)), st, engineReasoning ?: st.reasoningCatalog, deepSeekRoute(st))

    // A conversation has one default, never a list of fallback models.
    internal fun runnableDefault(@Suppress("UNUSED_PARAMETER") st: io.github.jackwener.dsh.core.data.Settings,
                                 requested: SessionModel): SessionModel = requested

    private fun configuredRoutes(st: io.github.jackwener.dsh.core.data.Settings) = st.providers.filter {
        it.enabled && !retiredMagpieRoute(it.id) && ((it.preset == io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET && it.baseUrl == io.github.jackwener.dsh.core.magpie.MAGPIE_API) ||
            (it.id == io.github.jackwener.dsh.core.extensions.BETA_PROVIDER && it.baseUrl == io.github.jackwener.dsh.core.extensions.BETA_API))
    }

    private fun canRun(st: io.github.jackwener.dsh.core.data.Settings, route: EngineRoute) =
        (route.provider in setOf(DEEPSEEK_API_ROUTE, DEEPSEEK_ACCOUNT_ROUTE) && route.provider == deepSeekRoute(st) &&
            io.github.jackwener.dsh.core.provider.DEEPSEEK_MODELS.any { it.first == route.model }) ||
            (!retiredMagpieRoute(route.provider, route.model) && configuredRoutes(st).any { it.id == route.provider && route.model in it.models })

    private val unavailable = EngineRoute(UNAVAILABLE_PROVIDER, UNAVAILABLE_MODEL, "")

    private fun controlRoute(st: io.github.jackwener.dsh.core.data.Settings): EngineRoute =
        wantedRoute(st).takeIf { canRun(st, it) } ?: unavailable

    /** The engine route of one conversation's model (#53; an available one, see SessionModels.resolve). */
    suspend fun sessionRoute(m: SessionModel): EngineRoute {
        val st = settings.current()
        val route = SessionModels.route(m, st, engineReasoning ?: st.reasoningCatalog, deepSeekRoute(st))
        return route.takeIf { canRun(st, it) } ?: unavailable
    }

    // The adapter selects the plan by request purpose. Resolve follow against the current call.
    private fun functionRoutes(st: io.github.jackwener.dsh.core.data.Settings, kind: String): List<EngineRoute> {
        val saved = st.decodedPlans[kind] ?: return emptyList()
        if (!saved.auto && !saved.preferChat) return emptyList()
        val native = deepSeekRoute(st)
        val configured = configuredRoutes(st).associate { it.id to it.models.toHashSet() }
        return st.textPlan(kind, native.isNotEmpty()).textTargets().mapNotNull { (owner, model) ->
            when (owner) {
                FunctionPlan.FOLLOW -> EngineRoute(FunctionPlan.FOLLOW, FunctionPlan.FOLLOW, "")
                else -> EngineRoute(owner.ifEmpty { native }, model, "")
            }.takeIf { it.provider == FunctionPlan.FOLLOW ||
                (native.isNotEmpty() && it.provider == native && st.deepSeekProvider?.enabled != false && canRun(st, it)) ||
                configured[it.provider]?.contains(it.model) == true }
        }.distinctBy { it.provider to it.model }
    }

    internal suspend fun syncSubagentDefault() {
        val peer = sdkIfReady() ?: return
        val plan = settings.current().subagentPlan()
        val payload = buildJsonObject {
            if (plan.strategy != io.github.jackwener.dsh.core.data.MODEL_DECIDES) {
                val target = requireNotNull(plan.first)
                if (target.id == FunctionPlan.FOLLOW) put("follow", true)
                else {
                    put("provider", target.id)
                    put("model", requireNotNull(target.first).id)
                }
            }
        }
        peer.request("android/subagent/default", payload)
    }

    private fun functionEnvironment(st: io.github.jackwener.dsh.core.data.Settings): Map<String, String> {
        if (st.functionPlans.isEmpty()) return emptyMap()
        val wire = buildJsonObject {
            st.decodedPlans["subagent"]?.takeUnless { it.strategy == io.github.jackwener.dsh.core.data.MODEL_DECIDES }?.let {
                val target = st.subagentPlan().first
                put("subagent", buildJsonObject {
                    if (target?.id == FunctionPlan.FOLLOW) put("follow", true)
                    else {
                        put("provider", target?.id ?: unavailable.provider)
                        put("model", target?.first?.id ?: unavailable.model)
                    }
                })
            }
            for (kind in listOf("title", "compress")) {
                val routes = functionRoutes(st, kind)
                if (routes.isNotEmpty()) putJsonArray(kind) {
                    routes.forEach { route -> addJsonObject { put("provider", route.provider); put("model", route.model) } }
                }
            }
        }
        if (wire.isEmpty()) return emptyMap()
        return mapOf("DSH_FUNCTION_ROUTES" to wire.toString())
    }

    private fun profilePatch(st: io.github.jackwener.dsh.core.data.Settings, search: SearchSettings): String {
        val title = st.titleModel?.let { io.github.jackwener.dsh.core.session.SessionTitles.pinned(st)
            ?.let { SessionModels.route(it, st, st.reasoningCatalog, deepSeekRoute(st)).takeIf { route -> canRun(st, route) } } ?: unavailable }
        val compaction = st.compactionModel?.let {
            SessionCompaction.pinned(st)?.let {
                val provider = it.provider.ifEmpty { deepSeekRoute(st) }
                EngineRoute(provider, it.model, "").takeIf { route -> canRun(st, route) }
            } ?: unavailable
        }
        val placeholder = io.github.jackwener.dsh.core.provider.ProviderConfig(unavailable.provider,
            io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET, "Model service unavailable",
            io.github.jackwener.dsh.core.magpie.MAGPIE_API, listOf(unavailable.model))
        return io.github.jackwener.dsh.core.extensions.appendPatchRows(
            renderProfilePatch(configuredRoutes(st) + placeholder, search.enabled, io.github.jackwener.dsh.core.provider.appProductToken(io.github.jackwener.dsh.BuildConfig.VERSION_NAME),
                // Plugins' own sessions take the default (stored levels, independent of the process's catalog).
                defaultModel = controlRoute(st),
                nativeDeepSeek = st.deepSeekProvider,
                compactionModel = compaction),
            io.github.jackwener.dsh.core.extensions.ExtensionsEngineInputs.patchRows(st.mcpServers, File(context.filesDir, "dsh-home").path) +
                SearchEngineInputs.patchRows(search) +
                // 自动生成对话标题 / 标题模型 (#89).
                io.github.jackwener.dsh.core.session.SessionTitles.patchRow(st, title))
    }

    /** Provider keys and secret header values, plus the extensions' environment (plugin registries, MCP header secrets): env var name → value. */
    private fun providerKeys(st: io.github.jackwener.dsh.core.data.Settings, search: SearchSettings): Map<String, String> {
        val official = if (deepSeekRoute(st) == DEEPSEEK_API_ROUTE) deepSeekKey(st)?.let { mapOf("DEEPSEEK_API_KEY" to it) }.orEmpty() else emptyMap()
        return mapOf("DSH_VISUAL_MODE" to st.visuals.mode.name,
            "DSH_VISUAL_IMAGES" to if (st.visuals.images && search.enabled && st.visuals.mode != io.github.jackwener.dsh.core.data.VisualMode.Simple) "1" else "0",
            "DSH_VISUAL_GENERATE" to if (st.visuals.generate) "1" else "0",
            "DSH_VISUAL_WIDGETS" to if (st.visuals.widgets) "1" else "0") + functionEnvironment(st) + magpie.environment() + settings.betaEnvironment() + official +
            io.github.jackwener.dsh.core.extensions.ExtensionsEngineInputs.env(st.pluginRegistry, st.pluginRegistryCustom, st.mcpServers, secrets::read)
    }

    /** What a running process has baked in at start: the patch layer and the provider keys (hashed, never stored). */
    private suspend fun profileFingerprint(st: io.github.jackwener.dsh.core.data.Settings): String {
        val search = searchSettings.engineInputs()
        val environment = providerKeys(st, search.settings) + search.environment
        return profileFingerprint(profilePatch(st, search.settings), environment)
    }

    private fun profileFingerprint(patch: String, keys: Map<String, String>): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        md.update(patch.toByteArray())
        keys.toSortedMap().forEach { (k, v) -> md.update("$k=$v\n".toByteArray()) }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
    @Volatile private var activeFingerprint: String? = null
    /** Reasoning levels the running engine reported (null until it answers); [wantedRoute] prefers them to the stored copy. */
    @Volatile private var engineReasoning: Map<String, io.github.jackwener.dsh.core.provider.ModelReasoning>? = null

    private var appliedImageRouting: Pair<ByteArray, Long>? = null
    private var appliedVideoEnabled: Boolean? = null
    private val _imageTool = MutableStateFlow<Boolean?>(null)
    internal val imageTool = _imageTool.asStateFlow()
    private val _videoTool = MutableStateFlow<Boolean?>(null)
    internal val videoTool = _videoTool.asStateFlow()

    init {
        scope.launch(Dispatchers.Main.immediate) {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    cancelIdleShutdown()
                    warmUp()
                }
                override fun onStop(owner: LifecycleOwner) { scheduleIdleShutdown() }
            })
        }
        scope.launch {
            val providers = settings.settings.map { it.providers }.distinctUntilChanged()
            combine(imageRouting.settings, imageRouting.gatewayRevision, providers, magpie.imageChanges) { _, _, _, _ -> Unit }.collect {
                mutex.withLock {
                    val config = imageRouting.settings.value
                    val peer = sdk?.takeIf { _state.value == EngineState.Ready }
                    if (peer != null) {
                        syncMediaRouting(peer)
                        if (config.gatewayEnabled) cancelIdleShutdown() else scheduleIdleShutdown()
                    } else if (config.gatewayEnabled && !restarts.open && mayStartAutomatically()) {
                        try {
                            startLocked()
                        } catch (cancel: kotlinx.coroutines.CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            imageRouting.reportGateway(true, ImageGatewayStatus.Unavailable)
                        }
                    } else if (!config.gatewayEnabled) {
                        imageRouting.reportGateway(false, ImageGatewayStatus.Off)
                    } else {
                        imageRouting.reportGateway(true, ImageGatewayStatus.Unavailable)
                    }
                }
            }
        }
    }

    private suspend fun syncMediaRouting(peer: JsonRpcPeer) {
        val videoEnabled = magpie.videoEnabled
        if (appliedVideoEnabled != videoEnabled) {
            try {
                val reply = withTimeoutOrNull(5_000) {
                    peer.request("android/video/configure", buildJsonObject { put("enabled", videoEnabled) })
                } as? JsonObject
                appliedVideoEnabled = (reply?.get("enabled") as? JsonPrimitive)?.booleanOrNull
                if (appliedVideoEnabled != videoEnabled) Log.w(TAG, "video tool registration not confirmed")
                else Log.i(TAG, "generate_video registered=$videoEnabled")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                appliedVideoEnabled = null
                Log.w(TAG, "video tool configuration could not be sent")
            }
        }
        val config = imageRouting.settings.value
        val revision = imageRouting.gatewayRevision.value
        try {
            _videoTool.value = appliedVideoEnabled == true && videoEnabled
            val imageSettings = magpie.imageRouting(config)
            val payload = imageRoutingPayload(imageSettings, listOf(magpie.imageProvider()), { null }, { null },
                if (config.gatewayEnabled) imageRouting.gatewayKey() else null)
            val expected = (payload["routes"] as kotlinx.serialization.json.JsonArray).isNotEmpty()
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(payload.toString().toByteArray())
            if (appliedImageRouting?.let { (previous, previousRevision) -> previous.contentEquals(digest) && previousRevision == revision } == true) {
                val status = withTimeoutOrNull(2_000) {
                    peer.request("android/image/status", buildJsonObject {}) as? JsonObject
                }
                val registered = (status?.get("imageRegistered") as? JsonPrimitive)?.booleanOrNull
                val listening = (status?.get("gatewayListening") as? JsonPrimitive)?.booleanOrNull
                if (registered == expected && listening == config.gatewayEnabled) {
                    _imageTool.value = registered == true
                    return
                }
            }
            appliedImageRouting = null
            _imageTool.value = null
            val reply = withTimeoutOrNull(5_000) { peer.request("android/image/configure", payload) } as? JsonObject
            val registered = (reply?.get("imageRegistered") as? JsonPrimitive)?.booleanOrNull
            _imageTool.value = registered == true && expected
            val listening = (reply?.get("gatewayListening") as? JsonPrimitive)?.booleanOrNull
            val status = when {
                listening == true && config.gatewayEnabled -> ImageGatewayStatus.Listening
                listening == false && !config.gatewayEnabled -> ImageGatewayStatus.Off
                else -> ImageGatewayStatus.Unavailable
            }
            appliedImageRouting = if (status == ImageGatewayStatus.Unavailable || registered != expected) null else digest to revision
            imageRouting.reportGateway(config.gatewayEnabled, status)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            appliedImageRouting = null
            _imageTool.value = false
            imageRouting.reportGateway(config.gatewayEnabled, ImageGatewayStatus.Unavailable)
            Log.w(TAG, "image routing configuration could not be sent")
        }
    }

    /**
     * Returns a ready SDK peer for prompts, starting the engine if needed. The route is
     * process-wide (`initialize`): a changed model / effort / credential route re-initializes an
     * engine that has not opened sessions yet, or restarts an idle one, before the next prompt.
     * While any run is active (including the caller's own, when it steers a running session) the
     * old route is kept: restarting would kill those turns.
     * Throws [NoCredentialsException] (with the engine left running, so the user can sign in)
     * when there is neither an API key nor an account login.
     */
    /** The running engine's channel, without starting one (null while stopped or starting). */
    override fun sdkIfReady(): JsonRpcPeer? = sdk?.takeIf { state.value == EngineState.Ready }

    suspend fun sdk(): JsonRpcPeer = sdk(null)

    /**
     * [sdk] for a prompt of a conversation running on [route] (its own model, #53; null = the default):
     * the credential / failed-route checks apply to that route, not to the default.
     */
    suspend fun sdk(route: EngineRoute?): JsonRpcPeer = mutex.withLock {
        settings.ensureModelService()
        val st = settings.current()
        val requested = route ?: wantedRoute(st)
        if (!canRun(st, requested)) throw RouteUnavailableException(context.getString(io.github.jackwener.dsh.R.string.model_route_unavailable_body))
        val peer = sdk?.takeIf { _state.value == EngineState.Ready }?.let { peer ->
            val want = controlRoute(st)
            when {
                sessions.get().hasEngineRuns() -> {
                    if (profileFingerprint(st) != activeFingerprint)
                        throw RouteUnavailableException(context.getString(io.github.jackwener.dsh.R.string.provider_unified_pending), settingsPending = true)
                    peer
                }
                // The device time zone changed since start: a new process picks it up (when idle, like a route change).
                TimeZone.getDefault().id != startedTz -> { Log.i(TAG, "time zone changed: restarting engine"); shutdownLocked(); null }
                // The app language changed (设置 → 语言, or the system's per-app language): same, when idle.
                Locale.getDefault().toLanguageTag() != startedLocale -> { Log.i(TAG, "language changed: restarting engine"); shutdownLocked(); null }
                // The system / Wi-Fi / VPN proxy changed (#75): the engine routes by the one it started with.
                NetworkEnvironment.current(context) != startedProxy -> { Log.i(TAG, "proxy changed: restarting engine"); shutdownLocked(); null }
                // 兼容模式 / 引擎启动参数 changed (#66): Node reads its options at start.
                st.engineExtraNodeOptions != startedNodeOptions -> { Log.i(TAG, "node options changed: restarting engine"); shutdownLocked(); null }
                // Providers / keys / web search changed: only a new process reads them.
                profileFingerprint(st) != activeFingerprint -> { Log.i(TAG, "model providers changed: restarting engine"); shutdownLocked(); null }
                want == activeRoute -> peer
                !sessionsOpened -> runCatching { initialize(peer, want); peer }.getOrElse {
                    Log.w(TAG, "re-initialize failed; restarting", it); shutdownLocked(); null
                }
                else -> { Log.i(TAG, "route changed: restarting engine"); shutdownLocked(); null }
            }
        } ?: startLocked()
        syncMediaRouting(peer)
        peer
    }

    /** A ready peer for control traffic (account login, profile); never restarts a running engine. */
    suspend fun control(): JsonRpcPeer = mutex.withLock {
        sdk?.takeIf { _state.value == EngineState.Ready } ?: startLocked()
    }

    /** App scope: opening a quick panel, importing dependencies, or recreating an activity can't strand boot. */
    fun warmUp(delayBeforeMs: Long = 0): Unit = synchronized(warmUpLock) {
        if (manuallyStopped || warmUpJob?.isCompleted == false) return@synchronized
        val job = scope.launch(start = CoroutineStart.LAZY) {
            if (delayBeforeMs > 0) delay(delayBeforeMs)
            for (attempt in 0 until RestartPolicy.MAX_FAILURES) {
                if (!withContext(Dispatchers.Main.immediate) { AppVisibility.isForeground } || restarts.open) return@launch
                val retry = mutex.withLock {
                    if (!EngineKeepAlive.mayWarmUp(_state.value, restarts.open,
                            withContext(Dispatchers.Main.immediate) { AppVisibility.isForeground })) return@withLock null
                    Log.i(TAG, "foreground warm-up: starting the engine (attempt ${attempt + 1})")
                    try {
                        startLocked()
                        scheduleIdleShutdown()
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: EngineBackgroundStartException) {
                        // ProcessLifecycleOwner's foreground window can briefly outlast Activity visibility.
                        RestartPolicy.BASE_DELAY_MS
                    } catch (e: EngineStartException) {
                        Log.w(TAG, "foreground warm-up failed", e)
                        e.retryInMs
                    }
                } ?: return@launch
                delay(retry)
            }
        }
        warmUpJob = job
        job.start()
    }

    /** SessionStore is about to open (create/resume) an SDK session in the current generation. */
    override fun markSessionOpened() { sessionsOpened = true }

    private suspend fun initialize(peer: JsonRpcPeer, route: EngineRoute) {
        withTimeout(INITIALIZE_MS) {
            peer.request("initialize", buildJsonObject {
                put("cwd", File(context.filesDir, "home").path)
                put("provider", route.provider)
                put("model", route.model)
                if (route.effort.isNotEmpty()) put("reasoningEffort", route.effort)
                put("approvalRequests", true)
                putJsonObject("capabilities") { put("userQuestions", true) }
            })
        }
        activeRoute = route
        Log.i(TAG, "SDK route ${route.provider}/${route.model}/${route.effort}")
    }

    /**
     * Ask the ready engine for third-party model reasoning levels, then update settings. [wantedRoute] sends a saved
     * level only while the model offers it. Unanswered (timeout, error) keeps the stored catalog.
     */
    private suspend fun refreshReasoning(peer: JsonRpcPeer, st: io.github.jackwener.dsh.core.data.Settings) {
        val routes = st.providers.filter { it.enabled && it.models.isNotEmpty() && it.baseUrl.isNotBlank() }.flatMap { p -> p.models.map { p to it } }
        if (routes.isEmpty()) return
        val result = runCatching {
            withTimeout(10_000) {
                peer.request("android/models/reasoning", buildJsonObject {
                    putJsonArray("models") { routes.forEach { (p, m) -> addJsonObject { put("provider", p.id); put("model", m) } } }
                })
            }
        }.onFailure { Log.w(TAG, "android/models/reasoning unavailable", it) }.getOrNull() ?: return
        val catalog = ReasoningLevels.parse(result) { provider, model -> st.providers.firstOrNull { it.id == provider }?.limits?.get(model)?.reasoning }
        mutex.withLock {
            if (sdk !== peer || _state.value != EngineState.Ready) return@withLock
            val current = settings.current()
            if (st.providers != current.providers) return@withLock
            engineReasoning = catalog
            if (current.reasoningCatalog != catalog) runCatching { settings.setReasoningCatalog(catalog) }
                .onFailure { Log.w(TAG, "could not store reasoning levels", it) }
        }
    }

    private suspend fun startLocked(): JsonRpcPeer {
        manuallyStopped = false
        check(!io.github.jackwener.dsh.core.platform.AutoStart.stopped(context)) { "Application closed" }
        val t0 = SystemClock.elapsedRealtime()
        // Reserve the generation even if install, binding, or initialization fails.
        val gen = maxOf(generation, retiredGeneration) + 1
        generation = gen
        val runId = EngineRunJournal.newId()
        activeRunId = runId
        var stage = "model_service"
        _state.value = EngineState.Starting
        try {
            withContext(Dispatchers.IO) { EngineRunJournal.record(context, runId, EngineRunJournal.Phase.Starting) }
            // Reload defaults even when the Magpie process survived a Node restart.
            magpie.settings()
            val current = settings.current()
            val tModel = SystemClock.elapsedRealtime()
            stage = "binding"
            var service = bind(gen, current.engineKeepAlive)
            if (runCatching { service.isRunning() }.getOrDefault(false)) {
                // A previous :main died while :engine survived; Node runs once per process, so replace it.
                Log.w(TAG, "engine process already ran Node; replacing it")
                val dying = death
                connection?.let { runCatching { context.unbindService(it) } }
                connection = null
                killEngineProcess()
                withTimeoutOrNull(5_000) { dying?.await() }
                service = bind(gen, current.engineKeepAlive)
            }
            val tBound = SystemClock.elapsedRealtime()
            stage = "profile"
            val search = searchSettings.engineInputs()
            val keys = providerKeys(current, search.settings) + search.environment
            val patch = profilePatch(current, search.settings)
            val fingerprint = profileFingerprint(patch, keys)
            stage = "launching_child"
            val env = withContext(Dispatchers.IO) {
                writeProfilePatch(patch)
                environment(keys, current.engineExtraNodeOptions).apply { putString(EngineRunJournal.RUN_ID, runId) }
            }
            // The synchronous Binder transaction may block while the remote process unpacks or
            // launches Node. A coroutine timeout around withContext(IO) alone can't cancel it.
            val handles = awaitEngineLaunch(scope, checkNotNull(death), LAUNCH_MS,
                dispose = { descriptors -> descriptors.closeEngineDescriptors() }) { service.start(env) }
            val bridgeWriter = try {
                check(handles.size == 3) { "Invalid engine descriptors" }
                ParcelFileDescriptor.dup(handles[2].fileDescriptor)
            } catch (failure: Throwable) {
                handles.closeEngineDescriptors()
                throw failure
            }
            val sdkIn = ParcelFileDescriptor.AutoCloseOutputStream(handles[0])
            val sdkOut = ParcelFileDescriptor.AutoCloseInputStream(handles[1])
            val bridgeFd = handles[2]
            val peer = JsonRpcPeer("sdk", sdkOut, sdkIn, scope,
                onRequest = { m, p -> sessions.get().onServerRequest(m, p, gen, this) },
                onNotification = { m, p -> if (m.startsWith("account.")) account.get().onNotification(m, p) else sessions.get().onNotification(m, p, gen) },
                onClosed = { onEngineGone(gen) })
            val bridgePeer = JsonRpcPeer("bridge",
                ParcelFileDescriptor.AutoCloseInputStream(bridgeFd),
                ParcelFileDescriptor.AutoCloseOutputStream(bridgeWriter),
                scope,
                onRequest = { m, p -> when (m) {
                    "extensions/magpie" -> magpie.chatPlugin(p)
                    else -> capabilities.get().onBridgeRequest(m, p)
                } },
                onNotification = { m, p -> if (m == "budget/exceeded") sessions.get().onBudgetExceeded(p) else capabilities.get().onBridgeNotification(m, p) },
                onClosed = {})
            sdk = peer; bridge = bridgePeer
            capabilities.get().attach(bridgePeer)
            peer.start(); bridgePeer.start()
            sessionsOpened = false
            // Use the stored account state and model metadata to initialize. Refresh both after startup.
            engineReasoning = null
            val tBooted = SystemClock.elapsedRealtime()
            stage = "initializing_sdk"
            initialize(peer, controlRoute(current))
            activeFingerprint = fingerprint
            bridgePeer.notify("budget/update", buildJsonObject {
                if (current.sessionTokenLimit > 0) put("sessionTokenLimit", current.sessionTokenLimit)
                if (current.dailyTokenLimit > 0) put("dailyTokenLimit", current.dailyTokenLimit)
            })
            // Register tools before the first session can observe Ready.
            syncMediaRouting(peer)
            startupMillis = SystemClock.elapsedRealtime() - t0
            synchronized(this) {
                check(death?.isCompleted != true && !peer.closed.isCompleted && !bridgePeer.closed.isCompleted) {
                    "engine disconnected during startup"
                }
                EngineMetrics.shared.recordStartup(gen, startupMillis)
                _state.value = EngineState.Ready
            }
            scope.launch(Dispatchers.IO) { EngineRunJournal.record(context, runId, EngineRunJournal.Phase.Ready) }
            Log.i(TAG, "engine gen $gen ready in ${startupMillis}ms (model service ${tModel - t0}, bind ${tBound - tModel}, process launch ${tBooted - tBound}, initialize ${SystemClock.elapsedRealtime() - tBooted})")
            scope.launch {
                val view = runCatching { withTimeout(5_000) { peer.request("account/state") } }
                    .onFailure { Log.w(TAG, "account/state unavailable", it) }.getOrNull()
                if (view != null) mutex.withLock {
                    if (sdk === peer && _state.value == EngineState.Ready) account.get().onEngineView(view)
                }
            }
            scope.launch { refreshReasoning(peer, current) }
            // Account-backed models may arrive after the initial local catalog.
            scope.launch {
                for (wait in listOf(750L, 2000L, 5000L)) {
                    delay(wait)
                    if (sdk !== peer) break
                    if (magpie.catalogPending) {
                        try { magpie.ensureCatalog() }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { continue }
                    }
                    mutex.withLock {
                        if (sdk !== peer) return@launch
                        syncMediaRouting(peer)
                    }
                    if (!magpie.catalogPending && appliedImageRouting != null && appliedVideoEnabled == magpie.videoEnabled) break
                }
            }
            scope.launch { delay(RestartPolicy.STABLE_MS); if (generation == gen && sdk === peer) restarts.recordHealthy() }
            return peer
        } catch (e: Exception) {
            Log.e(TAG, "engine start failed", e)
            if (e is EngineBackgroundStartException) {
                EngineRunJournal.record(context, runId, EngineRunJournal.Phase.StartFailed, "background_start_denied")
                teardown(gen)
                throw e
            }
            // Cancelled callers leave no half-started peer and do not open the crash breaker.
            if (e is CancellationException && e !is TimeoutCancellationException) {
                withContext(NonCancellable) {
                    EngineRunJournal.record(context, runId, EngineRunJournal.Phase.StopRequested, "startup_cancelled")
                    teardown(gen)
                    killEngineProcess()
                }
                throw e
            }
            val retryInMs = restarts.recordFailure()
            val detail = withContext(NonCancellable) {
                val reason = if (e is TimeoutCancellationException) "startup_timeout:$stage" else "startup_error:$stage"
                EngineRunJournal.record(context, runId, EngineRunJournal.Phase.StartFailed, reason)
                // Bind and SDK initialization already have their own deadlines; don't report
                // those as launch timeouts or leave the previous generation alive.
                engineLogTail().also { teardown(gen); killEngineProcess() }
            }
            val message = if (e is TimeoutCancellationException) "Engine startup timed out ($stage)" else e.message ?: e.javaClass.simpleName
            _state.value = EngineState.Failed(listOfNotNull(message, detail).joinToString("\n"))
            throw EngineStartException(message, detail, e, retryInMs)
        }
    }

    private fun engineLogTail(): String? = runCatching {
        EngineDiagnostics.logTail(context, 600)
    }.getOrNull()

    /** Give an idle engine [IDLE_MS] in the background; ProcessLifecycleOwner restarts the timer on exit. */
    override fun scheduleIdleShutdown() {
        cancelIdleShutdown()
        if (AppVisibility.isForeground) return
        idleJob = scope.launch {
            delay(IDLE_MS)
            mutex.withLock {
                if (_state.value != EngineState.Ready || imageRouting.settings.value.gatewayEnabled) return@withLock
                if (!EngineKeepAlive.mayStopWhenIdle(settings.current().engineKeepAlive, sessions.get().hasRunning(null),
                        account.get().busy, AppVisibility.isForeground)) return@withLock
                Log.i(TAG, "background idle: stopping the engine")
                shutdownLocked()
            }
        }
    }

    /**
     * 引擎常驻 ([EngineKeepAlive]): starts the engine when the setting is on and it is not running
     * (app start, boot, app update, the setting turned on, after a stop or an unexpected exit).
     * Nothing while the crash-loop breaker is open; then (or with the setting off) a [restored]
     * service, one Android re-created without an engine in it, is stopped instead.
     */
    fun keepAlive(restored: Boolean = false) {
        scope.launch {
            val s = _state.value
            if (s != EngineState.Stopped && s !is EngineState.Failed) return@launch
            if (!mayStartAutomatically() || (!settings.current().engineKeepAlive && !imageRouting.settings.value.gatewayEnabled) || restarts.open) {
                // Under the lock: a start in progress must not lose its service.
                if (restored) mutex.withLock { if (_state.value == EngineState.Stopped && connection == null) context.stopService(Intent(context, EngineService::class.java)) }
                return@launch
            }
            Log.i(TAG, "keep-alive: starting the engine")
            for (attempt in 1..RestartPolicy.MAX_FAILURES) {
                try {
                    control()
                    return@launch
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: EngineStartException) {
                    Log.w(TAG, "keep-alive start failed ($attempt)", failure)
                    val retry = failure.retryInMs ?: return@launch
                    if (attempt == RestartPolicy.MAX_FAILURES) return@launch
                    delay(retry)
                    if (restarts.open || !mayStartAutomatically() ||
                        (!settings.current().engineKeepAlive && !imageRouting.settings.value.gatewayEnabled)) return@launch
                } catch (failure: Exception) {
                    Log.w(TAG, "keep-alive unavailable", failure)
                    return@launch
                }
            }
        }
    }

    private suspend fun mayStartAutomatically() = withContext(Dispatchers.Main.immediate) {
        !manuallyStopped && !io.github.jackwener.dsh.core.platform.AutoStart.stopped(context) && (AppVisibility.isForeground || io.github.jackwener.dsh.core.platform.AutoStart.allowed(context))
    }

    /** The 引擎常驻 switch: on starts the engine now; off lets it stop after the usual idle time. */
    suspend fun setKeepAlive(on: Boolean) {
        mutex.withLock {
            settings.setEngineKeepAlive(on)
            if (_state.value == EngineState.Ready && connection != null) {
                // Refresh Android's restart mode for the existing service, not the engine child.
                // EngineService still checks the user's system-level auto-start consent.
                val intent = Intent(context, EngineService::class.java)
                    .putExtra(EngineKeepAlive.EXTRA_KEEP_ALIVE, on)
                try {
                    context.startForegroundService(intent)
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "Could not update the running engine service restart mode", e)
                }
            }
            if (on) idleJob?.cancel() else if (_state.value == EngineState.Ready) scheduleIdleShutdown()
        }
        if (on) keepAlive()
    }

    override fun cancelIdleShutdown() { idleJob?.cancel() }

    /** Hard stop: the SDK has no cancel method, so stopping a turn means stopping the process. */
    suspend fun stopAfterExit() = mutex.withLock {
        if (io.github.jackwener.dsh.core.platform.AutoStart.stopped(context)) {
            warmUpJob?.cancel()
            if (connection != null) shutdownLocked()
            else context.stopService(Intent(context, EngineService::class.java))
        }
    }

    override suspend fun stop() { mutex.withLock { shutdownLocked() }; keepAlive(); warmUp() }

    // Pause automatic startup until the next explicit start or conversation.
    suspend fun stopManually() = mutex.withLock {
        manuallyStopped = true
        warmUpJob?.cancel()
        shutdownLocked()
    }

    /** Doctor's explicit restart can try once even after automatic recovery hit the crash limit. */
    fun restartInForeground() {
        manuallyStopped = false
        if (!restarts.open) { warmUp(); return }
        scope.launch {
            mutex.withLock {
                if (!EngineKeepAlive.mayWarmUp(_state.value, breakerOpen = false,
                        foreground = withContext(Dispatchers.Main.immediate) { AppVisibility.isForeground })) return@withLock
                try {
                    startLocked()
                    scheduleIdleShutdown()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "explicit engine restart failed", e)
                }
            }
        }
    }

    /** Shares the prompt/start lock. Busy local turns keep their current engine until they end. */
    internal suspend fun applyPendingEngineUpdate(onApplying: () -> Unit): Boolean = mutex.withLock {
        if (sessions.get().hasRunning(null)) return@withLock false
        onApplying()
        // No rollback: stop the old child before replacing and deleting its package.
        val dying = death
        shutdownLocked()
        killEngineProcess()
        withTimeoutOrNull(5_000) { dying?.await() }
        withContext(Dispatchers.IO) { io.github.jackwener.dsh.core.update.EngineUpdates(context).activate() }
        startLocked()
        scheduleIdleShutdown()
        true
    }

    /** Give the native engine a chance to exit and close its pipes before falling back to a forced stop. */
    private suspend fun shutdownLocked() = withContext(NonCancellable) {
        expectedExit = generation
        val peer = sdk
        withContext(Dispatchers.IO) {
            EngineRunJournal.record(context, activeRunId, EngineRunJournal.Phase.StopRequested, "requested_shutdown")
        }
        val retiring = death
        val id = activeRunId
        runCatching { withTimeout(3_000) { peer?.request("shutdown") } }
        val exited = peer != null && retiring != null && withTimeoutOrNull(3_000) { retiring.await(); true } == true
        teardown(generation)
        if (peer != null && !exited) killEngineProcess()
        if (exited) withContext(Dispatchers.IO) {
            if (EngineRunJournal.exitCode(context, id) == null) {
                EngineRunJournal.record(context, id, EngineRunJournal.Phase.ChildExited, "requested_shutdown_completed")
            }
        }
    }

    /** Last resort for a wedged `:engine` process (Node can start only once per process). */
    private fun killEngineProcess() {
        val am = context.getSystemService(android.app.ActivityManager::class.java)
        am.runningAppProcesses?.filter { it.processName == context.packageName + ":engine" }?.forEach {
            Log.w(TAG, "killing engine process ${it.pid}")
            android.os.Process.killProcess(it.pid)
        }
    }

    fun notifyCapabilitiesChanged() {
        scope.launch { runCatching { bridge?.notify("capability/changed") } }
    }

    /**
     * The `:engine` process of [gen] went away unexpectedly. Three signals report it (the SDK
     * pipe's EOF, the binder death link, onServiceDisconnected) on different threads; only the
     * first counts, so one crash is one RestartPolicy failure and one onEngineLost.
     */
    private fun onEngineGone(gen: Int) {
        val peer: JsonRpcPeer
        val retryInMs: Long?
        val runId: String?
        var wasReady = false
        synchronized(this) {
            peer = sdk ?: return
            if (gen != generation || gen == expectedExit ||
                (_state.value != EngineState.Ready && _state.value != EngineState.Starting)) return
            wasReady = _state.value == EngineState.Ready
            runId = activeRunId
            Log.w(TAG, "engine gen $gen channel closed during ${if (wasReady) "run" else "startup"}")
            teardown(gen)
            // A startup failure is reported by startLocked, which owns the timeout and
            // RestartPolicy entry. Only an already-ready engine is an unexpected runtime loss.
            retryInMs = if (wasReady) restarts.recordFailure() else null
        }
        scope.launch {
            // A binder-death signal can beat the pipe's EOF: let the dead channel's buffered tail
            // (events the process wrote before it died) reach SessionStore before the loss does.
            withTimeoutOrNull(2_000) { peer.closed.await() }
            val exitCode = withContext(Dispatchers.IO) {
                EngineRunJournal.exitCode(context, runId).also {
                    if (it == null) EngineRunJournal.record(context, runId, EngineRunJournal.Phase.TransportLost, "sdk_connection_closed")
                }
            }
            if (wasReady) {
                sessions.get().onEngineLost(gen, retryInMs, localExitCode = exitCode)
                // Foreground prewarming also recovers an idle engine when persistent service is disabled.
                if (retryInMs != null) scope.launch { delay(retryInMs); warmUp(); keepAlive() }
            }
            delay(2_000) // let the system record the exit reason
            collectExits()
        }
    }

    /** Count actual exit timestamps across restarts, preserving an explicit user choice. */
    suspend fun collectExits() {
        val recent = withContext(Dispatchers.IO) {
            EngineDiagnostics.collectExitInfo(context)
            EngineDiagnostics.recentNativeCrashes(context, System.currentTimeMillis())
        }
        if (recent < JIT_CRASHES) return
        val st = settings.current()
        if (st.engineJitless != null || st.engineJitlessOn) return
        Log.w(TAG, "$recent native engine crashes: enabling compatibility mode")
        settings.setEngineJitlessAuto(System.currentTimeMillis())
    }

    private fun teardown(retire: Int) {
        retiredGeneration = maxOf(retiredGeneration, retire)
        // Every request this generation is still serving (approval cards, device tool calls, unlock
        // waits) is void now: cancel them so nothing acts later or answers into a dead pipe (EngineCalls).
        val cause = EngineCallCancelled("engine generation $retire ended")
        sdk?.cancelRequests(cause); bridge?.cancelRequests(cause)
        sdk = null; bridge = null
        activeRunId = null
        appliedImageRouting = null
        appliedVideoEnabled = null
        _imageTool.value = null
        _videoTool.value = null
        imageRouting.reportGateway(true, ImageGatewayStatus.Unavailable)
        imageRouting.reportGateway(false, ImageGatewayStatus.Off)
        activeRoute = null
        account.get().onEngineStopped()
        capabilities.get().detach()
        connection?.let { runCatching { context.unbindService(it) } }
        connection = null
        context.stopService(Intent(context, EngineService::class.java))
        _state.value = EngineState.Stopped
    }

    private suspend fun bind(gen: Int, keepAlive: Boolean): IEngineService {
        val deferred = CompletableDeferred<IEngineService>()
        val died = CompletableDeferred<Unit>().also { death = it }
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder) {
                runCatching { binder.linkToDeath({ died.complete(Unit); if (death === died) onEngineGone(gen) }, 0) }
                    .onSuccess { deferred.complete(IEngineService.Stub.asInterface(binder)) }
                    .onFailure { died.complete(Unit); deferred.completeExceptionally(it) }
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                died.complete(Unit)
                deferred.completeExceptionally(IllegalStateException("engine service disconnected"))
                if (death === died) onEngineGone(gen)
            }
            override fun onBindingDied(name: ComponentName?) {
                died.complete(Unit)
                deferred.completeExceptionally(IllegalStateException("engine binding died"))
                if (death === died) onEngineGone(gen)
            }
            override fun onNullBinding(name: ComponentName?) {
                deferred.completeExceptionally(IllegalStateException("engine service has no binder"))
            }
        }
        val intent = Intent(context, EngineService::class.java)
        try {
            // The extra picks the service's restart mode (EngineKeepAlive.startMode); bindService ignores it.
            context.startForegroundService(Intent(intent).putExtra(EngineKeepAlive.EXTRA_KEEP_ALIVE, keepAlive))
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException (API 31+) extends IllegalStateException; older
            // releases throw a plain IllegalStateException for background starts.
            death = null
            throw EngineBackgroundStartException(e)
        }
        // No BIND_AUTO_CREATE: the started (START_NOT_STICKY) service alone keeps :engine alive. An
        // auto-create binding makes ActivityManager schedule its own restart of a crashed service
        // (1 s, then ×4 per crash, ≥10 s apart); while that restart is pending every new
        // startForegroundService/bindService waits for it, which delayed AC8 recovery by 10–25 s.
        // Restarts are RestartPolicy's job, so a crash must leave nothing scheduled in the system.
        // 引擎常驻 is the exception: there the service is START_STICKY, so Android re-creates it even
        // when :main is gone too (EngineService then asks :main to start Node again).
        check(context.bindService(intent, conn, Context.BIND_IMPORTANT)) { "bind failed" }
        connection = conn
        return withTimeout(20_000) { deferred.await() }
    }

    /**
     * The app's settings layer (PLUGINS-CONTRACT §1): `$DSH_HOME/android/app-layer.patch.yml`, which the engine entry
     * passes to dsh as a `--patch` overlay above every other layer. The profile's own `cordis.patch.yml` belongs to dsh
     * (plugin manager, config editor). Written atomically, only when it changed.
     */
    private fun writeProfilePatch(text: String) {
        val dir = File(context.filesDir, "dsh-home/android").apply { mkdirs() }
        val f = File(dir, "app-layer.patch.yml")
        if (f.exists() && f.readText() == text) return
        val tmp = File(dir, "app-layer.patch.yml.tmp")
        tmp.writeText(text)
        check(tmp.renameTo(f)) { "could not write ${f.path}" }
    }

    private fun environment(providerKeys: Map<String, String>, extraNodeOptions: String) = Bundle().apply {
        startedNodeOptions = extraNodeOptions
        startedTz = TimeZone.getDefault().id
        startedLocale = Locale.getDefault().toLanguageTag()
        startedProxy = NetworkEnvironment.current(context)
        val files = context.filesDir
        putString("DSH_HOME", File(files, "dsh-home").path)
        putString("HOME", File(files, "home").path)
        putString("TMPDIR", File(context.cacheDir, "tmp").path)
        putString("DSH_MAGPIE_ONLY", "1")
        putString("DSH_VIDEO_ENABLED", if (magpie.videoEnabled) "1" else "0")
        providerKeys.forEach { (env, key) -> putString(env, key) }
        putString("DSH_ANDROID_PACKAGE", context.packageName)
        putString("DSH_ANDROID_LOCALE", startedLocale)
        // Node otherwise runs in UTC (local time for the model, daily budget at local midnight).
        // DSH_ANDROID_TZ lets the bundle's preload re-apply it where AT_SECURE makes Node drop TZ.
        putString("TZ", startedTz)
        putString("DSH_ANDROID_TZ", startedTz)
        putString("NODE_OPTIONS", "--max-old-space-size=768")
        // Engine-only V8 flags go into argv, outside the environment inherited by child processes.
        if (extraNodeOptions.isNotBlank()) putString(EngineRuntimeEnv.EXTRA_OPTIONS_ENV, extraNodeOptions)
        putString("DSH_TELEMETRY_DISABLED", "1")
        putString("NARB_DISABLE_NATIVE_CACHE", "1")
        io.github.jackwener.dsh.core.extensions.SafeModeRequest.take(context, restarts.open)?.let { putString(io.github.jackwener.dsh.core.extensions.SafeModeRequest.ENV, it) }
    }

    private fun Array<out ParcelFileDescriptor>.closeEngineDescriptors() {
        for (descriptor in this) runCatching { descriptor.close() }
    }

    private companion object {
        const val TAG = "EngineManager"
        const val IDLE_MS = 5 * 60_000L
        const val INITIALIZE_MS = 45_000L
        // Includes APK engine extraction on first launch after an update.
        const val LAUNCH_MS = 120_000L
        /** Native crashes within RestartPolicy.WINDOW_MS that turn 兼容模式 on (#66: they come in bursts of 2–3 at a start). */
        const val JIT_CRASHES = 2
    }
}
