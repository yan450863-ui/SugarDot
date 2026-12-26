package io.github.jackwener.dsh.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.DCheckbox
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.SettingsRowIcon
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.engine.LinuxDependencyMissingException
import io.github.jackwener.dsh.core.magpie.MagpieGateway
import io.github.jackwener.dsh.core.magpie.MagpieStartupException
import io.github.jackwener.dsh.core.magpie.magpieJson
import io.github.jackwener.dsh.core.magpie.magpieModelLimits
import io.github.jackwener.dsh.core.magpie.withMagpieListing
import io.github.jackwener.dsh.core.provider.ModelLimits
import io.github.jackwener.dsh.core.provider.ModelRequestProtocol
import io.github.jackwener.dsh.core.provider.ThirdParty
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
) {
    fun matches(term: String): Boolean {
        val query = term.trim()
        return query.isEmpty() || name.contains(query, true) || host.contains(query, true) ||
            searchNames.any { it.contains(query, true) } || models.any { it.contains(query, true) }
    }
}

/** Merge the two WorkBuddy routes only for presentation. Magpie keeps both route IDs. */
internal fun magpieProviderRows(vendors: List<JSONObject>): List<MagpieProviderRow> {
    val rows = mutableListOf<MagpieProviderRow>()
    val nonAccounts = vendors.filterNot { it.optBoolean("account") }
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
                models = workBuddy.flatMap { it.strings("models") }.distinct(),
                enabledModels = workBuddy.filterNot { it.optBoolean("off") }.flatMap { it.strings("enabledModels") }.distinct(),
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
                models = item.strings("models"),
                enabledModels = item.strings("enabledModels"),
                providerIds = listOf(item.optString("id")),
                searchNames = listOf(item.optString("name")),
                host = serviceHost(item),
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

    fun refreshUsage(range: UsageRange) {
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
    fun saveProvider(body: JSONObject, done: () -> Unit) = run(done) { gateway.saveProvider(body).also { serviceFeedback.remove(body.optString("id")) } }
    fun setProviderEnabled(id: String, enabled: Boolean) = run { gateway.setProviderEnabled(id, enabled) }
    fun setProvidersEnabled(ids: List<String>, enabled: Boolean) = run {
        ids.map { id -> gateway.setProviderEnabled(id, enabled).also { serviceFeedback.remove(id) } }.lastOrNull() ?: gateway.settings()
    }
    fun changeGroup(body: JSONObject, done: () -> Unit = {}) = run(done) { gateway.changeGroup(body) }
    fun addKey(id: String, key: String, done: () -> Unit) = run(done) {
        gateway.addKey(JSONObject().put("ID", id).put("Name", "").put("Key", key))
    }
    fun updateKey(id: String, ref: String, action: String, on: Boolean = true) = run {
        gateway.updateKey(JSONObject().put("ID", id).put("Ref", ref).put("Action", action).put("On", on))
    }
    fun setKeyProtocol(id: String, ref: String, protocol: String, done: () -> Unit) = run(done) {
        gateway.updateKey(JSONObject().put("ID", id).put("Ref", ref).put("Action", "protocol").put("Protocol", protocol))
    }
    fun removeProvider(id: String, done: () -> Unit) = run(done) { gateway.removeProvider(id).also { serviceFeedback.remove(id) } }
    suspend fun probe(body: JSONObject) = gateway.probe(body)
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

    private fun run(done: () -> Unit = {}, target: MutableStateFlow<MagpieUiState> = mutable, action: suspend () -> JSONObject) {
        if (target.value.working) return
        if (target === mutable) refreshJob?.cancel()
        target.value = target.value.copy(working = true, loading = false, error = null)
        viewModelScope.launch {
            val snapshot = try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                target.value = target.value.copy(working = false, error = errorMessage(failure))
                return@launch
            }
            target.value = MagpieUiState(snapshot = snapshot)
            done()
        }
    }
}

internal enum class MagpiePageKind(val title: Int) {
    Groups(R.string.magpie_groups), Group(R.string.magpie_group), RemoveGroup(R.string.magpie_group_remove),
    Providers(R.string.routing_provider), Provider(R.string.routing_provider),
    Key(R.string.magpie_key), KeyProtocol(R.string.magpie_key_protocol),
    AddKey(R.string.magpie_add_key), RemoveProvider(R.string.magpie_remove),
    ImageModel(R.string.magpie_image_default), Preview(R.string.magpie_preview),
}

@Composable
internal fun MagpieSettings(open: (Route) -> Unit, settings: SettingsViewModel, searching: Boolean, closeSearch: () -> Unit, requestChatGptSignIn: Boolean = false,
                             onSignInPrompt: () -> Unit = {}, vm: MagpieSettingsViewModel = hiltViewModel()) {
    var query by rememberSaveable { mutableStateOf("") }
    val account by settings.account.state.collectAsStateWithLifecycle()
    val keyed by settings.hasKeyFlow.collectAsStateWithLifecycle()
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    BackHandler(searching) { closeSearch() }
    LaunchedEffect(searching) { if (!searching) query = "" }
    androidx.compose.animation.AnimatedVisibility(visible = searching) {
        SettingsSearch(query, Modifier.focusRequester(focus), closeSearch, R.string.search_models) { query = it }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
    val term = if (searching) query.trim() else ""
    val official = listOf("ChatGPT", "DeepSeek").any { it.contains(term, true) }
    if (official) ServiceSection(stringResource(R.string.svc_official), listOf("ChatGPT", "DeepSeek").count { it.contains(term, true) }.toString())
    if (official || requestChatGptSignIn) MagpieAccountsCard(onChanged = vm::refresh, requestSignIn = requestChatGptSignIn, onSignInPrompt = onSignInPrompt,
        filter = term, deepSeekStatus = when {
            account.signedIn -> stringResource(R.string.deepseek_official_signed_in)
            keyed -> "API Key"
            else -> stringResource(R.string.ms_signed_out)
        }, onAccounts = { open(io.github.jackwener.dsh.nav.ProviderRoute(id = CHATGPT_ACCOUNTS_ROUTE)) },
        onDeepSeek = { open(io.github.jackwener.dsh.nav.ProviderRoute(id = io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK)) })
    MagpieContent(vm) { snapshot, working ->
        val matches = magpieProviderRows(snapshot.rows("providers")).filter { it.matches(term) }
        MagpieProviders(matches, working, vm::setProvidersEnabled) { row ->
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
                            openProvider: (MagpieProviderRow) -> Unit) {
    if (providers.isEmpty()) return
    ServiceSection(stringResource(R.string.svc_third), stringResource(R.string.magpie_models_selected, providers.count { it.enabled }, providers.size))
    ServiceCard {
        providers.forEachIndexed { index, item ->
            val feedback = serviceFeedback[item.id]
            val status = when {
                !item.enabled -> stringResource(R.string.magpie_provider_stopped)
                item.partial -> stringResource(R.string.ms_diag_partial)
                item.plugin && item.models.isEmpty() -> stringResource(R.string.ms_diag_empty)
                item.plugin -> null
                feedback?.connected == true -> stringResource(R.string.magpie_detect_ok)
                feedback?.connected == false -> stringResource(R.string.ms_issues)
                else -> null
            }
            val detail = listOfNotNull(item.host.takeIf(String::isNotBlank), stringResource(R.string.svc_models, item.models.size), status).joinToString(" · ")
            key(item.id) {
                ServiceEntry(item.name, item.iconData.ifBlank { "builtin:" + item.icon }, detail, index > 0,
                    if (working) null else ({ openProvider(item) }), enabled = item.enabled, keys = item.keyCount, connected = feedback?.connected, amount = feedback?.amount,
                    change = { setEnabled(item.providerIds, it) })
            }
        }
    }
}

@Composable
internal fun MagpieImageSettings(open: (Route) -> Unit, hasDirectDefault: Boolean, initiallyPicking: Boolean = false,
                                 vm: MagpieSettingsViewModel = hiltViewModel()) {
    var picking by rememberSaveable { mutableStateOf(initiallyPicking) }
    MagpieContent(vm) { snapshot, working ->
        val selected = snapshot.optString("imageGen")
        val drawer = snapshot.optString("drawer")
        val summary = when (selected) {
            "off" -> stringResource(R.string.off)
            "" -> stringResource(R.string.magpie_auto)
            else -> selected
        }
        Column {
            SettingsRow(stringResource(R.string.routing_image), summary, divider = true,
                leading = { SettingsRowIcon(R.drawable.dsw_apps_add_outline) },
                onClick = if (working) null else ({ picking = true }),
                trailing = { DIcon(R.drawable.dsw_chevrons_up_down_outline, size = 14.dp) })
            if (hasDirectDefault) SettingsRow(stringResource(
                if (selected.isNotBlank() && selected != "off") R.string.magpie_image_uses_explicit
                else R.string.magpie_image_uses_direct))
            if (selected != "off" && drawer.isNotBlank()) SettingsRow(stringResource(R.string.magpie_preview),
                drawer, leading = { SettingsRowIcon(R.drawable.dsw_browse_outline) }, dividerInset = 62.dp,
                onClick = { open(MagpieRoute(MagpiePageKind.Preview.name)) })
        }
        if (picking) {
            val dismiss = { picking = false }
            DDialog(dismiss, stringResource(R.string.routing_image),
                buttons = { DButton(stringResource(R.string.close), dismiss, variant = BtnVariant.Outline) }) {
                MagpieOptions(listOf("" to stringResource(R.string.magpie_auto), "off" to stringResource(R.string.off)) +
                    snapshot.strings("drawers").distinct().map { it to it }, selected, working) { vm.update("imageGen", it, dismiss) }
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

@Composable
internal fun MagpiePage(
    route: MagpieRoute, back: () -> Unit, open: (Route) -> Unit,
    onProviderRemoved: () -> Unit,
    onTop: Boolean,
    vm: MagpieSettingsViewModel = hiltViewModel(),
) {
    val page = MagpiePageKind.entries.firstOrNull { it.name == route.page } ?: return
    val title = if (page != MagpiePageKind.Provider) page.title else if (route.providerId == null) R.string.provider_unified_add else R.string.ms_detail
    fun next(kind: MagpiePageKind, id: String? = null, keyId: String? = null) = open(MagpieRoute(kind.name, id, keyId))
    if (page == MagpiePageKind.Provider) {
        val state by vm.state.collectAsStateWithLifecycle()
        LifecycleResumeEffect(vm) { vm.refresh(); onPauseOrDispose {} }
        val snapshot = state.snapshot
        val vendor = snapshot?.rows("providers")?.firstOrNull { it.optString("id") == route.providerId }
        if (snapshot != null && (route.providerId == null || vendor != null)) {
            val initial = vendor ?: remember(route.preset) {
                JSONObject().apply {
                    presetOf(route.preset)?.let { preset ->
                        put("name", preset.name)
                        put("icon", preset.id)
                        val endpoint = if (preset.id == "anthropic") "anthropic" else "chat"
                        put(endpoint, if (endpoint == "anthropic") preset.baseUrl.removeSuffix("/v1") else preset.baseUrl)
                        put("models", JSONArray(preset.models))
                        put("enabledModels", JSONArray())
                    }
                }
            }
            var draftVersion by remember { mutableStateOf(0) }
            var deleting by remember(route.providerId) { mutableStateOf(false) }
            if (deleting && vendor != null) {
                val cancel = { if (!state.working) deleting = false }
                DDialog(cancel, stringResource(R.string.magpie_remove), buttons = {
                    DButton(stringResource(R.string.cancel), cancel, variant = BtnVariant.Ghost, enabled = !state.working)
                    DButton(stringResource(R.string.magpie_remove), {
                        vm.removeProvider(vendor.getString("id")) { deleting = false; back() }
                    }, variant = BtnVariant.Danger, enabled = !state.working)
                }) {
                    Text(vendor.optString("name").ifBlank { vendor.getString("id") }, style = DshType.base16m)
                    state.error?.let { Text(stringResource(it), color = Dsh.colors.error) }
                }
            }
            key(draftVersion) {
                MagpieProviderForm(initial, stringResource(title), back, onTop,
                    { vm.saveProvider(it, back) }, vm::probe, vm::listModels, vm::balance, state.working,
                    route.providerId?.let { { deleting = true } },
                    resetDraft = { draftVersion++ }, status = { MagpieStatus(state, vm::refresh) },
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
    val groupListState = if (page == MagpiePageKind.Groups) vm.state.collectAsStateWithLifecycle().value else null
    SettingsPage(stringResource(title), back, actions = {
        if (groupListState != null) {
            IconBtn(R.drawable.dsw_plus_outline, { next(MagpiePageKind.Group) },
                contentDescription = stringResource(R.string.magpie_group_add),
                size = 48.dp, iconSize = 22.dp, enabled = groupListState.snapshot != null && !groupListState.working)
        }
    }) {
        MagpieContent(vm) { snapshot, working ->
            val vendors = snapshot.rows("providers")
            val vendor = vendors.firstOrNull { it.optString("id") == route.providerId }
            val selectedKey = vendor?.rows("keys")?.firstOrNull { it.optString("id") == route.keyId }
            val image = snapshot.optString("imageGen")
            when (page) {
                MagpiePageKind.Groups -> {
                    val groups = snapshot.rows("groups")
                    if (groups.isEmpty()) {
                        Text(stringResource(R.string.magpie_groups_empty), Modifier.padding(horizontal = 12.dp, vertical = 16.dp),
                            style = DshType.s14, color = Dsh.colors.labelSecondary)
                    } else SettingsCard {
                        groups.forEachIndexed { index, group ->
                            val id = group.getString("id")
                            val name = group.optString("name").ifBlank { id }
                            if (group.optBoolean("hidden")) {
                                SettingsRow(name, divider = index > 0, trailing = {
                                    DButton(stringResource(R.string.magpie_group_restore), {
                                        vm.changeGroup(JSONObject().put("id", id).put("action", "restore"))
                                    }, variant = BtnVariant.Ghost, enabled = !working)
                                })
                            } else {
                                val memberCount = group.strings("members").size
                                SettingsRow(name, stringResource(R.string.magpie_model_count, memberCount),
                                    divider = index > 0,
                                    onClick = if (working) null else ({ next(MagpiePageKind.Group, id) }), trailing = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (!group.optBoolean("auto")) {
                                                Box(Modifier.semantics { contentDescription = name }) {
                                                    DSwitch(!group.optBoolean("disabled"), { on ->
                                                        vm.changeGroup(JSONObject().put("id", id).put("action", "switch").put("on", on))
                                                    }, enabled = !working)
                                                }
                                            }
                                            IconBtn(R.drawable.dsw_trash_outline, { next(MagpiePageKind.RemoveGroup, id) },
                                                contentDescription = stringResource(R.string.magpie_group_remove_named, name),
                                                size = 44.dp, tint = Dsh.colors.error, enabled = !working)
                                        }
                                    })
                            }
                        }
                    }
                }
                MagpiePageKind.Group -> {
                    val group = snapshot.rows("groups").firstOrNull { it.optString("id") == route.providerId }
                    if (group == null && route.providerId != null) Text(stringResource(R.string.magpie_failed))
                    else GroupForm(group, snapshot.strings("models"), working) { body ->
                        vm.changeGroup(JSONObject().put("action", if (group == null) "create" else "save")
                            .put("id", route.providerId.orEmpty()).put("group", body), back)
                    }
                }
                MagpiePageKind.RemoveGroup -> {
                    Text(snapshot.rows("groups").firstOrNull { it.optString("id") == route.providerId }?.optString("name").orEmpty())
                    DButton(stringResource(R.string.delete), {
                        vm.changeGroup(JSONObject().put("action", "remove").put("id", route.providerId), back)
                    }, variant = BtnVariant.Danger, enabled = !working)
                }
                MagpiePageKind.Providers -> MagpieProviders(magpieProviderRows(vendors), working, vm::setProvidersEnabled) { row ->
                    if (row.plugin) open(MagpiePluginRoute(row.id))
                    else next(MagpiePageKind.Provider, row.id)
                }
                MagpiePageKind.Provider -> Unit
                MagpiePageKind.Key -> if (vendor != null && selectedKey != null) {
                    val id = vendor.getString("id")
                    val ref = selectedKey.getString("id")
                    SettingsCard {
                        SettingsRow(selectedKey.optString("name").ifBlank { selectedKey.optString("masked") }, divider = false, trailing = {
                            DSwitch(selectedKey.optBoolean("on"), { vm.updateKey(id, ref, "on", it) }, enabled = !working)
                        })
                        SettingsRow(stringResource(R.string.magpie_key_protocol),
                            magpieKeyProtocols().firstOrNull { it.first == selectedKey.optString("protocol") }?.second,
                            leading = { SettingsRowIcon(R.drawable.dsw_api_outline) }, dividerInset = 62.dp,
                            onClick = { next(MagpiePageKind.KeyProtocol, id, ref) })
                        if (selectedKey.optBoolean("active")) {
                            SettingsRow(stringResource(R.string.magpie_key_primary),
                                leading = { SettingsRowIcon(R.drawable.dsw_check_circle_outline) }, dividerInset = 62.dp)
                        } else {
                            SettingsRow(stringResource(R.string.magpie_key_make_primary),
                                leading = { SettingsRowIcon(R.drawable.dsw_pin_outline) }, dividerInset = 62.dp,
                                onClick = if (working) null else ({ vm.updateKey(id, ref, "primary") }))
                        }
                    }
                } else Text(stringResource(R.string.magpie_failed))
                MagpiePageKind.KeyProtocol -> if (vendor != null && selectedKey != null) {
                    MagpieOptions(magpieKeyProtocols(), selectedKey.optString("protocol"), working) {
                        vm.setKeyProtocol(vendor.getString("id"), selectedKey.getString("id"), it, back)
                    }
                } else Text(stringResource(R.string.magpie_failed))
                MagpiePageKind.AddKey -> vendor?.let { item ->
                    MagpieTextForm("", R.string.magpie_key, true, working) { vm.addKey(item.getString("id"), it.trim(), back) }
                }
                MagpiePageKind.RemoveProvider -> vendor?.let { item ->
                    Text(item.optString("name"))
                    DButton(stringResource(R.string.magpie_remove), { vm.removeProvider(item.getString("id"), onProviderRemoved) },
                        variant = BtnVariant.Danger, enabled = !working)
                }
                MagpiePageKind.ImageModel -> MagpieOptions(listOf("" to stringResource(R.string.magpie_auto), "off" to stringResource(R.string.off)) +
                    snapshot.strings("drawers").distinct().map { it to it }, image, working) { vm.update("imageGen", it, back) }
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
                    if (checked) DIcon(R.drawable.dsw_check_outline, size = 18.dp, tint = Dsh.colors.selectionAccent)
                }
            }
        }
    }
}

@Composable
internal fun MagpieRedactionWords(enabled: Boolean, vm: MagpieSettingsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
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
                vm.update("redactWords", JSONArray(words)) { value = words.joinToString("\n") }
            }, Modifier.align(Alignment.End), size = io.github.jackwener.dsh.core.designsystem.BtnSize.Sm,
                enabled = editable && value != initial)
            if (enabled) MagpieStatus(state, vm::refresh)
        }
    }
}

@Composable
private fun MagpieTextForm(initial: String, label: Int, secret: Boolean, working: Boolean, save: (String) -> Unit) {
    var value by remember(initial) { mutableStateOf(initial) }
    SettingsField(value, { value = it }, stringResource(label), enabled = !working,
        secret = secret, minLines = if (secret) 1 else 3, maxLines = if (secret) 1 else 6)
    DButton(stringResource(R.string.save), { save(value) }, enabled = !working && (!secret || value.isNotBlank()))
}

@Composable
internal fun MagpieProviderForm(
    initial: JSONObject, title: String, back: () -> Unit, onTop: Boolean, save: (JSONObject) -> Unit,
    probe: suspend (JSONObject) -> JSONObject,
    listModels: suspend (JSONObject) -> JSONObject,
    balance: suspend (JSONObject) -> JSONObject,
    working: Boolean,
    remove: (() -> Unit)?,
    resetDraft: () -> Unit,
    status: @Composable () -> Unit,
    fetchIcon: suspend (JSONObject) -> JSONObject,
    snapshot: JSONObject,
) {
    var name by remember { mutableStateOf(initial.optString("name")) }
    var icon by remember { mutableStateOf(initial.optString("icon")) }
    var iconData by remember { mutableStateOf(initial.optString("iconData")) }
    val versionName = io.github.jackwener.dsh.BuildConfig.VERSION_NAME
    val dsh = io.github.jackwener.dsh.core.provider.appUserAgent(versionName)
    val profiles = listOf("$dsh SugarDot/$versionName", dsh, snapshot.optString("codexUserAgent"))
    val originalHeaders = remember { initial.optJSONObject("headers") ?: JSONObject() }
    val originalAgent = originalHeaders.keys().asSequence().firstOrNull { it.equals("User-Agent", true) }
    val originalIndex = profiles.indexOf(originalHeaders.optString(originalAgent.orEmpty())).takeIf { originalAgent != null } ?: -1
    var profile by remember { mutableIntStateOf(if (initial.optString("id").isEmpty() && originalAgent == null) 0 else originalIndex) }
    var headers by remember { mutableStateOf(JSONObject(originalHeaders.toString()).apply {
        if (originalIndex >= 0) remove(originalAgent)
    }.toString().takeUnless { it == "{}" }.orEmpty()) }
    val original = remember { initial.rows("keys").map { k -> ServiceKey(k.getString("id"), k.optString("name"),
        k.optString("masked"), k.optString("protocol"), k.optBoolean("on")) } }
    var keys by remember { mutableStateOf(original) }
    var enabled by remember { mutableStateOf(!initial.optBoolean("off")) }
    var showIcon by remember { mutableStateOf(false) }
    var showProtocol by remember { mutableStateOf(false) }
    val choices = magpieKeyProtocols() + ("decide" to "System One")
    val endpoints = serviceEndpoints
    var addresses by remember { mutableStateOf(endpoints.associateWith { initial.optString(it) }) }
    val configured = addresses.filterValues(String::isNotBlank)
    var protocol by remember { mutableStateOf(configured.keys.singleOrNull().orEmpty()) }
    val autoEndpoint = remember { configured.keys.firstOrNull() ?: "chat" }
    val main = protocol.ifEmpty { autoEndpoint }
    val base = addresses.getValue(main)
    var manual by remember { mutableStateOf(initial.strings("manualModels").toSet()) }
    var missing by remember { mutableStateOf(initial.strings("missingModels").toSet()) }
    var added by remember { mutableStateOf(emptySet<String>()) }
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
    var routing by remember { mutableStateOf(initial.optString("routing")) }
    var mediaMenu by remember { mutableStateOf(false) }
    var pendingMessage by remember { mutableStateOf<Int?>(null) }
    val probing = pendingMessage != null
    var showProbing by remember { mutableStateOf(false) }
    var probeFailed by remember { mutableStateOf(false) }
    var probeError by remember { mutableStateOf<String?>(null) }
    var listingFailed by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var testing by remember { mutableStateOf(emptySet<String>()) }
    var eachModel by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var balanceDisplay by remember { mutableStateOf<String?>(null) }
    var balanceExpanded by remember { mutableStateOf(false) }
    var balanceFailed by remember { mutableStateOf(false) }
    var keysExpanded by remember { mutableStateOf(false) }
    var pendingExit by remember { mutableStateOf<(() -> Unit)?>(null) }
    val scope = rememberCoroutineScope()
    val modelChoices = remember(models, imageModels) {
        (models + imageModels.lines().map(String::trim).filter(String::isNotBlank)).distinct()
    }
    LaunchedEffect(probing) {
        if (probing) { delay(300); showProbing = true }
        else showProbing = false
    }
    val activeAddresses = addresses.mapValues { it.value.trim() }
    val protocols = ModelRequestProtocol.entries.filter { !activeAddresses[it.wireName].isNullOrBlank() }.toSet()
    fun request(saving: Boolean = false) = JSONObject()
        .put("id", initial.optString("id")).put("name", name.trim().ifBlank { runCatching { android.net.Uri.parse(base).host }.getOrNull().orEmpty() }).put("base", base.trim())
        .put("icon", icon).put("headers", requestHeaders)
        .apply {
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

    fun query(message: Int, onFailure: () -> Unit = { probeFailed = true }, action: suspend () -> Unit) {
        if (pendingMessage != null || working) return
        pendingMessage = message
        probeFailed = false
        listingFailed = false
        probeError = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                probeError = io.github.jackwener.dsh.core.diagnostics.Redactor.redact(failure.message.orEmpty()).take(400)
                onFailure()
            } finally {
                testing = emptySet()
                pendingMessage = null
            }
        }
    }

    val savedId = initial.optString("id")
    val formBody = request(saving = true)
    val encodedBody = formBody.toString()
    val originalBody = remember { encodedBody }
    val unchanged = savedId.isNotBlank() && validHeaders && encodedBody == originalBody
    fun queryBalance() = query(R.string.magpie_fetching_balance, onFailure = { balanceFailed = true }) {
        if (unchanged) serviceFeedback[savedId] = (serviceFeedback[savedId] ?: ServiceFeedback()).copy(amount = null)
        balanceFailed = false
        balanceDisplay = null
        detectedBalanceUrl = null
        val result = balance(request())
        detectedBalanceUrl = result.optString("found").takeIf(String::isNotBlank)
        balanceDisplay = result.optString("amount").takeIf { result.optBoolean("ok") && it.isNotBlank() }
        balanceFailed = balanceDisplay == null
        if (unchanged) serviceFeedback[savedId] = (serviceFeedback[savedId] ?: ServiceFeedback()).copy(amount = balanceDisplay)
    }
    val hasAddress = configured.isNotEmpty()
    LaunchedEffect(headers, profile, keys) {
        results = emptyList()
        eachModel = emptyList()
        balanceDisplay = null
    }
    val canEdit = !working && !probing
    val canQuery = canEdit && hasAddress && validHeaders
    val dirty = encodedBody != originalBody || !validHeaders || initial.optString("id").isBlank() && name.isNotBlank()
    fun leave(destination: () -> Unit) {
        if (working) return
        if (dirty) pendingExit = { resetDraft(); destination() } else destination()
    }
    fun fetch() = query(R.string.magpie_fetching_models, { listingFailed = true }) {
        val reply = listModels(request())
        val ids = reply.strings("models").filter(String::isNotBlank).distinct()
        if (ids.isEmpty()) { listingFailed = true; return@query }
        added = ids.toSet() - modelChoices.toSet()
        missing = modelChoices.toSet() - ids.toSet() - manual
        models = (ids + modelChoices).distinct()
        modelLimits = modelLimits + reply.magpieModelLimits().mapValues { (id, facts) ->
            (modelLimits[id] ?: ModelLimits()).withMagpieListing(facts)
        }
        abilities = abilities + listedAbilities(reply)
        results = emptyList()
        eachModel = emptyList()
        choosingModels = true
    }
    fun detect(ids: List<String>, codex: Boolean) = query(R.string.magpie_probe_running) {
        results = emptyList()
        val body = request().apply {
            if (protocol.isNotEmpty() && ids.isEmpty()) {
                put("base", "")
                endpoints.filterNot { it == protocol }.forEach { put(it, "") }
            }
        }
        if (ids.isEmpty()) {
            results = probe(body).rows("results").filter { protocol.isEmpty() || it.optString("protocol") == protocol }
            if (protocol.isEmpty()) {
                results.filter { it.optBoolean("ok") && it.optString("protocol") in endpoints && it.optString("base").isNotBlank() }
                    .forEach { addresses = addresses + (it.getString("protocol") to it.getString("base")) }
            }
            probeFailed = results.isEmpty()
            if (unchanged) serviceFeedback[savedId] = (serviceFeedback[savedId] ?: ServiceFeedback()).copy(connected = results.any { it.optBoolean("ok") })
        } else {
            if (codex) body.put("testAs", "codex")
            val selected = ids.toSet()
            testing = selected
            eachModel = eachModel.filterNot { it.optString("model") in selected }
            for (chunk in ids.chunked(30)) {
                val reply = probe(body.put("probeEach", true).put("models", JSONArray(chunk)).put("enabledModels", JSONArray(chunk)))
                val rows = reply.rows("models")
                if (rows.isEmpty()) { probeFailed = true; break }
                if (codex) rows.forEach { model -> model.rows("results").forEach { it.put("testAs", "codex") } }
                eachModel = eachModel + rows
                testing = testing - chunk.toSet()
            }
        }
    }
    val failure = when {
        listingFailed -> stringResource(listingHint(probeError))
        probeFailed -> stringResource(R.string.magpie_probe_failed)
        else -> null
    }
    val message = if (showProbing) pendingMessage?.let { stringResource(it) } else null
    BackHandler(enabled = onTop && (dirty || working || choosingModels)) {
        if (choosingModels) choosingModels = false else leave(back)
    }
    if (choosingModels) {
        ServiceModels(modelChoices, selectedModels, modelLimits, abilities, imageModels.lines().map(String::trim).toSet(),
            added, missing, manual, eachModel, message, failure, canEdit, canQuery,
            { ids, window -> modelLimits = modelLimits + ids.associateWith { (modelLimits[it] ?: ModelLimits()).withRuntimeWindow(window) } },
            testing, pendingMessage == R.string.magpie_fetching_models, { choosingModels = false }, ::fetch,
            select = { selectedModels = it }, edit = { editingModel = it }, probe = { confirmProbe = it },
            add = { id ->
                models = (listOf(id) + models).distinct(); selectedModels = selectedModels + id
                manual = manual + id; missing = missing - id
            })
    } else SettingsPage(title, onBack = { leave(back) }, serviceStyle = true, footer = {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DButton(stringResource(R.string.cancel), { leave(back) }, variant = BtnVariant.Ghost, enabled = !working)
            DButton(stringResource(R.string.save), { save(formBody) }, Modifier.weight(1f), enabled = dirty && canQuery)
        }
    }) {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        status()
        ServiceCard(tinted = true) {
        ServiceIdentity(name, { name = it }, iconData.ifBlank { "builtin:$icon" }, enabled, canEdit, { showIcon = true }) { enabled = it }
        val checking = pendingMessage == R.string.magpie_probe_running && testing.isEmpty()
        val ok = results.firstOrNull { it.optBoolean("ok") }
        val state = when {
            checking -> stringResource(R.string.svc_checking)
            !enabled -> stringResource(R.string.magpie_provider_stopped)
            ok != null -> probeSummary(ok) + " · " + ok.optLong("ms") + " ms"
            results.isNotEmpty() -> probeSummary(results.first())
            else -> stringResource(R.string.svc_untested)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            ServiceDot(when { !enabled -> serviceMuted; ok != null -> Dsh.colors.success; results.isNotEmpty() -> Dsh.colors.warn; else -> serviceMuted.copy(.5f) })
            Text(state, Modifier.weight(1f).padding(start = 6.dp), style = DshType.xs13m, color = when {
                !enabled -> Dsh.colors.labelSecondary
                ok != null -> Dsh.colors.success
                results.isNotEmpty() -> Dsh.colors.error
                else -> Dsh.colors.labelSecondary
            })
            if (checking) io.github.jackwener.dsh.core.designsystem.Spinner(18.dp)
            else ServiceChip(stringResource(R.string.ms_connect), R.drawable.dsw_globe_outline, canQuery && base.isNotBlank()) { confirmProbe = emptyList() }
        }
        }
        ServiceSection(stringResource(R.string.ms_connection))
        ServiceCard {
            EndpointControl(choices.first { it.first == protocol }.second, base, canEdit, { showProtocol = true }) {
                addresses = addresses + (main to it); results = emptyList(); eachModel = emptyList(); balanceDisplay = null
            }
            if (configured.keys.any { it != main }) Text(stringResource(R.string.svc_endpoints), Modifier.padding(horizontal = 14.dp), style = DshType.xxs12, color = serviceMuted)
            SettingsRow("API Key", leading = { SettingsRowIcon(R.drawable.dsw_link_outline) }, onClick = if (canEdit) ({ keysExpanded = true }) else null, trailing = {
                Text(if (keys.isEmpty()) stringResource(R.string.magpie_add_key) else stringResource(R.string.magpie_models_selected, keys.count { it.on }, keys.size), Modifier.background(serviceGreen.copy(.09f), CircleShape).padding(horizontal = 8.dp, vertical = 4.dp), style = DshType.xxs12m, color = serviceGreen)
                DIcon(R.drawable.dsw_chevron_right_outline)
            })
        }
        message?.let { Text(it, style = DshType.xs13) }
        failure?.let { Text(it, color = Dsh.colors.error, style = DshType.xs13) }
        probeError?.takeUnless { listingFailed }?.takeIf(String::isNotBlank)?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
        if (results.isNotEmpty()) SettingsCard { results.forEachIndexed { i, row -> MagpieProbeResult(row, i > 0) } }
        Row(Modifier.fillMaxWidth().padding(start = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.model), Modifier.weight(1f), style = DshType.xs13m, color = serviceMuted)
            if (pendingMessage == R.string.magpie_fetching_models) io.github.jackwener.dsh.core.designsystem.Spinner(18.dp)
            else ServiceChip(stringResource(R.string.magpie_fetch_models), R.drawable.dsw_download_outline, canQuery, ::fetch)
        }
        ServiceCard {
            SettingsRow(stringResource(R.string.ms_manage), listOfNotNull(stringResource(R.string.magpie_models_selected,
                modelChoices.count { it in selectedModels }, modelChoices.size), if (modelChoices.size > 2) stringResource(R.string.svc_more, modelChoices.size - 2) else null).joinToString(" · "),
                leading = { SettingsRowIcon(R.drawable.dsw_database_outline) }, divider = false,
                onClick = { choosingModels = true }, trailing = { DIcon(R.drawable.dsw_chevron_right_outline, tint = Dsh.colors.selectionAccent) })
            val images = imageModels.lines().map(String::trim).toSet()
            modelChoices.take(2).forEach { id ->
                PreviewModel(id, id in selectedModels, serviceKinds(id, abilities, images, modelLimits[id]), modelLimits[id]) {
                    if (canEdit) editingModel = id
                }
            }
        }
        ServiceSection(stringResource(R.string.svc_balance))
        val checkingBalance = pendingMessage == R.string.magpie_fetching_balance
        val canQueryBalance = (hasAddress || balanceUrl.isNotBlank()) && validHeaders
        ServiceCard {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(36.dp).background(serviceGreen.copy(.11f), io.github.jackwener.dsh.core.designsystem.Radius.md), contentAlignment = Alignment.Center) {
                    DIcon(R.drawable.dsw_database_outline, size = 19.dp, tint = serviceGreen)
                }
                Column(Modifier.weight(1f)) {
                    Text(balanceDisplay ?: "—", style = DshType.l20, color = serviceGreen, maxLines = 2)
                    Text(stringResource(R.string.svc_balance), style = DshType.xxs12, color = serviceMuted)
                }
                if (checkingBalance) io.github.jackwener.dsh.core.designsystem.Spinner(18.dp)
                else ServiceChip(stringResource(R.string.magpie_refresh), R.drawable.dsw_refresh_outline, canQueryBalance && canEdit, ::queryBalance)
                ServiceTool(R.drawable.dsw_settings_outline, stringResource(R.string.settings)) { balanceExpanded = true }
            }
            if (balanceFailed && !balanceExpanded) Text(stringResource(R.string.magpie_balance_unavailable), Modifier.padding(horizontal = 16.dp), color = Dsh.colors.error, style = DshType.xs13)
        }
        ServiceCard {
          SettingsDisclosure(R.string.magpie_advanced, stringResource(R.string.magpie_advanced)) {
           Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.svc_profile), style = DshType.s14m, color = Dsh.colors.labelPrimary)
            io.github.jackwener.dsh.core.designsystem.ChoiceStrip(listOf("SugarDot", "DSH", "Codex"),
                if (agentConflict) -1 else profile, Modifier.fillMaxWidth(), compact = true,
                enabled = { canEdit && validHeaders && !agentConflict && profiles[it].isNotBlank() }) { profile = it }
            if (agentConflict || profile < 0) Text(stringResource(if (agentConflict) R.string.svc_custom else R.string.svc_unchanged),
                style = DshType.xxs12, color = Dsh.colors.labelSecondary)
            SettingsField(headers, { headers = it }, stringResource(R.string.settings_custom_headers),
                minLines = 2, maxLines = 5, enabled = canEdit, isError = !validHeaders)
            if (!validHeaders) Text(stringResource(R.string.settings_headers_invalid), style = DshType.xs13, color = Dsh.colors.error)
            MagpieField(modelsUrl, { modelsUrl = it }, stringResource(R.string.magpie_models_url), enabled = canEdit)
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
                onClick = { mediaMenu = !mediaMenu })
            if (mediaMenu) MagpieOptions(listOf("" to stringResource(R.string.magpie_auto), "openai" to "OpenAI Images", "ark" to stringResource(R.string.magpie_ark)), mediaApi, false) { mediaApi = it; mediaMenu = false }
           }
          }
            if (balanceExpanded) ServiceSheet(stringResource(R.string.svc_balance), { balanceExpanded = false }) {
              Column(
                Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when {
                    checkingBalance -> Text(stringResource(R.string.magpie_fetching_balance), style = DshType.xs13,
                        color = Dsh.colors.labelSecondary)
                    !canQueryBalance -> Text(stringResource(R.string.magpie_balance_needs_address), style = DshType.xs13,
                        color = Dsh.colors.labelSecondary)
                    balanceFailed -> Text(stringResource(R.string.magpie_balance_unavailable), style = DshType.xs13,
                        color = Dsh.colors.error)
                }
                detectedBalanceUrl?.let { SettingsRow(stringResource(R.string.magpie_balance_detected), it,
                    divider = false, leading = { SettingsRowIcon(R.drawable.dsw_link_outline) }) }
                SettingsField(balanceUrl, { balanceUrl = it }, stringResource(R.string.magpie_balance_url),
                    enabled = canEdit, placeholder = stringResource(R.string.magpie_balance_auto_lookup))
                SettingsField(balancePath, { balancePath = it }, stringResource(R.string.magpie_balance_path),
                    enabled = canEdit, placeholder = stringResource(R.string.magpie_balance_auto_field))
                SettingsField(balanceToken, { balanceToken = it }, stringResource(R.string.magpie_balance_token),
                    enabled = canEdit, secret = true, placeholder = stringResource(R.string.magpie_balance_default_key))
                SettingsRow(stringResource(R.string.magpie_balance_method), balanceMethod.ifBlank { "GET" },
                    leading = { SettingsRowIcon(R.drawable.dsw_sliders_two_outline) }, dividerInset = 62.dp,
                    onClick = if (canEdit) ({ balanceMethod = if (balanceMethod == "POST") "GET" else "POST" }) else null)
                DButton(stringResource(R.string.magpie_refresh), { queryBalance() },
                    variant = BtnVariant.Ghost, enabled = canQueryBalance && canEdit)
              }
            }
        }
        if (remove != null) SettingsCard { SettingsRow(stringResource(R.string.magpie_remove), divider = false, titleColor = Dsh.colors.error,
              onClick = if (canEdit) remove else null)
        }
      }
    }
    if (keysExpanded) ServiceKeys(keys, routing, { keys = it; results = emptyList(); eachModel = emptyList(); balanceDisplay = null },
        { routing = it }, { keysExpanded = false })
    if (showIcon) ServiceSheet(stringResource(R.string.settings_icon), { showIcon = false }) {
        val iconBase = base.ifBlank { configured.values.firstOrNull() ?: media.ifBlank { modelsUrl } }
        ProviderIconPicker(icon, iconData, name, iconBase, canEdit, fetchIcon) { value, image -> icon = value; iconData = image; showIcon = false }
    }
    if (showProtocol) ServiceSheet(stringResource(R.string.magpie_model_protocol), { showProtocol = false }) {
        MagpieOptions(choices, protocol, canEdit.not()) { id ->
            protocol = id; balanceDisplay = null; showProtocol = false; results = emptyList(); eachModel = emptyList()
        }
    }
    editingModel?.let { id ->
        val tags = serviceKinds(id, abilities, imageModels.lines().map(String::trim).toSet(), modelLimits[id])
        MagpieModelDialog(id, modelLimits[id] ?: ModelLimits(), protocols,
            chat = ServiceAbility.Chat in tags, testing = id in testing,
            result = eachModel.firstOrNull { it.optString("model") == id }?.rows("results").orEmpty(),
            canTest = canQuery, test = { confirmProbe = listOf(id) },
            remove = if (id in manual || id in missing) ({
                models = models - id; selectedModels = selectedModels - id; modelLimits = modelLimits - id
                imageModels = imageModels.lines().filterNot { it.trim() == id }.joinToString("\n")
                manual = manual - id; missing = missing - id; added = added - id
                editingModel = null
            }) else null, onClose = { editingModel = null }) {
            modelLimits = modelLimits + (id to it)
            editingModel = null
        }
    }
    confirmProbe?.let { ids ->
        var codex by remember(ids) { mutableStateOf(false) }
        val supportsCodex = listOf("chat", "responses").any { !activeAddresses[it].isNullOrBlank() } &&
            !initial.optBoolean("account") && !initial.optBoolean("plugin")
        DDialog({ confirmProbe = null }, stringResource(if (ids.isEmpty()) R.string.ms_connect else R.string.settings_model_test), buttons = {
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
    val status = row.optInt("status")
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
private fun GroupForm(initial: JSONObject?, catalog: List<String>, working: Boolean, save: (JSONObject) -> Unit) {
    val originalId = initial?.optString("id").orEmpty()
    var id by remember(originalId) { mutableStateOf(originalId) }
    var name by remember(originalId) { mutableStateOf(initial?.optString("name").orEmpty()) }
    val matched = initial?.strings("matched").orEmpty().toSet()
    var members by remember(originalId) {
        mutableStateOf(initial?.strings("members").orEmpty().filterNot { it in matched }.joinToString("\n"))
    }
    var routing by remember(originalId) { mutableStateOf(initial?.optString("routing").orEmpty()) }
    var showModels by remember { mutableStateOf(false) }
    var showRouting by remember { mutableStateOf(false) }
    val selected = members.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
    SettingsField(id, { id = it }, stringResource(R.string.magpie_group_id), enabled = initial == null && !working)
    MagpieField(name, { name = it }, stringResource(R.string.magpie_group_name))
    SettingsField(members, { members = it }, stringResource(R.string.magpie_group_members), enabled = !working,
        minLines = 2, maxLines = 8)
    SettingsRow(stringResource(R.string.model), divider = false,
        leading = { SettingsRowIcon(R.drawable.dsw_flat_list_outline) }, onClick = { showModels = !showModels })
    if (showModels) {
        SettingsCard {
            catalog.filterNot { it == "group/$id" }.forEachIndexed { index, model ->
                SettingsRow(model, divider = index > 0, trailing = {
                    DSwitch(model in selected, { on ->
                        members = (if (on) (selected + model).distinct() else selected - model).joinToString("\n")
                    }, enabled = !working)
                })
            }
        }
    }
    SettingsRow(stringResource(R.string.magpie_group_strategy), routing.ifBlank { stringResource(R.string.magpie_auto) },
        leading = { SettingsRowIcon(R.drawable.dsw_branch_outline) }, dividerInset = 62.dp,
        onClick = { showRouting = !showRouting })
    if (showRouting) MagpieRoutingOptions(routing) { routing = it; showRouting = false }
    DButton(stringResource(R.string.save), {
        val group = initial?.let { JSONObject(it.toString()) } ?: JSONObject()
        group.remove("matched")
        save(group.put("id", id.trim()).put("name", name.trim()).put("members", JSONArray(selected)).put("routing", routing))
    }, enabled = !working && id.isNotBlank() && (selected.isNotEmpty() || initial?.strings("match").orEmpty().isNotEmpty()))
}

@Composable
private fun MagpieRoutingOptions(routing: String, select: (String) -> Unit) {
    MagpieOptions(routingOptions(), routing, false, select)
}

@Composable
internal fun routingOptions() = listOf(
        "" to stringResource(R.string.magpie_auto),
        "order" to stringResource(R.string.magpie_order),
        "rotate" to stringResource(R.string.magpie_rotate),
        "drain" to stringResource(R.string.magpie_drain),
        "usage" to stringResource(R.string.magpie_usage),
        "weight" to stringResource(R.string.magpie_weight),
        "fast" to stringResource(R.string.magpie_fast),
    )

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
