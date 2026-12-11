package io.github.jackwener.dsh.feature.settings

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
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
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.DCheckbox
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.Radius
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
import io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK
import io.github.jackwener.dsh.nav.MagpiePluginsRoute
import io.github.jackwener.dsh.nav.MagpieRoute
import io.github.jackwener.dsh.nav.ProviderRoute
import io.github.jackwener.dsh.nav.SectionRoute
import io.github.jackwener.dsh.nav.Route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import javax.inject.Inject

private fun JSONObject.strings(name: String): List<String> = optJSONArray(name)?.let { items ->
    List(items.length()) { items.getString(it) }
}.orEmpty()

private fun JSONObject.rows(key: String): List<JSONObject> = optJSONArray(key)?.let { items ->
    List(items.length()) { items.getJSONObject(it) }
}.orEmpty()

internal data class MagpieUiState(val snapshot: JSONObject? = null, val working: Boolean = false, val loading: Boolean = false, val error: Int? = null)

@HiltViewModel
internal class MagpieSettingsViewModel @Inject constructor(
    private val gateway: MagpieGateway,
) : ViewModel() {
    private val mutable = MutableStateFlow(MagpieUiState())
    val state = mutable.asStateFlow()
    private val usage = MutableStateFlow(MagpieUiState())
    val usageState = usage.asStateFlow()
    private var usageJob: Job? = null
    private var refreshJob: Job? = null

    fun refresh() {
        if (mutable.value.working || refreshJob?.isActive == true) return
        mutable.value = mutable.value.copy(loading = true)
        refreshJob = viewModelScope.launch {
            try {
                mutable.value = MagpieUiState(snapshot = gateway.settings())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutable.value = mutable.value.copy(loading = false, error = errorMessage(failure))
            }
        }
    }

    fun refreshUsage(period: UsagePeriod) {
        usageJob?.cancel()
        usage.value = MagpieUiState(working = true)
        usageJob = viewModelScope.launch {
            try {
                val snapshot = gateway.usage(period.since())
                usage.value = MagpieUiState(snapshot = snapshot)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                usage.value = MagpieUiState(error = errorMessage(failure))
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

    fun saveProvider(body: JSONObject, done: () -> Unit) = run(done) { gateway.saveProvider(body) }
    fun setProviderEnabled(id: String, enabled: Boolean) = run { gateway.setProviderEnabled(id, enabled) }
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
    fun removeProvider(id: String, done: () -> Unit) = run(done) { gateway.removeProvider(id) }
    suspend fun probe(body: JSONObject) = gateway.probe(body)
    suspend fun listModels(body: JSONObject) = gateway.listModels(body)
    suspend fun balance(body: JSONObject) = gateway.balance(body)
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

internal enum class UsagePeriod(val label: Int) {
    Day(R.string.usage_period_day), Week(R.string.usage_period_week), Month(R.string.usage_period_month), All(R.string.usage_period_all);

    fun since(zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(zone)): Long? = when (this) {
        Day -> today
        Week -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        Month -> today.withDayOfMonth(1)
        All -> null
    }?.atStartOfDay(zone)?.toEpochSecond()
}

@Composable
internal fun MagpieUsageSection(vm: MagpieSettingsViewModel = hiltViewModel()) {
    val state by vm.usageState.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableStateOf(UsagePeriod.Day.ordinal) }
    val period = UsagePeriod.entries[selected]
    LaunchedEffect(vm) { vm.refreshUsage(period) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Segmented(UsagePeriod.entries.map { stringResource(it.label) }, selected, { index ->
            if (index != selected) {
                selected = index
                vm.refreshUsage(UsagePeriod.entries[index])
            }
        }, Modifier.fillMaxWidth())
        val models = state.snapshot?.rows("usageModels").orEmpty()
        when {
            state.error != null -> SettingsCard { SettingsRow(stringResource(checkNotNull(state.error)), divider = false) }
            state.working || state.snapshot == null -> SettingsCard { SettingsRow(stringResource(R.string.loading), divider = false) }
            models.isEmpty() -> SettingsCard { SettingsRow(stringResource(R.string.usage_none), divider = false) }
            else -> {
                state.snapshot?.optJSONObject("summary")?.let { MagpieUsageCard(stringResource(R.string.usage_summary), null, it) }
                SettingsGroupTitle(stringResource(R.string.usage_by_model))
                models.forEach { model -> MagpieUsageCard(model.optString("model"), model.optString("provider"), model) }
            }
        }
        DButton(stringResource(R.string.magpie_refresh_usage), { vm.refreshUsage(period) },
            Modifier.align(Alignment.End), enabled = !state.working, variant = BtnVariant.Outline)
    }
}

@Composable
private fun MagpieUsageCard(title: String, provider: String?, usage: JSONObject) {
    val colors = Dsh.colors
    val unknown = stringResource(R.string.magpie_usage_unknown)
    fun count(key: String) = if (usage.isNull(key)) unknown else Fmt.tokens(usage.optLong(key))
    SettingsCard {
        SettingsRow(title, provider, divider = false)
        Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val cacheInput = usage.optLong("cacheInput")
            val hit = if (cacheInput > 0 && !usage.isNull("cacheRead")) Fmt.percent((usage.optLong("cacheRead").toDouble() / cacheInput).coerceIn(0.0, 1.0)) else unknown
            for ((label, value) in listOf(R.string.usage_input to count("input"), R.string.usage_output to count("output"),
                R.string.usage_cached to count("cacheRead"), R.string.magpie_cache_write to count("cacheWrite"), R.string.usage_cache_hit to hit)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(label), Modifier.weight(1f), style = DshType.xs13, color = colors.labelSecondary)
                    Text(value, style = DshType.xs13m, color = colors.labelPrimary)
                }
            }
            if (usage.optBoolean("partial")) Text(stringResource(R.string.magpie_usage_partial), style = DshType.xxs12, color = colors.labelSecondary)
        }
    }
}

@Composable
internal fun MagpieSettings(
    open: (Route) -> Unit,
    vm: MagpieSettingsViewModel = hiltViewModel(),
    accounts: MagpieAccountsViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val accountState by accounts.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(vm, accounts) {
        vm.refresh()
        accounts.refresh(syncCatalog = false)
        onPauseOrDispose {}
    }
    val snapshot = state.snapshot
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ModelServiceSection(R.string.model_services_official) {
            SettingsCard {
                val accountCount = accountState.accounts.size
                val status = when {
                    accountState.accounts.any { it.lapsed } -> stringResource(R.string.chatgpt_expired)
                    accountCount > 0 -> stringResource(R.string.chatgpt_account_count, accountCount)
                    accountState.busy -> stringResource(R.string.loading)
                    else -> stringResource(R.string.chatgpt_manage_accounts)
                }
                ModelServiceRow("ChatGPT", status, "builtin:openai", divider = false,
                    onClick = { open(ProviderRoute(id = CHATGPT_ACCOUNTS_ROUTE)) })
                ModelServiceRow("DeepSeek", stringResource(R.string.deepseek_official_settings_summary),
                    "builtin:deepseek-color", divider = true, onClick = { open(ProviderRoute(id = NATIVE_DEEPSEEK)) })
            }
        }
        ModelServiceSection(R.string.model_services_third_party) {
            MagpieStatus(state, vm::refresh)
            if (snapshot != null) {
                MagpieProviders(snapshot.rows("providers"), state.working, vm::setProviderEnabled,
                    emptyMessage = R.string.model_services_third_party_empty) { id ->
                    open(MagpieRoute(MagpiePageKind.Provider.name, id))
                }
            }
        }
        ModelServiceSection(R.string.model_services_tools) {
            SettingsCard {
                SettingsRow(stringResource(R.string.magpie_plugins), divider = false,
                    leading = { SettingsRowIcon(R.drawable.dsw_cordis_plugin_outline) },
                    onClick = { open(MagpiePluginsRoute) })
                SettingsRow(stringResource(R.string.settings_model_test), dividerInset = 62.dp,
                    leading = { SettingsRowIcon(R.drawable.dsw_inspect_outline) },
                    onClick = { open(SectionRoute(SettingsSection.CapabilityChecks)) })
                SettingsRow(stringResource(R.string.magpie_groups), snapshot?.rows("groups")?.size?.toString(), dividerInset = 62.dp,
                    leading = { SettingsRowIcon(R.drawable.dsw_branch_outline) },
                    onClick = { open(MagpieRoute(MagpiePageKind.Groups.name)) })
                SettingsRow(stringResource(R.string.magpie_refresh), leading = { SettingsRowIcon(R.drawable.dsw_refresh_outline) },
                    dividerInset = 62.dp, onClick = if (state.working) null else vm::refresh)
            }
        }
    }
}

@Composable
private fun ModelServiceSection(label: Int, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(label), Modifier.padding(start = 14.dp).semantics { heading() }, style = DshType.xs13m, color = Dsh.colors.labelSecondary)
        content()
    }
}

@Composable
private fun ModelServiceRow(
    name: String, description: String, icon: String, divider: Boolean, onClick: (() -> Unit)?,
    trailing: @Composable () -> Unit = {
        DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
    },
) {
    SettingsRow(name, description, divider = divider, onClick = onClick,
        leading = { ProviderMark(icon, name) }, trailing = trailing)
}

@Composable
private fun MagpieProviders(
    vendors: List<JSONObject>, working: Boolean, setEnabled: (String, Boolean) -> Unit,
    emptyMessage: Int? = null, openProvider: (String) -> Unit,
) {
    val providers = vendors.filterNot { it.optBoolean("plugin") || it.optBoolean("account") }
    if (providers.isEmpty()) {
        if (emptyMessage != null) SettingsCard { SettingsRow(stringResource(emptyMessage), divider = false) }
        return
    }
    SettingsCard {
        providers.forEachIndexed { index, item ->
            val id = item.getString("id")
            val name = item.getString("name")
            val enabled = !item.optBoolean("off")
            ModelServiceRow(name,
                if (enabled) stringResource(R.string.magpie_models_selected, item.strings("enabledModels").size, item.strings("models").size)
                else stringResource(R.string.magpie_provider_stopped),
                icon = item.optString("iconData").ifBlank { "builtin:${item.optString("icon")}" },
                divider = index > 0, onClick = if (working) null else ({ openProvider(id) }),
                trailing = {
                    Box(Modifier.semantics { contentDescription = name }) {
                        DSwitch(enabled, { setEnabled(id, it) }, enabled = !working)
                    }
                })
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
        SettingsCard {
            SettingsRow(stringResource(R.string.routing_image), summary, divider = false,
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
private fun MagpieStatus(state: MagpieUiState, refresh: () -> Unit) {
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
    val title = if (page == MagpiePageKind.Provider && route.providerId == null) R.string.magpie_add_provider else page.title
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
                        put(endpoint, preset.baseUrl)
                        put("models", JSONArray(preset.models))
                        put("enabledModels", JSONArray(preset.models))
                    }
                }
            }
            var draftVersion by remember { mutableStateOf(0) }
            key(draftVersion) {
                MagpieProviderForm(initial, stringResource(title), back, onTop,
                    { vm.saveProvider(it, back) }, vm::probe, vm::listModels, vm::balance, state.working,
                    route.providerId?.let { id -> { next(MagpiePageKind.AddKey, id) } },
                    route.providerId?.let { id -> { ref: String -> next(MagpiePageKind.Key, id, ref) } },
                    route.providerId?.let { id -> { next(MagpiePageKind.RemoveProvider, id) } },
                    resetDraft = { draftVersion++ }, status = { MagpieStatus(state, vm::refresh) },
                    fetchIcon = vm::providerIcon)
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
                MagpiePageKind.Providers -> MagpieProviders(vendors, working, vm::setProviderEnabled) { id ->
                    next(MagpiePageKind.Provider, id)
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
private fun magpieKeyProtocols() = listOf(
    "" to stringResource(R.string.magpie_auto),
    "chat" to "OpenAI",
    "responses" to "Responses",
)

@Composable
private fun MagpieOptions(options: List<Pair<String, String>>, selected: String, working: Boolean, select: (String) -> Unit) {
    SettingsCard {
        Column(Modifier.selectableGroup()) {
            options.forEach { (id, label) ->
                val checked = selected == id
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(checked, enabled = !working, role = Role.RadioButton) { select(id) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), style = DshType.s14,
                        color = if (checked) Dsh.colors.info else Dsh.colors.labelPrimary)
                    if (checked) DIcon(R.drawable.dsw_check_outline, size = 18.dp, tint = Dsh.colors.info)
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
private fun MagpieProviderForm(
    initial: JSONObject, title: String, back: () -> Unit, onTop: Boolean, save: (JSONObject) -> Unit,
    probe: suspend (JSONObject) -> JSONObject,
    listModels: suspend (JSONObject) -> JSONObject,
    balance: suspend (JSONObject) -> JSONObject,
    working: Boolean,
    addKey: (() -> Unit)?,
    editKey: ((String) -> Unit)?,
    remove: (() -> Unit)?,
    resetDraft: () -> Unit,
    status: @Composable () -> Unit,
    fetchIcon: suspend (JSONObject) -> JSONObject,
) {
    var name by remember { mutableStateOf(initial.optString("name")) }
    var icon by remember { mutableStateOf(initial.optString("icon")) }
    var iconData by remember { mutableStateOf(initial.optString("iconData")) }
    var headers by remember { mutableStateOf(initial.optJSONObject("headers")?.toString().orEmpty()) }
    var protocol by remember { mutableStateOf(if (initial.optString("responses").isNotBlank() && initial.optString("chat").isBlank()) 1 else 0) }
    val validHeaders = headers.isBlank() || runCatching { JSONObject(headers).let { obj -> obj.keys().asSequence().all { obj.get(it) is String } } }.getOrDefault(false)
    val savedBase = initial.optString("chat").ifBlank { initial.optString("responses") }
        .ifBlank { initial.optString("anthropic") }.ifBlank { initial.optString("gemini") }
    var base by remember { mutableStateOf(savedBase) }
    var chat by remember { mutableStateOf(initial.optString("chat")) }
    var responses by remember { mutableStateOf(initial.optString("responses")) }
    var anthropic by remember { mutableStateOf(initial.optString("anthropic")) }
    var gemini by remember { mutableStateOf(initial.optString("gemini")) }
    var decide by remember { mutableStateOf(initial.optString("decide")) }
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
    var editingModel by remember { mutableStateOf<String?>(null) }
    var modelSearch by remember { mutableStateOf("") }
    var manualModel by remember { mutableStateOf("") }
    var imageModels by remember { mutableStateOf(initial.strings("imageModels").joinToString("\n")) }
    var routing by remember { mutableStateOf(initial.optString("routing")) }
    var routingMenu by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var mediaMenu by remember { mutableStateOf(false) }
    var pendingMessage by remember { mutableStateOf<Int?>(null) }
    val probing = pendingMessage != null
    var showProbing by remember { mutableStateOf(false) }
    var probeFailed by remember { mutableStateOf(false) }
    var probeError by remember { mutableStateOf<String?>(null) }
    var listingFailed by remember { mutableStateOf(false) }
    var probeModel by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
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
    fun request(saving: Boolean = false) = JSONObject()
        .put("id", initial.optString("id")).put("name", name.trim().ifBlank { runCatching { android.net.Uri.parse(base).host }.getOrNull().orEmpty() }).put("base", base.trim())
        .put("icon", icon).put("headers", if (validHeaders && headers.isNotBlank()) JSONObject(headers) else JSONObject())
        .put("chat", if (protocol == 0) base.trim() else chat.trim())
        .put("responses", if (protocol == 1) base.trim() else responses.trim()).put("anthropic", anthropic.trim()).put("gemini", gemini.trim())
        .put("decide", decide.trim()).put("mediaURL", media.trim()).put("mediaAPI", mediaApi)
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
            }
        }
        .put("key", key.trim()).put("routing", routing)
        .put("imageModels", JSONArray(imageModels.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()))

    fun query(message: Int, onFailure: () -> Unit = { probeFailed = true }, action: suspend () -> Unit) {
        if (pendingMessage != null || working) return
        pendingMessage = message
        probeFailed = false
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
                pendingMessage = null
            }
        }
    }

    fun connectionRequest(): JSONObject = request().put("off", initial.optBoolean("off")).apply {
        if (base.isNotBlank() && base.trim() != savedBase.trim()) {
            // Prefer the newly entered address over endpoints saved for the old one.
            listOf("chat", "responses", "anthropic", "gemini").forEach { put(it, "") }
        }
    }

    suspend fun detect(each: Boolean, draft: JSONObject, candidates: List<String>) {
        results = emptyList()
        eachModel = emptyList()
        draft.put("probeEach", each)
        if (!each) probeModel?.takeIf { it in candidates }?.let { draft.put("model", it) }
        val reply = probe(draft)
        results = reply.rows("results").filter { it.optString("protocol") in setOf("chat", "responses") }
        eachModel = reply.rows("models").onEach { row ->
            row.put("results", JSONArray(row.rows("results").filter { it.optString("protocol") in setOf("chat", "responses") }))
        }
        for (row in results.filter { it.optBoolean("ok") }) {
            val endpoint = row.optString("base")
            if (endpoint.isBlank()) continue
            when (row.optString("protocol")) {
                "chat" -> chat = endpoint
                "responses" -> responses = endpoint
                "anthropic" -> anthropic = endpoint
                "gemini" -> gemini = endpoint
            }
        }
    }

    fun fetchAndDetect() = query(R.string.magpie_fetching_models) {
        val draft = connectionRequest()
        listingFailed = false
        results = emptyList()
        eachModel = emptyList()
        val loaded = try {
            val reply = listModels(draft)
            val ids = reply.strings("models").filter(String::isNotBlank).distinct()
            modelLimits = modelLimits + reply.magpieModelLimits().mapValues { (id, listed) ->
                (modelLimits[id] ?: ModelLimits()).withMagpieListing(listed)
            }
            ids
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            listingFailed = true
            emptyList()
        }
        if (modelChoices.isEmpty()) selectedModels = loaded.toSet()
        models = (models + loaded).distinct()
        val candidates = (modelChoices + loaded).distinct()
        draft.put("models", JSONArray(candidates))
            .put("enabledModels", JSONArray(candidates.filter(selectedModels::contains)))
        pendingMessage = R.string.magpie_probe_running
        detect(false, draft, candidates)
    }

    val hasAddress = listOf(base, chat, responses, anthropic, gemini, decide).any(String::isNotBlank)
    fun queryBalance() = query(R.string.magpie_fetching_balance, onFailure = { balanceFailed = true }) {
        balanceFailed = false
        balanceDisplay = null
        detectedBalanceUrl = null
        val result = balance(connectionRequest())
        detectedBalanceUrl = result.optString("found").takeIf(String::isNotBlank)
        balanceDisplay = result.optString("amount").takeIf { result.optBoolean("ok") && it.isNotBlank() }
        balanceFailed = balanceDisplay == null
    }
    val formBody = request(saving = true)
    val baseline = remember { formBody.toString() }
    val dirty = formBody.toString() != baseline || manualModel.isNotBlank()
    val canEdit = !working && !probing
    val leave: (() -> Unit) -> Unit = { destination ->
        if (!working) {
            if (dirty) pendingExit = { resetDraft(); destination() } else destination()
        }
    }
    BackHandler(enabled = onTop && (dirty || working)) { leave(back) }
    SettingsPage(title, onBack = { leave(back) }, footer = {
      Row(Modifier.fillMaxWidth().background(Dsh.colors.bgLayer1).padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        DButton(stringResource(R.string.cancel), { leave(back) }, variant = BtnVariant.Ghost, enabled = !working)
        DButton(stringResource(R.string.save), {
            if (manualModel.isNotBlank()) {
                val id = manualModel.trim()
                formBody.put("models", JSONArray((modelChoices + id).distinct()))
                    .put("enabledModels", JSONArray((modelChoices + id).distinct().filter { it == id || it in selectedModels }))
            }
            save(formBody.put("off", initial.optBoolean("off")))
        }, modifier = Modifier.weight(1f), enabled = canEdit && dirty && hasAddress && validHeaders)
      }
    }) {
      Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        status()
        MagpieField(name, { name = it }, stringResource(R.string.magpie_name), enabled = !working)
        Text(stringResource(R.string.settings_protocol), style = DshType.xs13m, color = Dsh.colors.labelSecondary)
        Segmented(listOf("OpenAI", "Responses"), protocol, { next ->
            if (next != protocol) {
                if (protocol == 0) chat = "" else responses = ""
                protocol = next; results = emptyList(); eachModel = emptyList()
            }
        }, Modifier.fillMaxWidth())
        MagpieField(base, { base = it; results = emptyList(); eachModel = emptyList() }, stringResource(R.string.magpie_base), enabled = canEdit)
        DButton(stringResource(R.string.settings_detect_protocol), {
            query(R.string.magpie_probe_running) { detect(false, connectionRequest(), modelChoices) }
        }, variant = BtnVariant.Outline, enabled = hasAddress && canEdit)
        val keyState = stringResource(if (keysExpanded) R.string.sugar_settings_expanded else R.string.sugar_settings_collapsed)
        SettingsField(key, { key = it }, stringResource(R.string.magpie_key), enabled = canEdit, secret = !showKey,
            placeholder = if (initial.optBoolean("hasKey")) stringResource(R.string.magpie_key_placeholder) else "",
            trailing = {
                Row {
                    DButton(stringResource(if (showKey) R.string.settings_hide_key else R.string.settings_show_key),
                        { showKey = !showKey }, variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = canEdit)
                    if (addKey != null) IconBtn(R.drawable.dsw_plus_outline, onClick = { keysExpanded = !keysExpanded }, size = 44.dp,
                        modifier = Modifier.rotate(if (keysExpanded) 45f else 0f).semantics { stateDescription = keyState },
                        contentDescription = stringResource(R.string.magpie_manage_keys), enabled = !working)
                }
            },
            expandedContent = if (!keysExpanded || addKey == null || editKey == null) null else {
                {
                    val keys = initial.rows("keys")
                    keys.forEachIndexed { index, item ->
                        val label = item.optString("name").ifBlank { item.optString("masked") }
                        val state = when {
                            item.optBoolean("active") -> R.string.magpie_key_primary
                            item.optBoolean("on") -> R.string.on
                            else -> R.string.off
                        }
                        SettingsRow(label, stringResource(state), divider = index > 0, onClick = if (canEdit) ({
                            leave { editKey(item.getString("id")) }
                        }) else null)
                    }
                    SettingsRow(stringResource(R.string.magpie_add_key), divider = keys.isNotEmpty(),
                        leading = { SettingsRowIcon(R.drawable.dsw_plus_outline) }, dividerInset = 62.dp,
                        onClick = if (canEdit) ({ leave(addKey) }) else null)
                }
            })
        pendingMessage?.takeIf { showProbing && it != R.string.magpie_fetching_balance }?.let { message ->
            Text(stringResource(message), style = DshType.xs13, color = Dsh.colors.labelSecondary)
        }
        if (probeFailed) Text(stringResource(R.string.magpie_probe_failed), style = DshType.xs13, color = Dsh.colors.error)
        probeError?.takeIf(String::isNotBlank)?.let { detail ->
            Text(detail + "\n请检查供应商地址、密钥、已启用模型和 API 协议；多应用工具另需在两端开启多应用联通。", style = DshType.xs13, color = Dsh.colors.error)
        }
        if (listingFailed) Text(stringResource(R.string.magpie_listing_failed), style = DshType.xs13, color = Dsh.colors.error)
        if (results.isNotEmpty()) SettingsCard {
            results.forEachIndexed { index, row -> MagpieProbeResult(row, divider = index > 0) }
        }
        ProviderIconPicker(icon, iconData, name, base, canEdit, fetchIcon) { value, image -> icon = value; iconData = image }
        val modelsSummary = stringResource(R.string.magpie_models_selected, selectedModels.count { it in modelChoices }, modelChoices.size)
        val colors = Dsh.colors
        val modelSurface = colors.sidebarActive
        val modelHeaderShape = if (choosingModels) RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp) else Radius.lg
        val modelBodyShape = RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
        val chosenState = stringResource(if (choosingModels) R.string.sugar_settings_expanded else R.string.sugar_settings_collapsed)
        Column(Modifier.fillMaxWidth()) {
          Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { fetchAndDetect() }, modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp), enabled = hasAddress && canEdit,
                shape = Radius.lg, colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.labelPrimary)) {
                Text(stringResource(R.string.magpie_fetch_models), style = DshType.xs13m, textAlign = TextAlign.Center)
            }
            Row(Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp).background(modelSurface, modelHeaderShape)
                .semantics { stateDescription = chosenState }.pressable({ choosingModels = !choosingModels }, modelHeaderShape)
                .padding(horizontal = 8.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.magpie_choose_models), Modifier.weight(1f), style = DshType.xs13m, color = colors.labelPrimary)
                Box(Modifier.defaultMinSize(minWidth = 22.dp, minHeight = 22.dp).background(colors.bgBase, CircleShape)
                    .padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                    Text(modelChoices.size.toString(), style = DshType.xxxs11m, color = colors.labelPrimary, maxLines = 1)
                }
                Chevron(open = choosingModels, size = 14.dp, tint = colors.labelSecondary)
            }
          }
          if (choosingModels) Column(Modifier.fillMaxWidth().clip(modelBodyShape).background(modelSurface).padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val activeProbe = probeModel?.takeIf { it in modelChoices }
            Text(modelsSummary, style = DshType.xxs12, color = colors.labelSecondary, modifier = Modifier.padding(horizontal = 4.dp))
            if (modelChoices.size > 6) MagpieField(modelSearch, { modelSearch = it }, stringResource(R.string.search_models))
            if (modelChoices.isNotEmpty()) SettingsRow(stringResource(R.string.magpie_probe_model),
                activeProbe ?: stringResource(R.string.magpie_auto), divider = false,
                leading = { SettingsRowIcon(R.drawable.dsw_search_outline) }, trailing = {
                    if (activeProbe != null) DButton(stringResource(R.string.magpie_auto), { probeModel = null },
                        variant = BtnVariant.Ghost, enabled = canEdit)
                })
            LazyColumn(Modifier.heightIn(max = 300.dp)) {
                itemsIndexed(modelChoices.filter { it.contains(modelSearch.trim(), ignoreCase = true) }, key = { _, id -> id }) { index, id ->
                    val enabledModel = id in selectedModels
                    SettingsRow(id, divider = index > 0, onClick = if (canEdit) ({ editingModel = id }) else null, trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val isProbe = activeProbe == id
                            IconBtn(R.drawable.dsw_search_outline, { probeModel = if (isProbe) null else id },
                                modifier = Modifier.semantics { selected = isProbe }, enabled = canEdit,
                                tint = if (isProbe) Dsh.colors.info else Dsh.colors.labelTertiary,
                                contentDescription = stringResource(R.string.magpie_use_probe_model, id))
                            val context = ThirdParty.resolve(modelLimits[id], null, null).contextWindow
                            val compactContext = Fmt.tokens(context).replace(".0K", "k")
                                .replace(".0M", "M").replace('K', 'k')
                            Text(compactContext, style = DshType.xxs12, color = colors.labelSecondary, maxLines = 1)
                            Box(Modifier.size(44.dp).semantics { contentDescription = id }
                                .toggleable(enabledModel, enabled = canEdit, role = Role.Checkbox) { checked ->
                                    selectedModels = if (checked) selectedModels + id else selectedModels - id
                                }, contentAlignment = Alignment.Center) {
                                DCheckbox(enabledModel, null)
                            }
                        }
                    })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                SettingsField(manualModel, { manualModel = it }, stringResource(R.string.magpie_manual_model), Modifier.weight(1f), enabled = canEdit)
                DButton(stringResource(R.string.magpie_add_model), {
                    val id = manualModel.trim()
                    models = (models + id).distinct()
                    selectedModels = selectedModels + id
                    manualModel = ""
                    modelSearch = ""
                }, variant = BtnVariant.Ghost, enabled = manualModel.isNotBlank() && canEdit)
            }
            if (modelChoices.isNotEmpty()) DButton(stringResource(R.string.magpie_probe_models), {
                listingFailed = false
                query(R.string.magpie_probe_running) { detect(true, connectionRequest(), modelChoices) }
            }, variant = BtnVariant.Ghost, enabled = hasAddress && canEdit)
            eachModel.forEachIndexed { index, row ->
                val supported = row.rows("results").filter { it.optBoolean("ok") }.joinToString { it.optString("protocol") }
                SettingsRow(row.optString("model"), supported.ifBlank { stringResource(R.string.magpie_detect_no_reply) },
                    divider = index > 0)
            }
          }
        }
        SettingsCard {
          SettingsDisclosure(R.string.settings_more_endpoints, stringResource(R.string.settings_more_endpoints)) {
            if (protocol == 0) MagpieField(responses, { responses = it }, "Responses URL", enabled = canEdit)
            else MagpieField(chat, { chat = it }, "OpenAI URL", enabled = canEdit)
          }
          SettingsDisclosure(R.string.magpie_advanced, stringResource(R.string.magpie_advanced)) {
           Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsField(headers, { headers = it }, stringResource(R.string.settings_custom_headers),
                minLines = 2, maxLines = 5, enabled = canEdit, isError = !validHeaders)
            if (!validHeaders) Text(stringResource(R.string.settings_headers_invalid), style = DshType.xs13, color = Dsh.colors.error)
            MagpieField(modelsUrl, { modelsUrl = it }, stringResource(R.string.magpie_models_url), enabled = canEdit)
            SettingsField(imageModels, { next ->
                selectedModels = selectedModels + (next.lines().map(String::trim).filter(String::isNotBlank).toSet() - modelChoices.toSet())
                imageModels = next
            }, stringResource(R.string.magpie_image_ids), enabled = canEdit, minLines = 2, maxLines = 5)
            SettingsRow(stringResource(R.string.magpie_routing), routing.ifBlank { stringResource(R.string.magpie_auto) },
                divider = false, leading = { SettingsRowIcon(R.drawable.dsw_branch_outline) },
                onClick = { routingMenu = !routingMenu })
            if (routingMenu) MagpieRoutingOptions(routing) { routing = it; routingMenu = false }
            MagpieField(media, { media = it }, stringResource(R.string.magpie_media))
            SettingsRow(stringResource(R.string.magpie_media_api), when(mediaApi) {
                "openai" -> "OpenAI Images"
                "ark" -> stringResource(R.string.magpie_ark)
                else -> stringResource(R.string.magpie_auto)
            }, leading = { SettingsRowIcon(R.drawable.dsw_sliders_two_outline) }, dividerInset = 62.dp,
                onClick = { mediaMenu = !mediaMenu })
            if (mediaMenu) MagpieOptions(listOf("" to stringResource(R.string.magpie_auto), "openai" to "OpenAI Images", "ark" to stringResource(R.string.magpie_ark)), mediaApi, false) { mediaApi = it; mediaMenu = false }
           }
          }
            val checkingBalance = pendingMessage == R.string.magpie_fetching_balance
            val canQueryBalance = hasAddress || balanceUrl.isNotBlank()
            SettingsDisclosureHeader(stringResource(R.string.magpie_check_balance), balanceDisplay, balanceExpanded,
                enabled = !working && (balanceExpanded || !probing)) {
                balanceExpanded = !balanceExpanded
                if (balanceExpanded && canQueryBalance) queryBalance()
            }
            if (balanceExpanded) Column(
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
          if (remove != null) SettingsRow(stringResource(R.string.magpie_remove), titleColor = Dsh.colors.error,
              onClick = if (canEdit) ({ leave(remove) }) else null)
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
    editingModel?.let { id ->
        val protocols = buildSet {
            if (chat.isNotBlank() || (base.isNotBlank() && listOf(responses, anthropic, gemini, decide).all(String::isBlank))) {
                add(ModelRequestProtocol.CHAT)
            }
            if (responses.isNotBlank()) add(ModelRequestProtocol.RESPONSES)
        }
        MagpieModelDialog(id, modelLimits[id] ?: ModelLimits(), protocols, onClose = { editingModel = null }) {
            modelLimits = modelLimits + (id to it)
            editingModel = null
        }
    }
}

@Composable
private fun MagpieProbeResult(row: JSONObject, divider: Boolean) {
    val status = row.optInt("status")
    val ok = row.optBoolean("ok")
    val result = when {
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
            else -> R.string.magpie_probe_no_response
        })
    }
    val protocol = when (val name = row.optString("protocol")) {
        "chat" -> "Chat Completions"
        "responses" -> "Responses"
        "anthropic" -> "Anthropic Messages"
        "gemini" -> "Gemini"
        "decide" -> "System One"
        else -> name
    }
    val testedModel = row.optString("model").takeIf { it.isNotBlank() }
    SettingsRow(protocol, listOfNotNull(result, testedModel).joinToString(" · "), divider = divider, leading = {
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
    MagpieOptions(listOf(
        "" to stringResource(R.string.magpie_auto),
        "order" to stringResource(R.string.magpie_order),
        "rotate" to stringResource(R.string.magpie_rotate),
        "drain" to stringResource(R.string.magpie_drain),
        "usage" to stringResource(R.string.magpie_usage),
        "weight" to stringResource(R.string.magpie_weight),
        "fast" to stringResource(R.string.magpie_fast),
    ), routing, false, select)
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
