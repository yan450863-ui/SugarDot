package io.github.jackwener.dsh.core.data

import io.github.jackwener.dsh.core.engine.EngineRuntimeEnv
import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.extensions.McpServer
import io.github.jackwener.dsh.core.extensions.RegistryMode
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.provider.ModelChoice
import io.github.jackwener.dsh.core.provider.ModelReasoning
import io.github.jackwener.dsh.core.provider.ReasoningLevels
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.isRetiredLocalPreset
import io.github.jackwener.dsh.core.provider.normalizeBaseUrl
import io.github.jackwener.dsh.core.provider.resolveChoice
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import io.github.jackwener.dsh.core.magpie.MagpieGateway
import io.github.jackwener.dsh.core.magpie.UNAVAILABLE_MODEL
import io.github.jackwener.dsh.core.magpie.UNAVAILABLE_PROVIDER
import io.github.jackwener.dsh.core.magpie.retiredMagpieRoute
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

private val Context.store by preferencesDataStore("settings", produceMigrations = { listOf(SettingsRepository.RetiredRoutes) })

enum class ThemeMode { System, Light, Dark }

/** dsh "繁忙时的发送行为". */
enum class BusySend { Queue, Steer }

/**
 * Reasoning effort ids accepted by the DeepSeek adapter (`packages/llm/llm-deepseek/src/model-info.ts`).
 * DeepSeek only; third-party models offer the levels the engine reports for them (ModelReasoning.kt).
 */
enum class Effort(val id: String, val label: String) {
    Off("off", "Off"), Low("low", "Low"), High("high", "High"), Max("max", "Max");
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: High }
}

// Older versions removed the flag for fixed choices but persisted their route.
internal fun followsRecentModel(flag: Boolean?, provider: String?, model: String?): Boolean =
    flag ?: (provider == null && model == null)

enum class VisualMode { Simple, Smart, Rich }

data class VisualPreferences(
    val mode: VisualMode = VisualMode.Smart,
    val images: Boolean = true,
    val generate: Boolean = false,
    val widgets: Boolean = true,
)

enum class SubagentMode { Off, Smart }

data class Settings(
    /** Selected route: "" = DeepSeek (key or account), else a third-party provider's route id ([providers]). */
    val provider: String = "",
    val model: String = DEFAULT_MODEL,
    val effort: Effort = Effort.High,
    /** Device tool groups the user switched off (everything else is offered to the agent). */
    val disabledGroups: Set<ToolGroup> = emptySet(),
    /** Apps whose notifications DSH must not read (default: none — every app is readable). */
    val notificationBlocked: Set<String> = emptySet(),
    val floatingBall: Boolean = false,
    /** 操作时显示状态: the ball's status capsule, and the border while the agent operates the user's screen. */
    val ballStatus: Boolean = true,
    val visuals: VisualPreferences = VisualPreferences(),
    val taskIsland: Boolean = false,
    val dailyTokenLimit: Long = 0,
    val sessionTokenLimit: Long = 0,
    val theme: ThemeMode = ThemeMode.System,
    val busySend: BusySend = BusySend.Queue,
    val defaultPreset: PermissionPreset = PermissionPreset.Default,
    /** 允许其他 App 调用: whether the exported RUN_TASK entry accepts tasks from other apps. Off by default. */
    val allowExternalApps: Boolean = false,
    /** 唤起助手时直接语音输入: the assistant gesture opens the quick panel already listening. */
    /** 在后台屏操作 App: with Shizuku, apps the agent opens run on its own virtual screen (AgentScreen). */
    val agentScreen: Boolean = true,
    /** 任务结束后自动总结经验: after a turn that worked in an app, one short model call distills App 经验 notes. */
    val reflectExperience: Boolean = true,
    /** Third-party OpenAI-compatible providers (keys live in SecretStore, never here). */
    val providers: List<ProviderConfig> = emptyList(),
    val deepSeekProvider: ProviderConfig? = null,
    val deepSeekAuth: String = "auto",
    /** Third-party 推理强度 per route + model ([ReasoningLevels.key] → level id); absent = the model's default. */
    val reasoningChoices: Map<String, String> = emptyMap(),
    /** Each third-party model's levels as the engine last reported them (refreshed at every engine start). */
    val reasoningCatalog: Map<String, ModelReasoning> = emptyMap(),
    /** 插件下载源 (设置 → 扩展): read by the engine's plugin-manager row at start. */
    val pluginRegistry: RegistryMode = RegistryMode.Auto,
    val pluginRegistryCustom: String = "",
    /** MCP servers (设置 → 扩展 → MCP 服务); header values live in SecretStore. */
    val mcpServers: List<McpServer> = emptyList(),
    /** Plugin updates found by the last check: the 扩展 entry's badge. */
    val extUpdateBadge: Int = 0,
    /** Release reminder when the app enters the foreground. */
    val autoUpdateCheck: Boolean = true,
    val patchUpdateReminder: Boolean = true,
    /** 自动生成对话标题 (#89): a model names a conversation after its first reply; off = it keeps dsh's title from its first words. */
    val functionPlans: Map<String, String> = emptyMap(),
    val sessionSubagents: Map<String, String> = emptyMap(),
    val lastForcedSubagents: Map<String, String> = emptyMap(),
    val subagentMode: SubagentMode = SubagentMode.Off,
    val subagentLimit: Int = 3,
    val autoTitle: Boolean = true,
    /** 标题模型 (#89): "" = DeepSeek, else a provider's route id; null = the conversation's own model. */
    val titleProvider: String? = null,
    val titleModel: String? = null,
    /** 推理等级 of the title call (#89, SessionTitles): null = the lowest level. */
    val titleEffort: String? = null,
    /** Summary target for context compaction: null follows the conversation, "" is DeepSeek. */
    val compactionProvider: String? = null,
    val compactionModel: String? = null,
    /** Extra flags passed only to the embedded engine at startup. */
    val engineNodeOptions: String = "",
    /** Compatibility mode. Keep the existing preference keys across upgrades. Null means automatic. */
    val engineJitless: Boolean? = null,
    /** When the app turned 兼容模式 on by itself (epoch ms; 0 = it has not). */
    val engineJitlessAutoAt: Long = 0,
    /** 引擎常驻 (#52): the engine stays up (foreground service) instead of stopping when idle. */
    val engineKeepAlive: Boolean = true,
    /** A plugin ran a background session (heartbeat, bot) at some point: 设置 → 扩展 may suggest [engineKeepAlive]. */
    val pluginBackgroundSeen: Boolean = false,
    val followLastConversationModel: Boolean = true,
    val lastConversationProvider: String? = null,
    val lastConversationModel: String? = null,
    val setupSkipped: Boolean = false,
) {
    val hasChatProviders get() = providers.any { it.enabled && it.models.any(String::isNotBlank) }
    val enabledGroups: Set<ToolGroup> get() = ToolGroup.entries.toSet() - disabledGroups
    internal val decodedPlans by lazy { functionPlans.mapValues { FunctionPlan.decode(it.value) } }
    /** The effective selection (falls back to DeepSeek when the provider/model is gone or disabled). */
    val choice: ModelChoice get() = if (provider == UNAVAILABLE_PROVIDER || retiredMagpieRoute(provider, model)) {
        ModelChoice(null, UNAVAILABLE_MODEL)
    } else if (io.github.jackwener.dsh.BuildConfig.HAS_MAGPIE) {
        if (provider.isEmpty() || providers.any { it.id == provider && it.enabled && model in it.models })
            resolveChoice(provider, model, providers)
        else ModelChoice(null, model)
    } else resolveChoice(provider, model, providers)

    /** The selected third-party model's reasoning selector (null for DeepSeek, or while unknown). */
    val reasoning: ModelReasoning? get() = choice.provider?.let { ReasoningLevels.of(it, choice.model, reasoningCatalog) }
    /** The saved 推理强度 of the selected third-party model, null = its default. */
    val reasoningChoice: String? get() = choice.provider?.let { reasoningChoices[ReasoningLevels.key(it.id, choice.model)] }
    /** The level the selected third-party route sends: the saved one while the model offers it, else none. */
    val reasoningEffort: String? get() = ReasoningLevels.effective(reasoning, reasoningChoice)
    /** 兼容模式 in effect: the user's choice, else whether repeated native crashes turned it on (#66). */
    val engineJitlessOn: Boolean get() = engineJitless ?: (engineJitlessAutoAt > 0)
    val engineExtraNodeOptions: String get() = (EngineRuntimeEnv.parseExtraNodeOptions(engineNodeOptions) +
        EngineRuntimeEnv.COMPAT_OPTIONS.takeIf { engineJitlessOn }.orEmpty()).joinToString(" ")

    companion object { const val DEFAULT_MODEL = "deepseek-flash" }
}

private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
private val providerList = ListSerializer(ProviderConfig.serializer())
private val mcpList = ListSerializer(McpServer.serializer())
private val choiceMap = MapSerializer(String.serializer(), String.serializer())
private val catalogMap = MapSerializer(String.serializer(), ModelReasoning.serializer())

@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val magpie: MagpieGateway,
    private val beta: io.github.jackwener.dsh.core.extensions.BetaAccess,
) {
    internal constructor(context: Context) : this(context, MagpieGateway(context, SecretStore(context)),
        io.github.jackwener.dsh.core.extensions.BetaAccess(context, SecretStore(context)))

    internal fun betaEnvironment() = beta.environment()

    private val magpieStartup = if (io.github.jackwener.dsh.BuildConfig.HAS_MAGPIE) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { ensureModelService() }
        }
    } else null
    private object K {
        val setupSkipped = booleanPreferencesKey("setup_skipped")
        val provider = stringPreferencesKey("provider")
        val providers = stringPreferencesKey("providers_json")
        val deepSeekProvider = stringPreferencesKey("deepseek_provider_json")
        val deepSeekAuth = stringPreferencesKey("deepseek_auth")
        val model = stringPreferencesKey("model")
        val followLastConversationModel = booleanPreferencesKey("follow_last_conversation_model")
        val lastConversationProvider = stringPreferencesKey("last_conversation_provider")
        val lastConversationModel = stringPreferencesKey("last_conversation_model")
        val effort = stringPreferencesKey("effort")
        val disabledGroups = stringSetPreferencesKey("disabled_groups")
        val notifBlocked = stringSetPreferencesKey("notif_blocked")
        val ball = booleanPreferencesKey("floating_ball")
        val ballStatus = booleanPreferencesKey("ball_status")
        val visualMode = stringPreferencesKey("visual_mode")
        val visualImages = booleanPreferencesKey("visual_images")
        val visualGenerate = booleanPreferencesKey("visual_generate")
        val visualWidgets = booleanPreferencesKey("visual_widgets")
        val taskIsland = booleanPreferencesKey("task_island")
        val dailyTokens = longPreferencesKey("daily_tokens")
        val sessionTokens = longPreferencesKey("session_tokens")
        val theme = stringPreferencesKey("theme")
        val busySend = stringPreferencesKey("busy_send")
        val preset = stringPreferencesKey("default_preset")
        val externalApps = booleanPreferencesKey("allow_external_apps")
        val agentScreen = booleanPreferencesKey("agent_screen")
        val reflect = booleanPreferencesKey("reflect_experience")
        val pluginRegistry = stringPreferencesKey("plugin_registry_mode")
        val pluginRegistryCustom = stringPreferencesKey("plugin_registry_custom")
        val mcpServers = stringPreferencesKey("mcp_servers_json")
        val extUpdateBadge = intPreferencesKey("ext_update_badge")
        val autoUpdateCheck = booleanPreferencesKey("auto_update_check")
        val patchUpdateReminder = booleanPreferencesKey("patch_update_reminder")
        val functionPlans = stringPreferencesKey("function_plans")
        val sessionSubagents = stringPreferencesKey("session_subagents")
        val lastForcedSubagents = stringPreferencesKey("last_forced_subagents")
        val subagentMode = stringPreferencesKey("subagent_mode")
        val subagentLimit = intPreferencesKey("subagent_limit")
        val compatibilityVersion = intPreferencesKey("engine_compatibility_version")
        val autoTitle = booleanPreferencesKey("auto_title")
        val titleProvider = stringPreferencesKey("title_provider")
        val titleModel = stringPreferencesKey("title_model")
        val titleEffort = stringPreferencesKey("title_effort")
        val compactionProvider = stringPreferencesKey("compaction_provider")
        val compactionModel = stringPreferencesKey("compaction_model")
        val engineKeepAlive = booleanPreferencesKey("engine_keep_alive")
        val engineNodeOptions = stringPreferencesKey("engine_node_options")
        val engineJitless = booleanPreferencesKey("engine_jitless")
        val engineJitlessAutoAt = longPreferencesKey("engine_jitless_auto_at")
        val pluginBackgroundSeen = booleanPreferencesKey("plugin_background_seen")
        val reasoningChoices = stringPreferencesKey("reasoning_choices_json")
        val reasoningCatalog = stringPreferencesKey("reasoning_catalog_json")
    }

    internal object RetiredRoutes : DataMigration<Preferences> {
        override suspend fun shouldMigrate(currentData: Preferences): Boolean = with(currentData) {
            listOf(K.provider, K.model, K.lastConversationProvider, K.lastConversationModel, K.titleProvider,
                K.titleModel, K.compactionProvider, K.compactionModel, K.providers, K.functionPlans,
                K.sessionSubagents, K.reasoningChoices, K.reasoningCatalog).any { this[it]?.contains("group") == true }
        }

        override suspend fun migrate(currentData: Preferences): Preferences = currentData.toMutablePreferences().also(::clean)
        override suspend fun cleanUp() = Unit

        fun clean(prefs: MutablePreferences) {
            // Clearing either field means “follow default” or native DeepSeek. Keep an explicit
            // unavailable selection until a user chooses a replacement instead.
            for ((owner, model) in listOf(K.provider to K.model, K.lastConversationProvider to K.lastConversationModel,
                K.titleProvider to K.titleModel, K.compactionProvider to K.compactionModel)) {
                if (retiredMagpieRoute(prefs[owner], prefs[model])) {
                    prefs[owner] = UNAVAILABLE_PROVIDER
                    prefs[model] = UNAVAILABLE_MODEL
                }
            }
            // Keep unknown fields from other versions when removing a historical provider.
            prefs[K.providers]?.let { raw ->
                val saved = runCatching { json.parseToJsonElement(raw) as JsonArray }.getOrNull() ?: return@let
                val direct = saved.mapNotNull { row ->
                    if (row !is JsonObject) return@mapNotNull row
                    val id = (row["id"] as? JsonPrimitive)?.content ?: return@mapNotNull row
                    if (retiredMagpieRoute(id)) return@mapNotNull null
                    val models = row["models"] as? JsonArray ?: return@mapNotNull row
                    val kept = models.filterNot { retiredMagpieRoute(id, (it as? JsonPrimitive)?.content) }
                    if (kept.size == models.size) row else JsonObject(row + ("models" to JsonArray(kept)))
                }
                if (direct != saved) prefs[K.providers] = JsonArray(direct).toString()
            }
            val plans = decodeChoices(prefs[K.functionPlans])
            val kept = plans.mapValues { (_, raw) ->
                val plan = FunctionPlan.decode(raw) ?: return@mapValues raw
                plan.withoutRetiredRoutes().takeIf { it != plan }?.encode() ?: raw
            }
            if (kept != plans) prefs[K.functionPlans] = json.encodeToString(choiceMap, kept)
            val overrides = decodeChoices(prefs[K.sessionSubagents])
            // An absent override inherits the global model. An unregistered vendor instead fails
            // resolution for this subagent only, leaving the parent chat and other sessions usable.
            val safe = overrides.mapValues { (_, model) ->
                if (retiredMagpieRoute(null, model)) "@unavailable/$UNAVAILABLE_MODEL" else model
            }
            if (safe != overrides) prefs[K.sessionSubagents] = json.encodeToString(choiceMap, safe)
            for (key in listOf(K.reasoningChoices, K.reasoningCatalog)) {
                val raw = prefs[key] ?: continue
                val values = runCatching { json.parseToJsonElement(raw) as JsonObject }.getOrNull() ?: continue
                val remaining = values.filterKeys { !it.startsWith("magpie-core-group/") }
                if (remaining.size != values.size) prefs[key] = JsonObject(remaining).toString()
            }
        }
    }

    internal suspend fun ensureModelService() = magpie.ensureCatalog()

    private fun Preferences.themeMode() = ThemeMode.entries.firstOrNull { it.name == this[K.theme] } ?: ThemeMode.System
    internal val theme = context.store.data.map { it.themeMode() }.distinctUntilChanged()

    val settings: Flow<Settings> = if (!io.github.jackwener.dsh.BuildConfig.HAS_MAGPIE) {
        combine(context.store.data, beta.inactive) { prefs, inactive ->
            val saved = prefs.toSettings()
            saved.copy(providers = saved.providers.filterNot(ProviderConfig::isRetiredLocalPreset) + listOfNotNull(beta.provider(inactive))).applyFunctionPlans()
        }
    } else {
        combine(context.store.data, magpie.catalog.onStart { magpieStartup?.join() }, beta.inactive) { prefs, native, inactive ->
            prefs.toSettings().copy(providers = native + listOfNotNull(beta.provider(inactive))).applyFunctionPlans()
        }
    }

    suspend fun current(): Settings = settings.first()
    internal suspend fun exportPreferences() = io.github.jackwener.dsh.core.backup.PreferencesBackup.capture(context.store.data.first())
    internal suspend fun restorePreferences(saved: List<io.github.jackwener.dsh.core.backup.SavedPreference>) {
        context.store.edit {
            io.github.jackwener.dsh.core.backup.PreferencesBackup.apply(it, saved)
            RetiredRoutes.clean(it)
        }
    }

    // Permission updates must not wait for the model catalog to connect or load.
    internal val defaultPermissions: Flow<PermissionPreset> =
        context.store.data.map { PermissionPreset.of(it[K.preset]) }.distinctUntilChanged()

    internal suspend fun defaultPermission(): PermissionPreset = defaultPermissions.first()

    private fun Preferences.toSettings() = Settings(
        setupSkipped = this[K.setupSkipped] ?: false,
        provider = this[K.provider] ?: "",
        providers = this[K.providers]?.let { runCatching { json.decodeFromString(providerList, it) }.getOrNull() } ?: emptyList(),
        deepSeekProvider = this[K.deepSeekProvider]?.let { runCatching { json.decodeFromString(ProviderConfig.serializer(), it) }.getOrNull() },
        deepSeekAuth = this[K.deepSeekAuth]?.takeIf { it in setOf("auto", "key", "account") } ?: "auto",
        model = this[K.model] ?: Settings.DEFAULT_MODEL,
        followLastConversationModel = followsRecentModel(this[K.followLastConversationModel], this[K.provider], this[K.model]),
        lastConversationProvider = this[K.lastConversationProvider],
        lastConversationModel = this[K.lastConversationModel],
        effort = Effort.of(this[K.effort]),
        reasoningChoices = decodeChoices(this[K.reasoningChoices]),
        reasoningCatalog = this[K.reasoningCatalog]?.let { runCatching { json.decodeFromString(catalogMap, it) }.getOrNull() } ?: emptyMap(),
        disabledGroups = this[K.disabledGroups]?.mapNotNull(ToolGroup::of)?.toSet() ?: emptySet(),
        notificationBlocked = this[K.notifBlocked] ?: emptySet(),
        floatingBall = this[K.ball] ?: false,
        ballStatus = this[K.ballStatus] ?: true,
        visuals = VisualPreferences(VisualMode.entries.find { it.name == this[K.visualMode] } ?: VisualMode.Smart,
            this[K.visualImages] ?: true, this[K.visualGenerate] ?: false, this[K.visualWidgets] ?: true),
        taskIsland = this[K.taskIsland] ?: false,
        dailyTokenLimit = this[K.dailyTokens] ?: 0,
        sessionTokenLimit = this[K.sessionTokens] ?: 0,
        theme = themeMode(),
        busySend = this[K.busySend]?.let { v -> BusySend.entries.firstOrNull { it.name == v } } ?: BusySend.Queue,
        defaultPreset = PermissionPreset.of(this[K.preset]),
        allowExternalApps = this[K.externalApps] ?: false,
        agentScreen = this[K.agentScreen] ?: true,
        reflectExperience = this[K.reflect] ?: true,
        pluginRegistry = RegistryMode.of(this[K.pluginRegistry]),
        pluginRegistryCustom = this[K.pluginRegistryCustom] ?: "",
        mcpServers = decodeMcp(this[K.mcpServers]),
        extUpdateBadge = this[K.extUpdateBadge] ?: 0,
        autoUpdateCheck = this[K.autoUpdateCheck] ?: true,
        patchUpdateReminder = this[K.patchUpdateReminder] ?: this[K.autoUpdateCheck] ?: true,
        functionPlans = decodeChoices(this[K.functionPlans]),
        sessionSubagents = decodeChoices(this[K.sessionSubagents]),
        lastForcedSubagents = decodeChoices(this[K.lastForcedSubagents]),
        subagentMode = SubagentMode.entries.firstOrNull { it.name == this[K.subagentMode] } ?: SubagentMode.Off,
        subagentLimit = (this[K.subagentLimit] ?: 3).coerceIn(1, 8),
        autoTitle = this[K.autoTitle] ?: true,
        titleProvider = this[K.titleProvider],
        titleModel = this[K.titleModel],
        titleEffort = this[K.titleEffort],
        compactionProvider = this[K.compactionProvider],
        compactionModel = this[K.compactionModel],
        engineKeepAlive = this[K.engineKeepAlive] ?: true,
        engineNodeOptions = this[K.engineNodeOptions] ?: "",
        engineJitless = this[K.engineJitless].takeIf { this[K.compatibilityVersion] == io.github.jackwener.dsh.BuildConfig.VERSION_CODE },
        engineJitlessAutoAt = this[K.engineJitlessAutoAt].takeIf { this[K.compatibilityVersion] == io.github.jackwener.dsh.BuildConfig.VERSION_CODE } ?: 0,
        pluginBackgroundSeen = this[K.pluginBackgroundSeen] ?: false,
    )

    internal suspend fun setSubagentPolicy(mode: SubagentMode? = null, limit: Int? = null) = context.store.edit { prefs ->
        mode?.let { prefs[K.subagentMode] = it.name }
        limit?.let { prefs[K.subagentLimit] = it.coerceIn(1, 8) }
    }

    internal suspend fun setSessionSubagent(sessionId: String, model: String?) = context.store.edit { prefs ->
        require(!retiredMagpieRoute(null, model))
        val saved = decodeChoices(prefs[K.sessionSubagents])
        val next = if (model == null) saved - sessionId else saved + (sessionId to model)
        val history = decodeChoices(prefs[K.lastForcedSubagents])
        val forced = when (model) {
            null -> history - sessionId
            MODEL_DECIDES -> saved[sessionId]?.takeUnless { it == MODEL_DECIDES }
                ?.let { history + (sessionId to it) } ?: history
            else -> history + (sessionId to model)
        }
        if (history != forced) prefs[K.lastForcedSubagents] = json.encodeToString(choiceMap, forced)
        if (next != saved) prefs[K.sessionSubagents] = json.encodeToString(choiceMap, next)
    }

    internal suspend fun saveFunction(kind: String, plan: FunctionPlan, effort: String?) = context.store.edit { prefs ->
        val old = decodeChoices(prefs[K.functionPlans])
        if (kind == "title") {
            prefs[K.autoTitle] = plan.enabled
            if (effort == null) prefs.remove(K.titleEffort) else prefs[K.titleEffort] = effort
        }
        prefs[K.functionPlans] = json.encodeToString(choiceMap, old + (kind to plan.withoutRetiredRoutes().encode()))
    }

    internal suspend fun skipSetup() = context.store.edit { it[K.setupSkipped] = true }

    internal suspend fun saveSetupModel(provider: String, model: String) = context.store.edit {
        if (provider.isEmpty()) it[K.deepSeekAuth] = "account"
        it[K.provider] = provider
        it[K.model] = model
        it[K.lastConversationProvider] = provider
        it[K.lastConversationModel] = model
        it[K.followLastConversationModel] = true
        it[K.functionPlans] = json.encodeToString(choiceMap, decodeChoices(it[K.functionPlans]) - "chat")
        it.remove(K.setupSkipped)
    }

    /** [provider] "" = DeepSeek. */
    suspend fun setModel(provider: String, model: String, selectFixed: Boolean = true) = context.store.edit {
        if (!selectFixed) {
            it[K.followLastConversationModel] = followsRecentModel(it[K.followLastConversationModel], it[K.provider], it[K.model])
        }
        it[K.provider] = provider
        it[K.model] = model
        if (selectFixed) {
            it[K.followLastConversationModel] = false
            it[K.functionPlans] = json.encodeToString(choiceMap, decodeChoices(it[K.functionPlans]) - "chat")
        }
    }

    suspend fun followLastModel() = context.store.edit {
        it[K.followLastConversationModel] = true
        it[K.functionPlans] = json.encodeToString(choiceMap, decodeChoices(it[K.functionPlans]) - "chat")
    }

    suspend fun rememberConversationModel(provider: String, model: String) = context.store.edit {
        it[K.lastConversationProvider] = provider
        it[K.lastConversationModel] = model
    }
    suspend fun setDeepSeekAuth(auth: String) {
        require(auth in setOf("auto", "key", "account"))
        context.store.edit { it[K.deepSeekAuth] = auth }
    }
    suspend fun saveDeepSeekProvider(provider: ProviderConfig) = context.store.edit {
        require(provider.id == io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK)
        it[K.deepSeekProvider] = json.encodeToString(ProviderConfig.serializer(), provider)
    }
    suspend fun updateDeepSeekProvider(transform: (ProviderConfig?) -> ProviderConfig) = context.store.edit {
        val current = it[K.deepSeekProvider]?.let { text -> runCatching { json.decodeFromString(ProviderConfig.serializer(), text) }.getOrNull() }
        val next = transform(current)
        require(next.id == io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK)
        it[K.deepSeekProvider] = json.encodeToString(ProviderConfig.serializer(), next)
    }
    suspend fun saveProvider(p: ProviderConfig) = context.store.edit {
        require(!retiredMagpieRoute(p.id) && p.models.none { retiredMagpieRoute(p.id, it) })
        val cur = it[K.providers]?.let { s -> runCatching { json.decodeFromString(providerList, s) }.getOrNull() } ?: emptyList()
        val previous = cur.firstOrNull { c -> c.id == p.id }
        if (previous == null || !sameProviderEndpoint(previous.baseUrl, p.baseUrl)) it.clearCompactionSelection(p.id)
        val next = if (cur.any { c -> c.id == p.id }) cur.map { c -> if (c.id == p.id) p else c } else cur + p
        it[K.providers] = json.encodeToString(providerList, next)
    }
    /** Read-modify-write of one stored provider (no-op when it is gone), e.g. recording a test result. */
    suspend fun updateProvider(id: String, transform: (ProviderConfig) -> ProviderConfig) = context.store.edit {
        val cur = it[K.providers]?.let { s -> runCatching { json.decodeFromString(providerList, s) }.getOrNull() } ?: return@edit
        val previous = cur.firstOrNull { c -> c.id == id } ?: return@edit
        val next = transform(previous)
        require(!retiredMagpieRoute(next.id) && next.models.none { retiredMagpieRoute(next.id, it) })
        if (next.id != id || !sameProviderEndpoint(previous.baseUrl, next.baseUrl)) it.clearCompactionSelection(id)
        it[K.providers] = json.encodeToString(providerList, cur.map { c -> if (c.id == id) next else c })
    }
    suspend fun deleteProvider(id: String) = context.store.edit {
        val cur = it[K.providers]?.let { s -> runCatching { json.decodeFromString(providerList, s) }.getOrNull() } ?: emptyList()
        it[K.providers] = json.encodeToString(providerList, cur.filter { c -> c.id != id })
        if (it[K.provider] == id) { it[K.provider] = ""; it[K.model] = Settings.DEFAULT_MODEL }
        it.clearCompactionSelection(id)
        // A later provider may get the same route id: it starts from its models' defaults.
        it[K.reasoningChoices] = json.encodeToString(choiceMap, decodeChoices(it[K.reasoningChoices]).filterKeys { k -> !k.startsWith("$id/") })
    }

    private fun MutablePreferences.clearCompactionSelection(provider: String) {
        if (this[K.compactionProvider] != provider) return
        remove(K.compactionProvider)
        remove(K.compactionModel)
    }

    /** Changing the address requires opting in to share future summaries with the new endpoint. */
    private fun sameProviderEndpoint(before: String, after: String): Boolean {
        val old = normalizeBaseUrl(before)
        val new = normalizeBaseUrl(after)
        if (old == new) return true
        val a = runCatching { URI(old) }.getOrNull() ?: return false
        val b = runCatching { URI(new) }.getOrNull() ?: return false
        if (a.host == null || b.host == null || !a.scheme.equals(b.scheme, true)) return false
        fun URI.effectivePort() = if (port >= 0) port else when {
            scheme.equals("https", true) -> 443
            scheme.equals("http", true) -> 80
            else -> -1
        }
        return a.host.equals(b.host, true) && a.effectivePort() == b.effectivePort() && a.rawPath == b.rawPath &&
            a.rawUserInfo == b.rawUserInfo && a.rawQuery == b.rawQuery && a.rawFragment == b.rawFragment
    }
    suspend fun setEffort(effort: Effort) = context.store.edit { it[K.effort] = effort.id }
    /** 推理强度 of one third-party model; [level] null = the model's default. */
    suspend fun setReasoningChoice(provider: String, model: String, level: String?) = context.store.edit {
        it[K.reasoningChoices] = json.encodeToString(choiceMap, withChoice(decodeChoices(it[K.reasoningChoices]), provider, model, level))
    }
    suspend fun setReasoningCatalog(catalog: Map<String, ModelReasoning>) = context.store.edit { it[K.reasoningCatalog] = json.encodeToString(catalogMap, catalog) }
    suspend fun setGroupEnabled(group: ToolGroup, enabled: Boolean) = context.store.edit {
        val cur = it[K.disabledGroups] ?: emptySet()
        it[K.disabledGroups] = if (enabled) cur - group.id else cur + group.id
    }
    suspend fun setNotificationBlocked(apps: Set<String>) = context.store.edit { it[K.notifBlocked] = apps }
    suspend fun setFloatingBall(on: Boolean) = context.store.edit { it[K.ball] = on }
    suspend fun setVisuals(mode: VisualMode?, images: Boolean?, widgets: Boolean?, generate: Boolean?) = context.store.edit { prefs ->
        mode?.let { prefs[K.visualMode] = it.name }
        images?.let { prefs[K.visualImages] = it }
        generate?.let { prefs[K.visualGenerate] = it }
        widgets?.let { prefs[K.visualWidgets] = it }
    }
    suspend fun setTaskIsland(on: Boolean) = context.store.edit { it[K.taskIsland] = on }
    suspend fun setBallStatus(on: Boolean) = context.store.edit { it[K.ballStatus] = on }
    suspend fun setLimits(daily: Long, session: Long) = context.store.edit {
        it[K.dailyTokens] = daily; it[K.sessionTokens] = session
    }
    suspend fun setTheme(mode: ThemeMode) = context.changeSkin(skipDamaged = true) { it.current.copy(mode = mode) }
    suspend fun setBusySend(v: BusySend) = context.store.edit { it[K.busySend] = v.name }
    suspend fun setDefaultPreset(p: PermissionPreset) = context.store.edit { it[K.preset] = p.id }
    suspend fun setAllowExternalApps(on: Boolean) = context.store.edit { it[K.externalApps] = on }
    suspend fun setAgentScreen(on: Boolean) = context.store.edit { it[K.agentScreen] = on }
    suspend fun setReflectExperience(on: Boolean) = context.store.edit { it[K.reflect] = on }
    suspend fun setAutoUpdateCheck(on: Boolean) = context.store.edit {
        if (it[K.patchUpdateReminder] == null) it[K.patchUpdateReminder] = it[K.autoUpdateCheck] ?: true
        it[K.autoUpdateCheck] = on
    }

    suspend fun setPatchUpdateReminder(on: Boolean) = context.store.edit { it[K.patchUpdateReminder] = on }
    suspend fun setAutoTitle(on: Boolean) = context.store.edit { it[K.autoTitle] = on }
    /** null [model] = follow the conversation's model. Levels differ per model: 推理等级 starts over at the lowest. */
    suspend fun setTitleModel(provider: String?, model: String?) = context.store.edit {
        it[K.functionPlans] = json.encodeToString(choiceMap, decodeChoices(it[K.functionPlans]) - "title")
        if (provider == null || model == null) { it.remove(K.titleProvider); it.remove(K.titleModel) } else { it[K.titleProvider] = provider; it[K.titleModel] = model }
        it.remove(K.titleEffort)
    }
    /** null = the lowest level. */
    suspend fun setTitleEffort(effort: String?) = context.store.edit { if (effort == null) it.remove(K.titleEffort) else it[K.titleEffort] = effort }
    suspend fun setCompactionModel(provider: String?, model: String?) = context.store.edit {
        it[K.functionPlans] = json.encodeToString(choiceMap, decodeChoices(it[K.functionPlans]) - "compress")
        if (provider == null || model.isNullOrBlank()) {
            it.remove(K.compactionProvider)
            it.remove(K.compactionModel)
        } else {
            it[K.compactionProvider] = provider
            it[K.compactionModel] = model
        }
    }
    suspend fun setEngineKeepAlive(on: Boolean) = context.store.edit { it[K.engineKeepAlive] = on }
    suspend fun setEngineNodeOptions(raw: String) = context.store.edit { it[K.engineNodeOptions] = raw.trim() }
    /** The user's 兼容模式 choice; it also ends an automatic one. */
    suspend fun setEngineJitless(on: Boolean) = context.store.edit {
        it[K.compatibilityVersion] = io.github.jackwener.dsh.BuildConfig.VERSION_CODE
        it[K.engineJitless] = on
        it.remove(K.engineJitlessAutoAt)
    }
    /** Repeated native crashes turned 兼容模式 on (only while the user has not chosen). */
    suspend fun setEngineJitlessAuto(at: Long) = context.store.edit {
        if (it[K.compatibilityVersion] != io.github.jackwener.dsh.BuildConfig.VERSION_CODE) {
            it.remove(K.engineJitless)
            it[K.compatibilityVersion] = io.github.jackwener.dsh.BuildConfig.VERSION_CODE
        }
        if (it[K.engineJitless] == null) it[K.engineJitlessAutoAt] = at
    }
    suspend fun setPluginBackgroundSeen() = context.store.edit { it[K.pluginBackgroundSeen] = true }

    // ── 扩展 ──
    suspend fun setPluginRegistry(mode: RegistryMode, custom: String) = context.store.edit {
        it[K.pluginRegistry] = mode.id; it[K.pluginRegistryCustom] = custom.trim()
    }
    suspend fun setExtUpdateBadge(n: Int) = context.store.edit { it[K.extUpdateBadge] = n }
    /** Adds or replaces the MCP server with [s]'s id. */
    suspend fun saveMcpServer(s: McpServer) = context.store.edit {
        val cur = decodeMcp(it[K.mcpServers])
        val next = if (cur.any { c -> c.id == s.id }) cur.map { c -> if (c.id == s.id) s else c } else cur + s
        it[K.mcpServers] = json.encodeToString(mcpList, next)
    }
    suspend fun updateMcpServer(id: String, transform: (McpServer) -> McpServer) = context.store.edit {
        it[K.mcpServers] = json.encodeToString(mcpList, decodeMcp(it[K.mcpServers]).map { c -> if (c.id == id) transform(c) else c })
    }
    suspend fun deleteMcpServer(id: String) = context.store.edit {
        it[K.mcpServers] = json.encodeToString(mcpList, decodeMcp(it[K.mcpServers]).filter { c -> c.id != id })
    }
}

internal fun decodeChoices(raw: String?): Map<String, String> =
    raw?.let { runCatching { json.decodeFromString(choiceMap, it) }.getOrNull() } ?: emptyMap()

/** [choices] with [provider] + [model] set to [level] (null removes it: the model's default). */
internal fun withChoice(choices: Map<String, String>, provider: String, model: String, level: String?): Map<String, String> {
    val k = ReasoningLevels.key(provider, model)
    return if (level == null) choices - k else choices + (k to level)
}

internal fun decodeMcp(raw: String?): List<McpServer> =
    raw?.let { runCatching { json.decodeFromString(mcpList, it) }.getOrNull() } ?: emptyList()

private val skinKey = stringPreferencesKey("themeLibraryV3")
private val legacyModeKey = stringPreferencesKey("theme")
private fun String?.asMode() = ThemeMode.entries.firstOrNull { it.name == this } ?: ThemeMode.System

internal fun Context.skinBooks() = store.data.map { it[skinKey] to it[legacyModeKey] }.distinctUntilChanged()
    .map { (raw, mode) -> ThemeLibrary.load(raw, mode.asMode()).takeUnless { it.recovered } }

internal suspend fun Context.changeSkin(skipDamaged: Boolean = false, select: (ThemeLibrary) -> Skin) =
    updateSkinBook(skipDamaged) { it.applied(select(it)) }

internal suspend fun Context.updateSkinBook(skipDamaged: Boolean = false, update: (ThemeLibrary) -> ThemeLibrary) {
    store.edit { prefs ->
        val before = ThemeLibrary.load(prefs[skinKey], prefs[legacyModeKey].asMode())
        if (before.recovered && skipDamaged) return@edit
        check(!before.recovered)
        val after = update(before)
        prefs[skinKey] = kotlinx.serialization.json.Json.encodeToString(ThemeLibrary.serializer(), after)
        prefs[legacyModeKey] = after.current.mode.name
    }
}
