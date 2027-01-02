package io.github.jackwener.dsh.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.size
import androidx.compose.ui.text.style.TextOverflow
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.pressable
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.ChoiceStrip
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DRadioButton
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.SettingsRowIcon
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.engine.LinuxDependencyMissingException
import io.github.jackwener.dsh.core.magpie.MagpieGateway
import io.github.jackwener.dsh.core.magpie.MagpieStartupException
import io.github.jackwener.dsh.core.magpie.magpieJson
import io.github.jackwener.dsh.core.magpie.magpieModelLimits
import io.github.jackwener.dsh.core.magpie.withMagpieListing
import io.github.jackwener.dsh.core.provider.ModelLimits
import io.github.jackwener.dsh.core.provider.presetOf
import io.github.jackwener.dsh.nav.MagpieRoute
import io.github.jackwener.dsh.nav.MagpiePluginRoute
import io.github.jackwener.dsh.nav.Route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject

internal fun JSONObject.strings(name: String): List<String> = optJSONArray(name)?.let { items ->
    List(items.length()) { items.getString(it) }
}.orEmpty()

internal fun JSONObject.rows(key: String): List<JSONObject> = optJSONArray(key)?.let { items ->
    List(items.length()) { items.getJSONObject(it) }
}.orEmpty()

internal fun JSONObject.isMagpiePluginProvider(): Boolean = optBoolean("plugin")

private const val WORKBUDDY_PLUGIN_PACKAGE = "@magpie-community/opencode-workbuddy-auth"
private val WORKBUDDY_PROVIDER_IDS = setOf("workbuddy", "workbuddy-ai")

internal fun JSONObject.isWorkBuddyPluginProvider(): Boolean = isMagpiePluginProvider() && (
    optString("id") in WORKBUDDY_PROVIDER_IDS || optString("name").contains("WorkBuddy", ignoreCase = true)
)

internal data class MagpieProviderRow(
    val id: String,
    val name: String,
    val icon: String,
    val iconData: String,
    val enabled: Boolean,
    val plugin: Boolean,
    val models: List<String>,
    val enabledModels: List<String>,
    val providerIds: List<String>,
    val searchNames: List<String>,
    val partial: Boolean = false,
    val host: String = "",
    val keyCount: Int? = null,
    val activeKeyId: String = "",
) {
    fun matches(term: String): Boolean {
        val query = term.trim()
        return query.isEmpty() || name.contains(query, true) || host.contains(query, true) ||
            searchNames.any { it.contains(query, true) } || models.any { it.contains(query, true) }
    }
}

/** Plugin accounts can publish their models only in the picker catalog. Never save these as manual picks. */
internal fun magpieProviderRows(vendors: List<JSONObject>, entries: List<JSONObject> = emptyList()): List<MagpieProviderRow> {
    val rows = mutableListOf<MagpieProviderRow>()
    val nonAccounts = vendors.filterNot { it.optBoolean("account") }
    val pluginIds = nonAccounts.filter { it.isMagpiePluginProvider() && !it.optBoolean("off") }
        .map { it.optString("id") }.filter(String::isNotBlank).toSet()
    val catalog = entries.asSequence().filter { it.optString("owner") in pluginIds }
        .filter { it.optString("model").isNotBlank() }
        .groupBy({ it.optString("owner") }, { it.optString("model") })
    fun JSONObject.displayModels(field: String): List<String> {
        val configured = strings(field)
        if (configured.isNotEmpty() || !isMagpiePluginProvider() || optBoolean("off")) return configured
        return catalog[optString("id")].orEmpty().distinct()
    }
    var workBuddyAdded = false
    nonAccounts.forEach { item ->
        if (item.isWorkBuddyPluginProvider()) {
            if (workBuddyAdded) return@forEach
            val workBuddy = nonAccounts.filter { it.isWorkBuddyPluginProvider() }
            rows += MagpieProviderRow(
                id = WORKBUDDY_PLUGIN_PACKAGE,
                name = "WorkBuddy",
                icon = workBuddy.asSequence().map { it.optString("icon") }.firstOrNull(String::isNotBlank)
                    ?: "workbuddy-color",
                iconData = workBuddy.asSequence().map { it.optString("iconData") }.firstOrNull(String::isNotBlank).orEmpty(),
                enabled = workBuddy.any { !it.optBoolean("off") },
                partial = workBuddy.any { it.optBoolean("off") } && workBuddy.any { !it.optBoolean("off") },
                plugin = true,
                models = workBuddy.flatMap { it.displayModels("models") }.distinct(),
                enabledModels = workBuddy.filterNot { it.optBoolean("off") }.flatMap { it.displayModels("enabledModels") }.distinct(),
                providerIds = workBuddy.map { it.optString("id") }.filter(String::isNotBlank).distinct(),
                searchNames = workBuddy.map { it.optString("name") }.filter(String::isNotBlank).distinct(),
            )
            workBuddyAdded = true
        } else {
            rows += MagpieProviderRow(
                id = item.optString("id"),
                name = item.optString("name").ifBlank { item.optString("id") },
                icon = item.optString("icon"),
                iconData = item.optString("iconData"),
                enabled = !item.optBoolean("off"),
                plugin = item.isMagpiePluginProvider(),
                models = item.displayModels("models"),
                enabledModels = item.displayModels("enabledModels"),
                providerIds = listOf(item.optString("id")),
                searchNames = listOf(item.optString("name")),
                host = serviceHost(item),
                activeKeyId = item.rows("keys").firstOrNull { it.optBoolean("active") }?.optString("id").orEmpty(),
                keyCount = if (item.isMagpiePluginProvider()) null else maxOf(item.rows("keys").size, if (item.optBoolean("hasKey")) 1 else 0),
            )
        }
    }
    return rows
}

internal data class MagpieUiState(val snapshot: JSONObject? = null, val working: Boolean = false, val loading: Boolean = false, val error: Int? = null)

@HiltViewModel
internal class MagpieSettingsViewModel @Inject constructor(
    private val gateway: MagpieGateway,
) : ViewModel() {
    private val mutable = MutableStateFlow(MagpieUiState())
    val state = mutable.asStateFlow()
    private val usage = MutableStateFlow(UsageState())
    val usageState = usage.asStateFlow()
    private var usageJob: Job? = null
    private var refreshJob: Job? = null

    fun refresh() {
        if (mutable.value.working || refreshJob?.isActive == true) return
        mutable.value = mutable.value.copy(loading = true)
        refreshJob = viewModelScope.launch {
            try {
                var snapshot = gateway.settings()
                for (wait in listOf(750L, 2000L, 5000L)) {
                    if (!snapshot.optBoolean("accountModelsPending")) break
                    mutable.value = MagpieUiState(snapshot = snapshot, loading = true)
                    delay(wait)
                    snapshot = gateway.settings()
                }
                mutable.value = MagpieUiState(snapshot = snapshot)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutable.value = mutable.value.copy(loading = false, error = errorMessage(failure))
            }
        }
    }

    suspend fun dailyUsage(range: CalendarRange, zone: java.time.ZoneId): Map<java.time.LocalDate, UsageNumbers> {
        val snapshot = gateway.usage(range.start.atStartOfDay(zone).toEpochSecond(),
            range.end.plusDays(1).atStartOfDay(zone).toEpochSecond(), "day", zone.id)
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { range.aggregate(snapshot) }
    }

    fun refreshUsage(range: UsageRange, onFailure: () -> Unit = {}) {
        usageJob?.cancel()
        usage.value = UsageState(range)
        usageJob = viewModelScope.launch {
            try {
                val snapshot = gateway.usage(range.since, range.until, range.period.bucket, range.zone.id)
                val report = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    UsageReport.parse(snapshot, range)
                }
                usage.value = UsageState(range, report)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (kotlinx.coroutines.currentCoroutineContext()[Job]?.isActive == true) {
                    usage.value = UsageState(range, error = errorMessage(failure))
                    onFailure()
                }
            }
        }
    }

    fun update(name: String, value: Any, done: () -> Unit = {}) = run(done) {
        val snapshot = checkNotNull(state.value.snapshot)
        val request = JSONObject()
        for (field in listOf("redact", "redactPersonal", "redactWords", "imageGen")) {
            request.put(field, snapshot.opt(field) ?: JSONObject.NULL)
        }
        gateway.saveSettings(request.put(name, value))
    }

    fun saveFunction(kind: String, plan: JSONObject, done: () -> Unit) = run(done) { gateway.saveFunction(kind, plan) }
    fun saveProvider(body: JSONObject, failed: (String) -> Unit, done: () -> Unit) = run(done, failed = failed) { gateway.saveProvider(body).also { serviceFeedback.remove(body.optString("id")); serviceIcons.remove(body.optString("id")) } }
    fun setProviderEnabled(id: String, enabled: Boolean) = run { gateway.setProviderEnabled(id, enabled) }
    fun setProvidersEnabled(ids: List<String>, enabled: Boolean) = run {
        ids.map { id -> gateway.setProviderEnabled(id, enabled).also { serviceFeedback.remove(id); serviceIcons.remove(id) } }.lastOrNull() ?: gateway.settings()
    }
    fun removeProvider(id: String, failed: (String) -> Unit, done: () -> Unit) = run(done, failed = failed) { gateway.removeProvider(id).also { serviceFeedback.remove(id); serviceIcons.remove(id) } }
    suspend fun keyRate(id: String): Double? = try {
        gateway.keyRate(id)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun probe(body: JSONObject) = gateway.probe(body)
    suspend fun modelFacts(ids: List<String>) = gateway.modelFacts(ids)
    suspend fun listModels(body: JSONObject) = gateway.listModels(body)
    suspend fun balance(body: JSONObject) = gateway.balance(body)

    suspend fun savedBalance(id: String): String? {
        val vendor = gateway.settings().rows("providers").firstOrNull { it.optString("id") == id } ?: return null
        val result = gateway.balance(vendor)
        return result.optString("amount").takeIf { result.optBoolean("ok") && it.isNotBlank() }
    }
    suspend fun providerIcon(body: JSONObject) = gateway.providerIcon(body)
    suspend fun preview(prompt: String) = gateway.previewImage(prompt)

    private fun errorMessage(failure: Exception) = when (failure) {
        is LinuxDependencyMissingException -> R.string.magpie_dependency_missing
        is MagpieStartupException -> R.string.magpie_start_failed
        else -> R.string.magpie_failed
    }

    private fun run(done: () -> Unit = {}, target: MutableStateFlow<MagpieUiState> = mutable,
                    failed: ((String) -> Unit)? = null, action: suspend () -> JSONObject) {
        if (target.value.working) return
        if (target === mutable) refreshJob?.cancel()
        target.value = target.value.copy(working = true, loading = false, error = null)
        viewModelScope.launch {
            val snapshot = try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                target.value = target.value.copy(working = false, error = if (failed == null) errorMessage(failure) else null)
                failed?.invoke(io.github.jackwener.dsh.core.diagnostics.Redactor.redact(failure.message.orEmpty()).take(400))
                return@launch
            }
            target.value = MagpieUiState(snapshot = snapshot)
            done()
        }
    }
}

internal enum class MagpiePageKind(val title: Int) {
    Providers(R.string.routing_provider), Provider(R.string.routing_provider),
Preview(R.string.magpie_preview),
}

@Composable
internal fun MagpieSettings(open: (Route) -> Unit, settings: SettingsViewModel, term: String, requestChatGptSignIn: Boolean = false,
                             onSignInPrompt: () -> Unit = {}, vm: MagpieSettingsViewModel = hiltViewModel()) {
    val account by settings.account.state.collectAsStateWithLifecycle()
    val config by settings.settings.collectAsStateWithLifecycle()
    val gateway by vm.state.collectAsStateWithLifecycle()
    val deepSeek = config.deepSeekProvider ?: settings.deepSeekProvider
    val official = listOf("ChatGPT", "DeepSeek").any { it.contains(term, true) }
    if (official) ServiceSection(stringResource(R.string.svc_official), listOf("ChatGPT", "DeepSeek").count { it.contains(term, true) }.toString())
    if (official || requestChatGptSignIn) MagpieAccountsCard(onChanged = vm::refresh, requestSignIn = requestChatGptSignIn, onSignInPrompt = onSignInPrompt,
        filter = term, deepSeekSignedIn = account.signedIn, deepSeek = deepSeek,
        toggleDeepSeek = { settings.setProviderEnabled(deepSeek, it) },
        snapshot = gateway.snapshot, working = gateway.working, toggleChat = vm::setProvidersEnabled,
        onAccounts = { open(io.github.jackwener.dsh.nav.ProviderRoute(id = CHATGPT_ACCOUNTS_ROUTE)) },
        onDeepSeek = { open(io.github.jackwener.dsh.nav.ProviderRoute(id = io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK)) })
    MagpieContent(vm) { snapshot, working ->
        val matches = remember(snapshot) {
            magpieProviderRows(snapshot.rows("providers"), snapshot.rows("entries"))
        }.filter { it.matches(term) }
        MagpieProviders(matches, working, vm::setProvidersEnabled, vm::keyRate) { row ->
            if (row.plugin) {
                open(MagpiePluginRoute(row.id))
            } else {
                open(MagpieRoute(MagpiePageKind.Provider.name, row.id))
            }
        }
        if (matches.isEmpty() && !official) Text(stringResource(R.string.ms_empty), color = Dsh.colors.labelSecondary)
    }
}

@Composable
internal fun ServiceHeading(label: Int) {
    Text(stringResource(label), Modifier.padding(start = 6.dp, top = 10.dp, bottom = 4.dp),
        style = DshType.xs13m, color = Dsh.colors.labelSecondary)
}

internal fun listingHint(message: String?) = when (message?.substringAfterLast(" · ")?.trim()) {
    "listing_auth" -> R.string.ms_diag_listing_auth
    "listing_address" -> R.string.ms_diag_listing_address
    "listing_proxy" -> R.string.ms_diag_listing_proxy
    "listing_dns" -> R.string.ms_diag_listing_dns
    "listing_tls" -> R.string.ms_diag_listing_tls
    "listing_rate" -> R.string.ms_diag_listing_rate
    "listing_timeout" -> R.string.ms_diag_listing_timeout
    "listing_upstream" -> R.string.ms_diag_listing_upstream
    "listing_network" -> R.string.ms_diag_listing_network
    else -> R.string.magpie_listing_failed
}

@Composable
internal fun MagpieProviders(providers: List<MagpieProviderRow>, working: Boolean,
                            setEnabled: (List<String>, Boolean) -> Unit,
                            readRate: suspend (String) -> Double?,
                            openProvider: (MagpieProviderRow) -> Unit) {
    if (providers.isEmpty()) return
    ServiceSection(stringResource(R.string.svc_third), stringResource(R.string.magpie_models_selected, providers.count { it.enabled }, providers.size))
    ServiceCard {
        providers.forEachIndexed { index, item ->
            val feedback = serviceFeedback[item.id]
            val detail = stringResource(R.string.svc_summary, item.models.size, item.enabledModels.size)
            val mark = item.iconData.ifBlank {
                item.icon.takeIf(String::isNotBlank)?.let { "builtin:$it" }
                    ?: serviceBrand(item.host)?.let { "builtin:$it" } ?: serviceIcons[item.id].orEmpty()
            }
            key(item.id, item.host, item.activeKeyId, item.enabled) {
                val rate by androidx.compose.runtime.produceState<Double?>(null) {
                    if (!item.plugin && item.activeKeyId.isNotBlank()) value = readRate(item.id)
                }
                ServiceEntry(item.name, mark, detail, index > 0,
                    if (working) null else ({ openProvider(item) }), enabled = item.enabled, connected = feedback?.connected,
                    rateLabel = serviceRateLabel(rate).orEmpty(),
                    change = { setEnabled(item.providerIds, it) })
            }
        }
    }
}

@Composable
private fun MagpieContent(vm: MagpieSettingsViewModel, content: @Composable (JSONObject, Boolean) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(vm) { vm.refresh(); onPauseOrDispose {} }
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MagpieStatus(state, vm::refresh)
        state.snapshot?.let { content(it, state.working) }
    }
}

@Composable
internal fun MagpieStatus(state: MagpieUiState, refresh: () -> Unit) {
    var showLoading by remember { mutableStateOf(false) }
    val cold = state.loading && state.snapshot == null
    LaunchedEffect(cold) {
        showLoading = false
        if (cold) { delay(300); showLoading = true }
    }
    if (state.error != null || (cold && showLoading)) {
        SettingsRow(stringResource(state.error ?: R.string.magpie_loading), divider = false,
            trailing = { if (!state.working) DButton(stringResource(R.string.magpie_refresh), refresh, variant = BtnVariant.Ghost) })
    }
}

internal fun newServiceEndpoint(preset: String?) = if (preset == "anthropic") "anthropic" else "responses"

internal fun initialServiceProtocol(initial: JSONObject, configured: Set<String>): String =
    if (configured.isEmpty() && initial.optString("id").isEmpty()) "responses" else configured.singleOrNull().orEmpty()

internal fun servicePresetDraft(id: String?): JSONObject = JSONObject().apply {
    val preset = presetOf(id) ?: return@apply
    val endpoint = newServiceEndpoint(preset.id)
    put("name", preset.name)
    put("icon", preset.builtinMark().removePrefix("builtin:"))
    put(endpoint, if (endpoint == "anthropic") preset.baseUrl.removeSuffix("/v1") else preset.baseUrl)
    put("models", JSONArray(preset.models))
    put("enabledModels", if (preset.id == "xhyapi") JSONArray(preset.models) else JSONArray())
}

@Composable
internal fun MagpiePage(
    route: MagpieRoute, back: () -> Unit, open: (Route) -> Unit,
    onProviderRemoved: () -> Unit,
    onTop: Boolean,
    vm: MagpieSettingsViewModel = hiltViewModel(),
) {
    val page = MagpiePageKind.entries.firstOrNull { it.name == route.page }
    if (page == null) {
        // A restored back stack can point to a settings page removed in an update.
        if (onTop) LaunchedEffect(route) { back() }
        return
    }
    val title = if (page != MagpiePageKind.Provider) page.title else if (route.providerId == null) R.string.provider_unified_add else R.string.ms_detail
    if (page == MagpiePageKind.Provider) {
        val feedback = rememberFeedback()
        val saved = stringResource(R.string.saved)
        val removed = stringResource(R.string.settings_provider_removed)
        val state by vm.state.collectAsStateWithLifecycle()
        LifecycleResumeEffect(vm) { vm.refresh(); onPauseOrDispose {} }
        val snapshot = state.snapshot
        val vendor = snapshot?.rows("providers")?.firstOrNull { it.optString("id") == route.providerId }
        if (snapshot != null && (route.providerId == null || vendor != null)) {
            val initial = vendor ?: remember(route.preset) {
                servicePresetDraft(route.preset)
            }
            var draftVersion by remember { mutableStateOf(0) }
            var deleting by remember(route.providerId) { mutableStateOf(false) }
            var saveDetail by remember { mutableStateOf<String?>(null) }
            val saveFailed = stringResource(R.string.sugar_settings_save_failed)
            if (deleting && vendor != null) {
                var removeDetail by remember { mutableStateOf<String?>(null) }
                val cancel = { if (!state.working) deleting = false }
                DDialog(cancel, stringResource(R.string.magpie_remove), buttons = {
                    DButton(stringResource(R.string.cancel), cancel, variant = BtnVariant.Ghost, enabled = !state.working)
                    val dialogFeedback = rememberFeedback()
                    val warning = stringResource(R.string.magpie_failed)
                    DButton(stringResource(R.string.magpie_remove), {
                        removeDetail = null
                        vm.removeProvider(vendor.getString("id"), failed = {
                            removeDetail = it.ifBlank { warning }
                            dialogFeedback.show(warning, error = true)
                        }) { deleting = false; onProviderRemoved(); feedback.show(removed) }
                    }, variant = BtnVariant.Danger, enabled = !state.working)
                }) {
                    Text(vendor.optString("name").ifBlank { vendor.getString("id") }, style = DshType.base16m)
                    removeDetail?.let { Text(it, color = Dsh.colors.error) }
                }
            }
            key(draftVersion) {
                MagpieProviderForm(initial, stringResource(title), back, onTop,
                    { body, checks ->
                        saveDetail = null
                        vm.saveProvider(body, failed = {
                            saveDetail = it.ifBlank { saveFailed }
                            feedback.show(saveFailed, error = true)
                        }) {
                            val id = body.optString("id")
                            if (id.isNotBlank() && checks.isNotEmpty()) serviceFeedback[id] = ServiceFeedback(checks = checks)
                            back()
                            feedback.show(saved)
                        }
                    },
                    vm::probe, vm::listModels, vm::modelFacts, vm::balance, state.working,
                    route.providerId?.let { { deleting = true } },
                    resetDraft = { draftVersion++ }, status = {
                        MagpieStatus(state, vm::refresh)
                        if (!deleting) saveDetail?.let { detail ->
                            Text(detail,
                                Modifier.padding(horizontal = 20.dp), style = DshType.xs13, color = Dsh.colors.error)
                        }
                    },
                    fetchIcon = vm::providerIcon,
                    snapshot = snapshot)
            }
        } else {
            SettingsPage(stringResource(title), back) {
                MagpieStatus(state, vm::refresh)
                if (snapshot != null) Text(stringResource(R.string.magpie_failed))
            }
        }
        return
    }
    val snapshotState by vm.state.collectAsStateWithLifecycle()
    SettingsPage(stringResource(title), back, actions = {
        if (page == MagpiePageKind.Providers) IconBtn(R.drawable.dsw_refresh_outline, vm::refresh,
            enabled = !snapshotState.loading && !snapshotState.working, contentDescription = stringResource(R.string.magpie_refresh))
    }) {
        MagpieContent(vm) { snapshot, working ->
            val vendors = snapshot.rows("providers")
            when (page) {
                MagpiePageKind.Providers -> MagpieProviders(magpieProviderRows(vendors, snapshot.rows("entries")), working, vm::setProvidersEnabled, vm::keyRate) { row ->
                    if (row.plugin) open(MagpiePluginRoute(row.id))
                    else open(MagpieRoute(MagpiePageKind.Provider.name, row.id))
                }
                MagpiePageKind.Provider -> Unit
                MagpiePageKind.Preview -> MagpieImagePreview(vm::preview)
            }
        }
    }
}

@Composable
internal fun magpieKeyProtocols() = listOf(
    "" to stringResource(R.string.magpie_auto),
    "chat" to "OpenAI Chat",
    "responses" to "OpenAI Responses",
    "anthropic" to "Anthropic Messages",
    "gemini" to "Google Gemini",
)

@Composable
internal fun MagpieOptions(options: List<Pair<String, String>>, selected: String, working: Boolean, select: (String) -> Unit) {
    SettingsCard {
        Column(Modifier.selectableGroup()) {
            options.forEach { (id, label) ->
                val checked = selected == id
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(checked, enabled = !working, role = Role.RadioButton) { select(id) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), style = DshType.s14,
                        color = if (checked) Dsh.colors.selectedInk else Dsh.colors.labelPrimary)
                    DRadioButton(checked, onClick = null, enabled = !working)
                }
            }
        }
    }
}

@Composable
internal fun MagpieRedactionWords(enabled: Boolean, vm: MagpieSettingsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val feedback = rememberFeedback()
    val saved = stringResource(R.string.saved)
    LaunchedEffect(enabled) { if (enabled) vm.refresh() }
    val initial = state.snapshot?.strings("redactWords")?.joinToString("\n").orEmpty()
    var value by remember(initial, enabled) { mutableStateOf(initial) }
    val editable = enabled && state.snapshot != null && !state.working && !state.loading && state.error == null
    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsRow(stringResource(R.string.magpie_words), stringResource(R.string.privacy_custom_scope), divider = false,
            leading = { SettingsRowIcon(R.drawable.dsw_list_pen_outline) },
            titleColor = if (editable) Dsh.colors.labelPrimary else Dsh.colors.labelTertiary)
        Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsField(value, { value = it }, stringResource(R.string.magpie_words_hint), enabled = editable, minLines = 2, maxLines = 5)
            DButton(stringResource(R.string.save), {
                val words = value.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
                vm.update("redactWords", JSONArray(words)) { value = words.joinToString("\n"); feedback.show(saved) }
            }, Modifier.align(Alignment.End), size = io.github.jackwener.dsh.core.designsystem.BtnSize.Sm,
                enabled = editable && value != initial)
            if (enabled) MagpieStatus(state, vm::refresh)
        }
    }
}

@Composable
internal fun MagpieProviderForm(
    initial: JSONObject, title: String, back: () -> Unit, onTop: Boolean, save: (JSONObject, Map<String, Boolean>) -> Unit,
    probe: suspend (JSONObject) -> JSONObject,
    listModels: suspend (JSONObject) -> JSONObject,
    modelFacts: suspend (List<String>) -> JSONObject,
    balance: suspend (JSONObject) -> JSONObject,
    working: Boolean,
    remove: (() -> Unit)?,
    resetDraft: () -> Unit,
    status: @Composable () -> Unit,
    fetchIcon: suspend (JSONObject) -> JSONObject,
    snapshot: JSONObject,
) {
    val feedback = rememberFeedback()
    val context = LocalContext.current
    var name by remember { mutableStateOf(initial.optString("name").ifBlank { serviceNameFromHost(serviceHost(initial)) }) }
    var nameEdited by remember { mutableStateOf(initial.optString("name").isNotBlank()) }
    var icon by remember { mutableStateOf(initial.optString("icon")) }
    var iconData by remember { mutableStateOf(initial.optString("iconData")) }
    var iconURL by remember { mutableStateOf(initial.optString("iconURL")) }
    var editingIcon by remember { mutableStateOf(false) }
    val versionName = io.github.jackwener.dsh.BuildConfig.VERSION_NAME
    val dsh = io.github.jackwener.dsh.core.provider.appUserAgent(versionName)
    val profiles = listOf("$dsh SugarDot/$versionName", dsh, snapshot.optString("codexUserAgent"))
    val originalHeaders = remember { initial.optJSONObject("headers") ?: JSONObject() }
    val originalAgent = originalHeaders.keys().asSequence().firstOrNull { it.equals("User-Agent", true) }
    val originalIndex = profiles.indexOf(originalHeaders.optString(originalAgent.orEmpty())).takeIf { originalAgent != null } ?: -1
    val ownClient = initial.optBoolean("ownClient")
    val followClient = profiles.size
    val asMagpie = followClient + 1
    var profile by remember { mutableIntStateOf(when {
        originalIndex >= 0 -> originalIndex
        ownClient -> -1
        initial.optBoolean("magpieUserAgent") -> asMagpie
        initial.optString("id").isEmpty() && originalAgent == null -> 0
        else -> followClient
    }) }
    var headers by remember { mutableStateOf(JSONObject(originalHeaders.toString()).apply {
        if (originalIndex >= 0) remove(originalAgent)
    }.toString().takeUnless { it == "{}" }.orEmpty()) }
    val original = remember { initial.rows("keys").map { k -> ServiceKey(k.getString("id"), k.optString("name"),
        k.optString("masked"), k.optString("protocol"), k.optBoolean("on")) } }
    var apiKey by remember { mutableStateOf("") }
    val keys = remember(original, apiKey) { primaryKeyDraft(original, apiKey) }
    var enabled by remember { mutableStateOf(!initial.optBoolean("off")) }

    var showProtocol by remember { mutableStateOf(false) }
    val choices = magpieKeyProtocols() + ("decide" to "System One")
    val endpoints = serviceEndpoints
    var addresses by remember { mutableStateOf(endpoints.associateWith { initial.optString(it) }) }
    val configured = addresses.filterValues(String::isNotBlank)
    var protocol by remember { mutableStateOf(initialServiceProtocol(initial, configured.keys)) }
    val autoEndpoint = remember { configured.keys.firstOrNull() ?: "responses" }
    val main = protocol.ifEmpty { autoEndpoint }
    val base = addresses.getValue(main)
    var manual by remember { mutableStateOf(initial.strings("manualModels").toSet()) }
    var missing by remember { mutableStateOf(initial.strings("missingModels").toSet()) }

    var abilities by remember { mutableStateOf(serviceAbilities(initial, snapshot)) }
    val parsedHeaders = remember(headers) { parseServiceHeaders(headers) }
    val validHeaders = parsedHeaders != null
    val agentConflict = parsedHeaders?.keys()?.asSequence()?.any { it.equals("User-Agent", true) } == true
    val requestHeaders = JSONObject(parsedHeaders?.toString() ?: "{}")
    if (!agentConflict && profile in profiles.indices && profiles[profile].isNotBlank()) {
        requestHeaders.put(if (profile == originalIndex) originalAgent ?: "User-Agent" else "User-Agent", profiles[profile])
    }
    var media by remember { mutableStateOf(initial.optString("mediaURL")) }
    var mediaApi by remember { mutableStateOf(initial.optString("mediaAPI")) }
    var modelsUrl by remember { mutableStateOf(initial.optString("modelsURL")) }
    var balanceUrl by remember { mutableStateOf(initial.optString("balanceURL")) }
    var balancePath by remember { mutableStateOf(initial.optString("balancePath")) }
    var balanceMethod by remember { mutableStateOf(initial.optString("balanceMethod")) }
    var balanceToken by remember { mutableStateOf("") }
    var detectedBalanceUrl by remember { mutableStateOf<String?>(null) }
    var models by remember { mutableStateOf(initial.strings("models").toList()) }
    var selectedModels by remember { mutableStateOf(initial.strings("enabledModels").toSet()) }
    var modelLimits by remember { mutableStateOf(initial.magpieModelLimits()) }
    var choosingModels by remember { mutableStateOf(false) }
    var confirmProbe by remember { mutableStateOf<List<String>?>(null) }
    var editingModel by remember { mutableStateOf<String?>(null) }
    var imageModels by remember { mutableStateOf(initial.strings("imageModels").joinToString("\n")) }
    val routing = initial.optString("routing")
    var mediaMenu by remember { mutableStateOf(false) }
    var pendingMessage by remember { mutableStateOf<Int?>(null) }
    val probing = pendingMessage != null
    var showProbing by remember { mutableStateOf(false) }
    var probeError by remember { mutableStateOf<String?>(null) }
    var modelError by remember { mutableStateOf<String?>(null) }
    var listingError by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    val savedId = initial.optString("id")
    var checks by remember { mutableStateOf(serviceFeedback[savedId]?.checks.orEmpty()) }
    var testing by remember { mutableStateOf(emptySet<String>()) }
    var balanceDisplay by remember { mutableStateOf<String?>(null) }
    var balanceExpanded by remember { mutableStateOf(false) }
    var balanceError by remember { mutableStateOf<String?>(null) }

    fun resetBalance() {
        balanceDisplay = null
        balanceError = null
        detectedBalanceUrl = null
    }
    fun resetChecks() {
        results = emptyList()
        checks = emptyMap()
        probeError = null
        modelError = null
        listingError = null
        resetBalance()
    }

    var pendingExit by remember { mutableStateOf<(() -> Unit)?>(null) }
    val scope = rememberCoroutineScope()
    val modelChoices = remember(models, imageModels) {
        (models + imageModels.lines().map(String::trim).filter(String::isNotBlank)).distinct()
    }
    var catalog by remember { mutableStateOf(JSONObject()) }
    LaunchedEffect(choosingModels, modelChoices) {
        if (choosingModels && modelChoices.isNotEmpty()) {
            try {
                catalog = modelFacts(modelChoices)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Keep provider facts. */ }
        }
    }
    val displayAbilities = remember(modelChoices, abilities, catalog) {
        modelChoices.associateWith { modelDefaults(abilities[it].orEmpty(), catalog.optJSONObject(it)) }
    }
    val displayLimits = remember(modelChoices, modelLimits, catalog) {
        modelChoices.associateWith { id ->
            val limit = modelLimits[id] ?: ModelLimits()
            val window = catalog.optJSONObject(id)?.optLong("context")?.takeIf { it > 0 }
            if (limit.detectedContextWindow == null && window != null) limit.copy(detectedContextWindow = window) else limit
        }
    }
    LaunchedEffect(probing) {
        if (probing) { delay(300); showProbing = true }
        else showProbing = false
    }
    val activeAddresses = addresses.mapValues { it.value.trim() }
    val host = remember(base) { runCatching { java.net.URI(base.trim()).host }.getOrNull().orEmpty() }
    val brand = serviceBrand(host)
    val oldHost = remember(initial) { serviceHost(initial) }
    val sameHost = host.equals(oldHost, true)
    val mark = iconData.ifBlank { "builtin:" + icon.ifBlank { brand.orEmpty() } }
    val needsKey = original.isNotEmpty() && apiKey.isBlank() && activeAddresses.any { (kind, url) ->
        url.isNotBlank() && url != initial.optString(kind).trim() && !sameServiceOrigin(initial.optString(kind).ifBlank { initial.optString(autoEndpoint) }, url)
    }
    fun request(saving: Boolean = false) = JSONObject()
        .put("id", initial.optString("id")).put("name", name.trim().ifBlank { serviceNameFromHost(host) }).put("base", base.trim())
        .put("icon", icon.ifBlank { brand.orEmpty() }).put("iconURL", iconURL).put("headers", requestHeaders)
        .apply {
            if (!ownClient && !agentConflict) put("magpieUserAgent", profile == asMagpie)
            activeAddresses.forEach { (id, url) -> put(id, url) }
            if (keys != original) put("keyDraft", keyDraft(original, keys))
        }
        .put("off", !enabled).put("mediaURL", media.trim()).put("mediaAPI", mediaApi)
        .put("modelsURL", modelsUrl.trim()).put("balanceURL", balanceUrl.trim()).put("balancePath", balancePath.trim())
        .put("balanceMethod", balanceMethod.trim()).put("balanceToken", balanceToken.trim())
        .put("models", JSONArray(modelChoices))
        .put("enabledModels", JSONArray(modelChoices.filter(selectedModels::contains)))
        .apply {
            if (saving) {
                val facts = JSONObject()
                abilities.forEach { (id, tags) -> if (tags.isNotEmpty() && id in modelChoices) facts.put(id, JSONArray(tags.toList())) }
                put("abilities", facts)
                val limits = JSONObject()
                modelChoices.forEach { id ->
                    modelLimits[id]?.takeUnless { it.isEmpty }?.let { limits.put(id, it.magpieJson()) }
                }
                put("modelLimits", limits)
                put("manualModels", JSONArray(manual.toList())).put("missingModels", JSONArray(missing.toList()))
            }
        }
        .put("routing", routing)
        .put("imageModels", JSONArray(imageModels.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()))

    fun query(message: Int, onFailure: (String) -> Unit, action: suspend () -> Unit) {
        if (pendingMessage != null || working) return
        pendingMessage = message
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                onFailure(io.github.jackwener.dsh.core.diagnostics.Redactor.redact(failure.message.orEmpty()).take(400))
            } finally {
                pendingMessage = null
            }
        }
    }

    val formBody = request(saving = true)
    val encodedBody = formBody.toString()
    val originalBody = remember { encodedBody }
    val unchanged = savedId.isNotBlank() && validHeaders && encodedBody == originalBody
    fun queryBalance(onFailure: () -> Unit) = query(R.string.magpie_fetching_balance, {
        onFailure()
        balanceError = it.ifBlank { context.getString(R.string.magpie_balance_unavailable) }
    }) {
        resetBalance()
        if (unchanged) serviceFeedback[savedId] = (serviceFeedback[savedId] ?: ServiceFeedback()).copy(amount = null)
        val result = balance(request())
        detectedBalanceUrl = result.optString("found").takeIf(String::isNotBlank)
        balanceDisplay = result.optString("amount").takeIf { result.optBoolean("ok") && it.isNotBlank() }
        if (balanceDisplay == null) {
            balanceError = context.getString(R.string.magpie_balance_unavailable)
            onFailure()
        }
        if (unchanged) serviceFeedback[savedId] = (serviceFeedback[savedId] ?: ServiceFeedback()).copy(amount = balanceDisplay)
    }
    val hasAddress = configured.isNotEmpty()
    val canEdit = !working && !probing
    val canQuery = canEdit && hasAddress && validHeaders && !needsKey
    val amount = balanceDisplay ?: serviceFeedback[savedId]?.amount?.takeIf { unchanged && balanceError == null }
    var savedMark by remember(savedId) { mutableStateOf(serviceIcons[savedId].orEmpty()) }
    // Background lookups use the saved endpoint only. Never send unsaved key or URL edits.
    LaunchedEffect(savedId) {
        if (savedId.isNotBlank() && enabled && hasAddress && unchanged) {
            launch {
                try {
                    val result = balance(initial)
                    val amount = result.optString("amount").takeIf { result.optBoolean("ok") && it.isNotBlank() }
                    if (amount != null) {
                        serviceFeedback[savedId] = (serviceFeedback[savedId] ?: ServiceFeedback()).copy(amount = amount)
                    }
                } catch (e: CancellationException) { throw e } catch (_: Exception) { /* keep the last result */ }
            }
            if (icon.isBlank() && brand == null && iconData.isBlank() && oldHost.isNotBlank() && savedId !in serviceIcons) {
                try {
                    val result = fetchIcon(JSONObject().put("url", "https://$oldHost").put("name", initial.optString("name")))
                    savedMark = result.optString("iconData")
                    if (savedMark.isNotBlank()) serviceIcons[savedId] = savedMark
                } catch (e: CancellationException) { throw e } catch (_: Exception) { /* use initials */ }
            }
        }
    }
    val dirty = encodedBody != originalBody || !validHeaders || initial.optString("id").isBlank() && name.isNotBlank()
    fun leave(destination: () -> Unit) {
        if (working) return
        if (dirty) pendingExit = { resetDraft(); destination() } else destination()
    }
    var scannedEndpoint by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var scanError by remember { mutableStateOf(false) }
    fun fetch() = query(R.string.magpie_fetching_models, { detail ->
        val warning = context.getString(listingHint(detail))
        listingError = listOf(warning, detail).filter(String::isNotBlank).joinToString(" · ")
        feedback.show(warning, error = true)
    }) {
        listingError = null
        val reply = listModels(request())
        val ids = reply.strings("models").filter(String::isNotBlank).distinct()
        if (ids.isEmpty()) {
            val warning = context.getString(R.string.magpie_listing_failed)
            listingError = warning
            feedback.show(warning, error = true)
            return@query
        }
        if (scannedEndpoint.isNotEmpty() && base == scannedEndpoint && models.isEmpty()) selectedModels = ids.toSet()
        missing = modelChoices.toSet() - ids.toSet() - manual
        models = (ids + modelChoices).distinct()
        modelLimits = modelLimits + reply.magpieModelLimits().mapValues { (id, facts) ->
            (modelLimits[id] ?: ModelLimits()).withMagpieListing(facts)
        }
        abilities = abilities + listedAbilities(reply)
        feedback.show(context.getString(R.string.provider_key_models, ids.size))
    }
    val shareScan = androidx.activity.compose.rememberLauncherForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { result ->
        result.contents?.let { text ->
            val invite = parseModelInvite(text)
            scanError = invite == null
            if (invite != null) {
                resetChecks()
                protocol = "chat"
                addresses = endpoints.associateWith { if (it == "chat") invite.endpoint else "" }
                name = "SugarDot · " + java.net.URI(invite.endpoint).host
                nameEdited = true
                apiKey = invite.key
                scannedEndpoint = invite.endpoint
                models = emptyList(); selectedModels = emptySet(); manual = emptySet(); missing = emptySet()
                modelsUrl = ""; media = ""; balanceUrl = ""; imageModels = ""; headers = ""
                scanning = true
            }
        }
    }
    LaunchedEffect(scanning) {
        if (scanning) { scanning = false; fetch() }
    }
    fun recordChecks(updated: Map<String, Boolean>) {
        checks = checks + updated
        testing = testing - updated.keys
        if (unchanged) serviceFeedback[savedId] = (serviceFeedback[savedId] ?: ServiceFeedback()).copy(checks = checks)
    }
    fun detect(ids: List<String>, codex: Boolean) = query(R.string.magpie_probe_running, {
        val detail = it.ifBlank { context.getString(R.string.magpie_probe_failed) }
        if (ids.isEmpty()) probeError = detail else {
            modelError = detail
            recordChecks(testing.associateWith { false })
        }
        feedback.show(context.getString(R.string.magpie_probe_failed), error = true)
        if (ids.isEmpty() && unchanged) serviceFeedback[savedId] = (serviceFeedback[savedId] ?: ServiceFeedback()).copy(connected = false)
    }) {
        if (ids.isEmpty()) probeError = null else modelError = null
        val body = request().apply {
            if (protocol.isNotEmpty() && ids.isEmpty()) {
                put("base", "")
                endpoints.filterNot { it == protocol }.forEach { put(it, "") }
            }
        }
        if (ids.isEmpty()) {
            results = emptyList()
            results = probe(body).rows("results").filter { protocol.isEmpty() || it.optString("protocol") == protocol }
            if (protocol.isEmpty()) {
                results.filter { it.optBoolean("ok") && it.optString("protocol") in endpoints && it.optString("base").isNotBlank() }
                    .forEach { addresses = addresses + (it.getString("protocol") to it.getString("base")) }
            }
            val connected = results.any { it.optBoolean("ok") }
            if (results.isEmpty()) probeError = context.getString(R.string.magpie_probe_failed)
            if (unchanged) serviceFeedback[savedId] = (serviceFeedback[savedId] ?: ServiceFeedback()).copy(connected = connected)
            feedback.show(context.getString(if (connected) R.string.conn_connected else R.string.magpie_detect_no_reply),
                error = !connected)
        } else {
            if (codex) body.put("testAs", "codex")
            testing = ids.toSet()
            for (chunk in ids.chunked(30)) {
                val reply = probe(body.put("probeEach", true).put("models", JSONArray(chunk)).put("enabledModels", JSONArray(chunk)))
                val rows = reply.rows("models")
                if (rows.isEmpty()) {
                    modelError = context.getString(R.string.magpie_probe_failed)
                    recordChecks(testing.associateWith { false })
                    break
                }
                val byId = rows.associateBy { it.optString("model") }
                recordChecks(chunk.associateWith { id -> byId[id]?.rows("results")?.any { it.optBoolean("ok") } == true })
            }
            val ok = ids.all { checks[it] == true }
            feedback.show(context.getString(if (ok) R.string.conn_connected else R.string.ms_issues), error = !ok)
        }
    }
    val message = if (showProbing && pendingMessage != R.string.magpie_fetching_balance) {
        pendingMessage?.let { stringResource(it) }
    } else null
    BackHandler(enabled = onTop && (dirty || working || choosingModels)) {
        if (choosingModels) choosingModels = false else leave(back)
    }
    val providerScroll = rememberScrollState()
    if (choosingModels) {
        ServiceModels(modelChoices, selectedModels, displayLimits, displayAbilities, imageModels.lines().map(String::trim).toSet(),
            missing, manual, message, listingError ?: modelError, canEdit, checks, testing,
            canQuery, refresh = ::fetch, test = { confirmProbe = it },
            applyChanges = { ids, chats, change ->
                modelLimits = modelLimits + chats.associateWith { id ->
                    val old = modelLimits[id] ?: ModelLimits()
                    val updated = change.context?.let { old.withRuntimeWindow(it) } ?: old
                    updated.copy(images = change.images ?: old.images)
                }
                change.enabled?.let { selectedModels = if (it) selectedModels + ids else selectedModels - ids.toSet() }
            }, back = { choosingModels = false }, select = { selectedModels = it }, edit = { editingModel = it },
            remove = { id ->
                models = models - id; selectedModels = selectedModels - id; modelLimits = modelLimits - id
                imageModels = imageModels.lines().filterNot { it.trim() == id }.joinToString("\n")
                manual = manual - id; missing = missing - id
                checks = checks - id
                abilities = abilities - id
            },
            addModel = { id ->
                models = (listOf(id) + models).distinct(); selectedModels = selectedModels + id
                manual = manual + id; missing = missing - id
            })
    } else SettingsPage(title, onBack = { leave(back) }, scroll = providerScroll, serviceStyle = true, actions = {
        remove?.let { onRemove ->
            DButton(stringResource(R.string.delete), { onRemove() }, variant = BtnVariant.Danger, enabled = canEdit)
        }
    }, footer = {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DButton(stringResource(R.string.cancel), { leave(back) }, variant = BtnVariant.Ghost, enabled = !working)
            DButton(stringResource(if (working) R.string.system_preset_saving else R.string.save),
                { save(formBody, checks) }, Modifier.weight(1f), enabled = dirty && canQuery &&
                (savedId.isNotBlank() || initial.optString("icon") != "xhyapi" || apiKey.isNotBlank()))
        }
    }) {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        status()
        val checkingBalance = pendingMessage == R.string.magpie_fetching_balance
        val canQueryBalance = (hasAddress || balanceUrl.isNotBlank()) && validHeaders && !needsKey
        val connected = results.takeIf { it.isNotEmpty() }?.any { it.optBoolean("ok") } ?: serviceFeedback[savedId]?.connected?.takeIf { unchanged }
        fun updateIcon(id: String, data: String, url: String) {
            icon = id
            iconData = data
            iconURL = url
            editingIcon = false
            feedback.show(context.getString(R.string.svc_icon_ok))
        }
        fun refreshIcon() = query(R.string.svc_checking, {
            feedback.show(context.getString(R.string.svc_icon_error), error = true)
        }) {
            val url = websiteIconAddress(iconURL.ifBlank { host })
            val result = fetchIcon(JSONObject().put("name", name).put("iconURL", url))
            updateIcon(result.getString("icon"), result.checkedIcon(context), url)
        }
        ServiceIdentity(name.ifBlank { host }, savedMark.takeIf { sameHost && icon.isBlank() && brand == null && it.isNotBlank() } ?: mark,
            enabled, canEdit, connected = connected, editIcon = { editingIcon = true },
            refreshIcon = if (iconURL.isNotBlank() || host.isNotBlank()) ::refreshIcon else null) { enabled = it }
        ServiceChip(stringResource(R.string.service_get_icon), R.drawable.dsw_refresh_outline,
            canEdit && (iconURL.isNotBlank() || host.isNotBlank())) { refreshIcon() }
        if (editingIcon) ServiceIconSheet(iconURL, name, fetchIcon, close = { editingIcon = false }, applyIcon = ::updateIcon)
        if (savedId.isEmpty() && initial.optString("icon").isBlank() && original.isEmpty()) {
            DButton("扫码连接电脑模型", {
                shareScan.launch(qrScanOptions("扫描桌面助手的模型共享码"))
            }, variant = BtnVariant.Outline, enabled = canEdit)
            if (scanError) Text("请扫描桌面助手的模型共享码", color = Dsh.colors.error)
        }
        if (base.trim().startsWith("http://", ignoreCase = true)) {
            Text(stringResource(R.string.prov_http_warning), style = DshType.xs13, color = Dsh.colors.warn)
        }
        Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ms_connection), Modifier.weight(1f), style = DshType.xs13m, color = serviceMuted)
            ServiceChip(choices.firstOrNull { it.first == protocol }?.second.orEmpty(), R.drawable.dsw_chevron_right_outline, canEdit) { showProtocol = true }
        }
        ServiceCard {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                ServiceLabeledInput(stringResource(R.string.magpie_name), name, serviceNameFromHost(host).ifBlank {
                    stringResource(R.string.routing_provider)
                }, canEdit) { nameEdited = true; name = it }
                ServiceLabeledInput(stringResource(R.string.magpie_base), base, "https://", canEdit, KeyboardType.Uri) { value ->
                    if (scannedEndpoint.isNotEmpty() && value != scannedEndpoint) { apiKey = ""; scannedEndpoint = "" }
                    resetChecks()
                    addresses = addresses + (main to value)
                    if (!nameEdited) name = serviceNameFromHost(runCatching { java.net.URI(value.trim()).host }.getOrNull().orEmpty())
                }
                val mask = original.firstOrNull { it.on }?.masked.orEmpty()
                ServiceLabeledInput(stringResource(R.string.api_key_label), apiKey, mask.ifBlank { "sk-…" }, canEdit,
                    KeyboardType.Password) { resetChecks(); apiKey = it }
                if (needsKey) Text(stringResource(R.string.svc_key_changed), style = DshType.xxs12, color = Dsh.colors.warn)
            }
        }
        message?.let { Text(it, style = DshType.xs13) }
        listingError?.let { Text(it, color = Dsh.colors.error, style = DshType.xs13) }
        probeError?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
        ServiceCard {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.heightIn(min = 48.dp).pressable({ choosingModels = true }), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DIcon(R.drawable.dsw_database_outline, size = 18.dp, tint = serviceInk)
                    Text(stringResource(R.string.ms_manage), style = DshType.s14m, color = serviceInk)
                }
                Row(Modifier.weight(1f).heightIn(min = 48.dp).pressable({ choosingModels = true }),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                    Text(stringResource(R.string.magpie_models_selected, modelChoices.count { it in selectedModels }, modelChoices.size),
                        Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = DshType.xxs12, color = serviceMuted)
                    DIcon(R.drawable.dsw_chevron_right_outline, size = 15.dp, tint = serviceMuted)
                }
            }
          SettingsDisclosure(R.string.magpie_advanced, stringResource(R.string.magpie_advanced), sheet = true) {
           Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (configured.keys.any { it != main }) Text(stringResource(R.string.svc_endpoints), style = DshType.xxs12, color = serviceMuted)
            Text(stringResource(R.string.svc_profile), style = DshType.s14m, color = Dsh.colors.labelPrimary)
            val canChoose = canEdit && validHeaders && !agentConflict
            fun selectProfile(next: Int) {
                if (profile != next) {
                    resetChecks()
                    profile = next
                }
            }
            ChoiceStrip(listOf("SugarDot", "DSH", "Codex"), if (agentConflict) -1 else profile,
                Modifier.fillMaxWidth(), compact = true, enabled = { canChoose && profiles[it].isNotBlank() },
                onSelect = ::selectProfile)
            if (!ownClient) {
                ChoiceStrip(listOf(stringResource(R.string.svc_follow_client), "Magpie"),
                    if (agentConflict) -1 else profile - followClient, Modifier.fillMaxWidth(), compact = true,
                    enabled = { canChoose }) { selectProfile(followClient + it) }
            }
            if (agentConflict || profile < 0) Text(stringResource(if (agentConflict) R.string.svc_custom else R.string.svc_unchanged),
                style = DshType.xxs12, color = Dsh.colors.labelSecondary)
            SettingsField(headers, { resetChecks(); headers = it }, stringResource(R.string.settings_custom_headers),
                minLines = 2, maxLines = 5, enabled = canEdit, isError = !validHeaders)
            if (!validHeaders) Text(stringResource(R.string.settings_headers_invalid), style = DshType.xs13, color = Dsh.colors.error)
            MagpieField(modelsUrl, { listingError = null; modelsUrl = it }, stringResource(R.string.magpie_models_url), enabled = canEdit)
            SettingsField(imageModels, { next ->
                selectedModels = selectedModels + (next.lines().map(String::trim).filter(String::isNotBlank).toSet() - modelChoices.toSet())
                imageModels = next
            }, stringResource(R.string.magpie_image_ids), enabled = canEdit, minLines = 2, maxLines = 5)
            MagpieField(media, { media = it }, stringResource(R.string.magpie_media), canEdit)
            SettingsRow(stringResource(R.string.magpie_media_api), when(mediaApi) {
                "openai" -> "OpenAI Images"
                "ark" -> stringResource(R.string.magpie_ark)
                else -> stringResource(R.string.magpie_auto)
            }, leading = { SettingsRowIcon(R.drawable.dsw_sliders_two_outline) }, dividerInset = 62.dp,
                onClick = if (canEdit) ({ mediaMenu = !mediaMenu }) else null, trailing = { Chevron(open = mediaMenu) })
            if (mediaMenu) MagpieOptions(listOf("" to stringResource(R.string.magpie_auto), "openai" to "OpenAI Images", "ark" to stringResource(R.string.magpie_ark)), mediaApi, !canEdit) { mediaApi = it; mediaMenu = false }
           }
          }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically) {
            ServiceChip(stringResource(R.string.ms_connect), R.drawable.dsw_light_outline, canQuery && base.isNotBlank()) { confirmProbe = emptyList() }
            ServiceChip(if (checkingBalance) stringResource(R.string.svc_checking) else listOfNotNull(stringResource(R.string.svc_balance), amount).joinToString(" "),
                enabled = canEdit) { balanceExpanded = true }
        }
        results.forEachIndexed { i, row -> MagpieProbeResult(row, i > 0) }
        if (balanceExpanded) ServiceSheet(stringResource(R.string.svc_balance), { balanceExpanded = false }) {
            Column(
                Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when {
                    checkingBalance -> Text(stringResource(R.string.magpie_fetching_balance), style = DshType.xs13,
                        color = Dsh.colors.labelSecondary)
                    !validHeaders -> Text(stringResource(R.string.settings_headers_invalid), style = DshType.xs13, color = Dsh.colors.error)
                    needsKey -> Text(stringResource(R.string.svc_key_changed), style = DshType.xs13, color = Dsh.colors.warn)
                    !canQueryBalance -> Text(stringResource(R.string.magpie_balance_needs_address), style = DshType.xs13,
                        color = Dsh.colors.labelSecondary)
                    balanceError != null -> Text(balanceError.orEmpty(), style = DshType.xs13, color = Dsh.colors.error)
                    amount != null -> Text(amount, style = DshType.l20, color = serviceInk)
                }
                detectedBalanceUrl?.let { SettingsRow(stringResource(R.string.magpie_balance_detected), it,
                    divider = false, leading = { SettingsRowIcon(R.drawable.dsw_link_outline) }) }
                SettingsField(balanceUrl, { resetBalance(); balanceUrl = it }, stringResource(R.string.magpie_balance_url),
                    enabled = canEdit, placeholder = stringResource(R.string.magpie_balance_auto_lookup))
                SettingsField(balancePath, { resetBalance(); balancePath = it }, stringResource(R.string.magpie_balance_path),
                    enabled = canEdit, placeholder = stringResource(R.string.magpie_balance_auto_field))
                SettingsField(balanceToken, { resetBalance(); balanceToken = it }, stringResource(R.string.magpie_balance_token),
                    enabled = canEdit, secret = true, keyboardType = KeyboardType.Password,
                    placeholder = stringResource(R.string.magpie_balance_default_key))
                Text(stringResource(R.string.magpie_balance_method), style = DshType.xs13m, color = serviceMuted)
                io.github.jackwener.dsh.core.designsystem.ChoiceStrip(listOf("GET", "POST"),
                    if (balanceMethod == "POST") 1 else 0, Modifier.fillMaxWidth(), enabled = { canEdit }) { index ->
                    val method = if (index == 1) "POST" else "GET"
                    if (method != balanceMethod.ifBlank { "GET" }) { resetBalance(); balanceMethod = method }
                }
                val balanceFeedback = rememberFeedback()
                DButton(stringResource(R.string.magpie_refresh), {
                    queryBalance { balanceFeedback.show(context.getString(R.string.settings_balance_failed), error = true) }
                }, Modifier.fillMaxWidth(),
                    variant = BtnVariant.Outline, enabled = canQueryBalance && canEdit)
            }
        }
      }
    }
    if (showProtocol) ServiceSheet(stringResource(R.string.magpie_model_protocol), { showProtocol = false }) {
        MagpieOptions(choices, protocol, canEdit.not()) { id ->
            if (id != protocol) { resetChecks(); protocol = id }
            showProtocol = false
        }
    }
    editingModel?.let { id ->
        val tags = serviceKinds(id, displayAbilities, imageModels.lines().map(String::trim).toSet(), modelLimits[id])
        val limit = modelLimits[id] ?: ModelLimits()
        val vision = ServiceAbility.Vision in tags
        MagpieModelDialog(id, limit, vision,
            defaultWindow = displayLimits[id]?.detectedContextWindow ?: io.github.jackwener.dsh.core.provider.defaultContextWindow(id),
            onClose = { editingModel = null }) {
            modelLimits = modelLimits + (id to it)
            editingModel = null
        }
    }
    confirmProbe?.let { ids ->
        var codex by remember(ids) { mutableStateOf(false) }
        val supportsCodex = listOf("chat", "responses").any { !activeAddresses[it].isNullOrBlank() } &&
            !initial.optBoolean("account") && !initial.optBoolean("plugin")
        DDialog({ confirmProbe = null }, stringResource(if (ids.isEmpty()) R.string.ms_connect else R.string.svc_test), buttons = {
            DButton(stringResource(R.string.cancel), { confirmProbe = null }, variant = BtnVariant.Ghost)
            DButton(stringResource(R.string.ms_probe), { confirmProbe = null; detect(ids, codex) }, enabled = canQuery)
        }) {
            Text(stringResource(if (ids.isEmpty()) R.string.ms_confirm_connect else R.string.ms_confirm_probe, ids.size))
            if (ids.isNotEmpty()) {
                val label = stringResource(R.string.ms_probe_codex)
                SettingsRow(label, stringResource(if (supportsCodex) R.string.ms_codex_hint else R.string.ms_codex_unavailable), divider = false, trailing = {
                    Box(Modifier.semantics { contentDescription = label }) { DSwitch(codex, { codex = it }, supportsCodex) }
                })
            }
        }
    }
    pendingExit?.takeIf { onTop }?.let { destination ->
        DDialog(onDismiss = { pendingExit = null }, title = stringResource(R.string.system_preset_unsaved), buttons = {
            DButton(stringResource(R.string.magpie_keep_editing), { pendingExit = null }, variant = BtnVariant.Ghost)
            DButton(stringResource(R.string.magpie_discard_edits), {
                pendingExit = null
                destination()
            }, variant = BtnVariant.Danger)
        }) { Text(stringResource(R.string.magpie_unsaved_body), style = DshType.s14) }
    }

}

@Composable
internal fun probeSummary(row: JSONObject): String {
    val status = row.optInt("status")
    val ok = row.optBoolean("ok")
    return when {
        ok -> stringResource(R.string.magpie_detect_ok)
        status in 200..299 -> stringResource(R.string.magpie_probe_stream_unverified)
        status == 401 || status == 403 -> stringResource(R.string.magpie_probe_refused, status)
        status != 0 -> "HTTP $status"
        else -> stringResource(when (row.optString("reason")) {
            "no_endpoint" -> R.string.magpie_model_protocol_missing_endpoint
            "no_model" -> R.string.magpie_probe_no_model
            "no_key" -> R.string.magpie_probe_no_key
            "key_model_mismatch" -> R.string.magpie_probe_key_model
            "unsupported_model" -> R.string.magpie_probe_wrong_model
            "not_started" -> R.string.magpie_probe_not_started
            "codex_unavailable" -> R.string.ms_codex_unavailable
            else -> R.string.magpie_probe_no_response
        })
    }
}

@Composable
internal fun MagpieProbeResult(row: JSONObject, divider: Boolean) {
    val ok = row.optBoolean("ok")
    val result = probeSummary(row)
    val protocol = when (val name = row.optString("protocol")) {
        "chat" -> "Chat Completions"
        "responses" -> "Responses"
        "anthropic" -> "Anthropic Messages"
        "gemini" -> "Gemini"
        "decide" -> "System One"
        else -> name
    }
    val testedModel = row.optString("model").takeIf { it.isNotBlank() }
    val title = if (row.optString("testAs") == "codex") listOf("Codex", protocol).filter(String::isNotBlank).joinToString(" · ") else protocol
    SettingsRow(title, listOfNotNull(result, testedModel, row.optLong("ms").takeIf { it > 0 }?.let { "$it ms" }).joinToString(" · "), divider = divider, leading = {
        DIcon(if (ok) R.drawable.dsw_check_circle_outline else R.drawable.dsw_warning_triangle_outline, size = 17.dp,
            tint = if (ok) Dsh.colors.success else Dsh.colors.warn)
    })
}

@Composable
private fun MagpieField(value: String, edit: (String) -> Unit, label: String, enabled: Boolean = true) {
    SettingsField(value, edit, label, enabled = enabled)
}


@Composable
private fun MagpieImagePreview(generate: suspend (String) -> android.graphics.Bitmap) {
    var prompt by remember { mutableStateOf("") }
    var image by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var running by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        image?.let { bitmap ->
            Image(bitmap.asImageBitmap(), stringResource(R.string.magpie_preview_result),
                Modifier.fillMaxWidth().heightIn(max = 300.dp))
        }
        SettingsField(prompt, { prompt = it }, stringResource(R.string.magpie_preview_prompt), enabled = !running,
            minLines = 2, maxLines = 4)
        if (running) Text(stringResource(R.string.magpie_preview_running))
        if (failure) Text(stringResource(R.string.magpie_preview_failed))
        DButton(stringResource(R.string.magpie_preview_generate), {
            running = true
            failure = false
            scope.launch {
                try {
                    image = generate(prompt)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failure = true
                } finally {
                    running = false
                }
            }
        }, enabled = prompt.isNotBlank() && !running)
    }
}
