package io.github.jackwener.dsh.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.account.AccountUi
import io.github.jackwener.dsh.feature.account.rememberPlatformOpener
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.engine.JsonRpcPeer
import io.github.jackwener.dsh.core.magpie.MagpieGateway
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.ProviderCredentialsRepository
import io.github.jackwener.dsh.core.search.SearchEngineInputs
import io.github.jackwener.dsh.core.search.SearchMode
import io.github.jackwener.dsh.core.search.SearchRepository
import io.github.jackwener.dsh.core.search.SearchSettings
import io.github.jackwener.dsh.core.search.SearchSource
import io.github.jackwener.dsh.core.search.sameSearchAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import javax.inject.Inject
import java.util.UUID

internal data class SearchOperation(val busy: Boolean = false, val message: String? = null, val failed: Boolean = false, val cancellable: Boolean = false)

@HiltViewModel
internal class SearchSettingsViewModel @Inject constructor(
    private val repository: SearchRepository,
    private val engine: EngineManager,
    private val credentials: ProviderCredentialsRepository,
    private val magpie: MagpieGateway,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val settings = repository.settings
    val officialKeySaved = repository.officialKeySaved
    val officialKeyRevision = repository.officialKeyRevision
    private val mutableOperation = MutableStateFlow(SearchOperation())
    val operation = mutableOperation.asStateFlow()
    private var activeJob: Job? = null

    fun hasKey(source: SearchSource) = repository.key(source) != null

    suspend fun configuredStatus(saved: SearchSettings): String {
        if (!saved.enabled) return context.getString(R.string.search_status_off)
        if (saved.publicSearchOnly()) return context.getString(R.string.search_free_ready)
        if (saved.usesBuiltinFallback()) {
            val ready = try { magpie.searchReady() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            return context.getString(when {
                ready == true && (saved.builtinGateway || saved.prefersBuiltin && saved.autoPreferConfigured) -> R.string.search_magpie_integrated_ready
                ready == true -> R.string.search_builtin_ready
                ready == false -> R.string.search_magpie_integrated_no_source
                else -> R.string.search_magpie_integrated_unavailable
            })
        }
        return credentials.withProviderSecrets { providers, providerKey, secret ->
            val gateway = SearchEngineInputs.gatewayTarget(saved, providers)
            val source = if (gateway != null) SearchSource.Magpie else saved.manualSource
            val config = SearchEngineInputs.env(saved, providers, providerKey, secret)
            val target = gateway?.let { saved.copy(gatewayProviderId = null, magpieBaseUrl = it.baseUrl) } ?: saved
            when {
                saved.mode == SearchMode.Gateway && saved.gatewayProviderId != null && gateway == null ->
                    context.getString(R.string.search_gateway_unavailable)
                source == SearchSource.Off -> context.getString(R.string.search_status_native_only)
                runCatching { SearchEngineInputs.manualConfig(target) }.getOrNull() == null ->
                    context.getString(R.string.search_status_missing_address)
                SearchEngineInputs.KEY_ENV !in config -> context.getString(
                    if (gateway != null) R.string.search_gateway_key_required else R.string.search_key_required)
                else -> {
                    val name = gateway?.name ?: context.getString(sourceLabelId(source))
                    context.getString(if (saved.mode == SearchMode.Auto && !saved.autoPreferConfigured) R.string.search_status_fallback else R.string.search_status_configured, name)
                }
            }
        }
    }

    suspend fun officialSearchBalance() = repository.officialSearchBalance()

    fun selectOfficialSearch() {
        if (mutableOperation.value.busy) return
        mutableOperation.value = SearchOperation(busy = true)
        viewModelScope.launch {
            try {
                repository.selectOfficialSearch()
                mutableOperation.value = SearchOperation(message = context.getString(R.string.search_settings_saved))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableOperation.value = SearchOperation(message = context.getString(R.string.search_official_select_failed), failed = true)
            } finally {
                mutableOperation.value = mutableOperation.value.copy(busy = false)
            }
        }
    }

    fun saveOfficialSearchKey(key: String?, onSaved: () -> Unit) {
        if (mutableOperation.value.busy) return
        mutableOperation.value = SearchOperation(busy = true)
        viewModelScope.launch {
            try {
                repository.saveOfficialSearchKey(key)
                onSaved()
                mutableOperation.value = SearchOperation(message = context.getString(R.string.search_settings_saved))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableOperation.value = SearchOperation(message = context.getString(R.string.search_official_key_failed), failed = true)
            } finally {
                mutableOperation.value = mutableOperation.value.copy(busy = false)
            }
        }
    }

    internal suspend fun saveRoute(plan: io.github.jackwener.dsh.core.data.FunctionPlan) = repository.saveRoute(plan)

    fun setEnabled(enabled: Boolean) {
        if (mutableOperation.value.busy) return
        mutableOperation.value = SearchOperation(busy = true)
        activeJob = viewModelScope.launch {
            try {
                repository.setEnabled(enabled)
                mutableOperation.value = SearchOperation(message = context.getString(R.string.search_settings_saved))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableOperation.value = SearchOperation(message = safeMessage(error, ""), failed = true)
            } finally {
                mutableOperation.value = mutableOperation.value.copy(busy = false)
            }
        }
    }

    fun cancel() {
        if (!mutableOperation.value.cancellable) return
        activeJob?.cancel()
        mutableOperation.value = mutableOperation.value.copy(message = null, failed = false)
    }

    fun save(draft: SearchSettings, key: String, clearKey: Boolean, onSaved: () -> Unit) {
        if (mutableOperation.value.busy) return
        mutableOperation.value = SearchOperation(busy = true)
        activeJob = viewModelScope.launch {
            try {
                val previous = repository.current()
                val source = draft.manualSource
                if (source.secretName != null && !sameSearchAddress(previous.addressFor(source), draft.addressFor(source)) &&
                    key.isBlank() && !clearKey && repository.key(source) != null) {
                    error(context.getString(R.string.search_key_address_changed))
                }
                repository.save(draft.copy(
                    magpieBaseUrl = if (source == SearchSource.Magpie) draft.magpieBaseUrl else previous.magpieBaseUrl,
                    tavilyBaseUrl = if (source == SearchSource.Tavily) draft.tavilyBaseUrl else previous.tavilyBaseUrl,
                ), key, clearKey)
                onSaved()
                mutableOperation.value = SearchOperation(message = context.getString(R.string.search_settings_saved))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableOperation.value = SearchOperation(message = safeMessage(error, key), failed = true)
            } finally {
                mutableOperation.value = mutableOperation.value.copy(busy = false)
            }
        }
    }

    fun test(draft: SearchSettings, newKey: String, clearKey: Boolean) {
        if (mutableOperation.value.busy) return
        mutableOperation.value = SearchOperation(busy = true, message = context.getString(R.string.search_test_running), cancellable = true)
        activeJob = viewModelScope.launch {
            var key = ""
            var peer: JsonRpcPeer? = null
            var completed = false
            val requestId = UUID.randomUUID().toString()
            try {
                val testSettings = draft.copy(enabled = true)
                val gateway = testSettings.gatewayProviderId?.takeIf { testSettings.mode == SearchMode.Gateway && !testSettings.builtinGateway }?.let {
                    credentials.activeProviderCredential(it) ?: error(context.getString(R.string.search_gateway_unavailable))
                }
                require(!newKey.contains('\r') && !newKey.contains('\n')) { context.getString(R.string.search_key_invalid) }
                val source = testSettings.manualSource
                key = when {
                    gateway != null -> gateway.key.orEmpty()
                    clearKey -> ""
                    newKey.isNotBlank() -> newKey.trim()
                    source.secretName != null -> repository.keyForAddress(source, testSettings.addressFor(source)).orEmpty()
                    else -> ""
                }
                require(!key.contains('\r') && !key.contains('\n')) { context.getString(R.string.search_key_invalid) }
                val configSettings = if (gateway == null) testSettings else testSettings.copy(
                    gatewayProviderId = null, magpieBaseUrl = gateway.provider.baseUrl,
                )
                val builtin = testSettings.usesBuiltinFallback()
                val config = if (builtin) null else SearchEngineInputs.manualConfig(configSettings)
                    ?: error(context.getString(R.string.search_test_custom_only))
                if (!builtin) require(key.isNotBlank()) { context.getString(
                    if (gateway == null) R.string.search_key_required else R.string.search_gateway_key_required,
                ) }
                val response = withTimeout(50_000) {
                    val channel = engine.control().also { peer = it }
                    channel.request("android/search/test", buildJsonObject {
                        put("requestId", requestId)
                        if (builtin) {
                            put("builtin", true)
                            if (testSettings.publicSearchOnly()) put("publicOnly", true)
                            if (testSettings.builtinGateway || testSettings.prefersBuiltin) put("builtinOnly", true)
                            put("maxResults", testSettings.maxResults)
                        } else {
                            put("config", checkNotNull(config))
                            put("key", key)
                        }
                        put("query", "Android developer documentation")
                    })
                }
                completed = true
                val sources = response.jsonObject["sources"]?.jsonArray.orEmpty()
                val titles = sources.take(3).mapNotNull { it.jsonObject["title"]?.jsonPrimitive?.contentOrNull }
                val message = if (sources.isEmpty()) context.getString(R.string.search_test_empty)
                    else context.getString(R.string.search_test_ok, sources.size) + "\n" + titles.joinToString("\n")
                mutableOperation.value = SearchOperation(message = message)
            } catch (error: TimeoutCancellationException) {
                mutableOperation.value = SearchOperation(busy = true, message = context.getString(R.string.search_test_timeout), failed = true)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableOperation.value = SearchOperation(busy = true, message = safeMessage(error, key), failed = true)
            } finally {
                if (!completed && peer != null) withContext(NonCancellable) {
                    withTimeoutOrNull(1_500) {
                        runCatching { peer.request("android/search/cancel", buildJsonObject { put("requestId", requestId) }) }
                    }
                }
                mutableOperation.value = mutableOperation.value.copy(busy = false, cancellable = false)
            }
        }
    }

    private fun safeMessage(error: Exception, key: String): String =
        (error.message ?: context.getString(R.string.search_test_failed)).let {
            if (key.isBlank()) it.take(300) else it.replace(key, "••••").take(300)
        }
}

// The draft stays in composition memory while the section is collapsed. Do not save the key in a Bundle.
internal class SearchFormDraft(initial: SearchSettings, private val hasKey: (SearchSource) -> Boolean) {
    var draft by mutableStateOf(initial)
        private set
    var key by mutableStateOf("")
    var clearKey by mutableStateOf(false)
    var keySaved by mutableStateOf(hasKey(initial.manualSource))
        private set

    fun update(next: SearchSettings) {
        val source = next.manualSource
        if (source != draft.manualSource) {
            key = ""
            clearKey = false
            keySaved = hasKey(source)
        }
        draft = next
    }

    fun saved() {
        key = ""
        clearKey = false
        keySaved = hasKey(draft.manualSource)
    }
}

@Composable
internal fun rememberSearchFormDraft(saved: SearchSettings, viewModel: SearchSettingsViewModel): SearchFormDraft {
    val form = remember(viewModel) { SearchFormDraft(saved, viewModel::hasKey) }
    LaunchedEffect(saved.copy(enabled = true)) { form.update(saved) }
    return form
}

private fun SearchSettings.publicSearchOnly() = mode == SearchMode.Auto && autoFallback == SearchSource.Off
private fun SearchSettings.usesBuiltinFallback() = builtinGateway || prefersBuiltin || publicSearchOnly()

@Composable
internal fun OfficialSearchCredentialsCard(viewModel: SearchSettingsViewModel, onSearch: (() -> Unit)?) {
    val saved by viewModel.officialKeySaved.collectAsStateWithLifecycle()
    val revision by viewModel.officialKeyRevision.collectAsStateWithLifecycle()
    val search by viewModel.settings.collectAsStateWithLifecycle()
    val operation by viewModel.operation.collectAsStateWithLifecycle()
    val open = rememberPlatformOpener()
    var key by remember { mutableStateOf("") }
    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.search_source_deepseek), style = DshType.s14m)
            Text(stringResource(R.string.search_official_manual_only), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            DInput(key, { key = it }, Modifier.fillMaxWidth(), secret = true,
                placeholder = stringResource(if (saved) R.string.search_key_saved else R.string.search_key_enter))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DButton(stringResource(R.string.search_save), { viewModel.saveOfficialSearchKey(key) { key = "" } },
                    enabled = !operation.busy && key.isNotBlank())
                if (saved) DButton(stringResource(R.string.search_key_clear), {
                    viewModel.saveOfficialSearchKey(null) { key = "" }
                }, variant = BtnVariant.Ghost, enabled = !operation.busy)
            }
            SettingsRow(stringResource(R.string.search_deepseek_keys), divider = false, onClick = { open(AccountUi.PLATFORM + "/api_keys") })
            DButton(stringResource(if (search.usesOfficialSearch) R.string.search_official_selected else R.string.search_official_select),
                viewModel::selectOfficialSearch, enabled = saved && !search.usesOfficialSearch && !operation.busy)
            if (search.usesOfficialSearch && !search.enabled)
                Text(stringResource(R.string.search_official_selected_off), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            if (onSearch != null) SettingsRow(stringResource(R.string.search_official_open_settings), onClick = onSearch)
            operation.message?.let { Text(it, style = DshType.xs13, color = if (operation.failed) Dsh.colors.error else Dsh.colors.labelSecondary) }
        }
    }
    if (saved) androidx.compose.runtime.key(revision) {
        DeepSeekPlatformBalanceCard(R.string.search_official_balance_title, hasKey = true,
            refresh = viewModel::officialSearchBalance)
    }
}

@Composable
internal fun SearchSettingsCard(providers: List<ProviderConfig>, saved: SearchSettings, form: SearchFormDraft, viewModel: SearchSettingsViewModel, onManageOfficial: () -> Unit) {
    val operation by viewModel.operation.collectAsStateWithLifecycle()
    val officialKeySaved by viewModel.officialKeySaved.collectAsStateWithLifecycle()
    val configuredStatus by produceState<String?>(null, saved, providers, operation.busy, officialKeySaved) {
        if (!operation.busy) value = viewModel.configuredStatus(saved)
    }
    val draft = form.draft
    val source = draft.manualSource
    val hasManualSource = source.secretName != null
    val address = draft.addressFor(source)
    val savedKeyMatchesAddress = form.keySaved && !form.clearKey && sameSearchAddress(address, saved.addressFor(source))
    var picker by remember(draft.mode) { mutableStateOf(false) }
    var countMenu by remember { mutableStateOf(false) }
    val availableGateways = remember(providers) { providers.filter { it.enabled } }
    val chosenGateway = draft.gatewayProviderId?.let { id -> availableGateways.firstOrNull { it.id == id } }
    val missingGateway = draft.mode == SearchMode.Gateway && !draft.builtinGateway && draft.gatewayProviderId != null && chosenGateway == null
    val builtin = draft.usesBuiltinFallback()
    val canTest = builtin || hasManualSource || (draft.mode == SearchMode.Gateway && chosenGateway != null)
    val color = Dsh.colors
    SettingsCard {
        SettingsRow(stringResource(R.string.search_enabled), stringResource(R.string.search_enabled_help), divider = false,
            trailing = { DSwitch(saved.enabled, viewModel::setEnabled, enabled = !operation.busy) })
        val web=androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("visual-web",0)
        for ((flag,label) in listOf("capture" to "网页截图询问", "refs" to "网页图片引用")) {
            var enabled by remember(flag) { androidx.compose.runtime.mutableStateOf(web.getBoolean(flag,true)) }
            SettingsRow(label,"仅内置浏览器",trailing={ DSwitch(enabled,{ enabled=it;web.edit().putBoolean(flag,it).apply() }) })
        }
        val network=io.github.jackwener.dsh.feature.conversation.photoNetwork(androidx.compose.ui.platform.LocalContext.current)
        val modes=listOf("360","smart","deep","openverse","inat")
        var mode by remember { androidx.compose.runtime.mutableStateOf(web.getString("mode","smart")) }
        Column(Modifier.padding(16.dp)) {
            Text("公开配图 · ${when(network){"proxy"->"系统代理";"vpn"->"VPN";"pac"->"PAC";"direct"->"直连";else->"未知"}} · 智能按需增加 Openverse，深度再增加 iNaturalist",style=DshType.xs13)
            Segmented(listOf("360","智能","深度","Openverse","iNat"),modes.indexOf(mode).coerceAtLeast(0),{ i -> mode=modes[i];web.edit().putString("mode",mode).apply() },Modifier.fillMaxWidth())
            Text(listOf("360","openverse","inat").joinToString(" · ") { "$it ${web.getString("health:$network:$it","未测试")}" },style=DshType.xs13)
        }
        configuredStatus?.let { SettingsRow(stringResource(R.string.search_status_title), it) }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.search_mode), style = DshType.s14, color = color.labelPrimary)
            Segmented(SearchMode.entries.map { modeLabel(it) }, draft.mode.ordinal, { index ->
                if (!operation.busy) form.update(draft.copy(mode = SearchMode.entries[index]))
            }, Modifier.fillMaxWidth())
            when (draft.mode) {
                SearchMode.Auto -> {
                    Text(stringResource(R.string.search_auto_help), style = DshType.xs13, color = color.labelSecondary)
                    Text(stringResource(R.string.search_auto_fallback), style = DshType.xs13)
                    Box {
                        DButton(sourceLabel(draft.autoFallback), { picker = true }, variant = BtnVariant.Outline, enabled = !operation.busy)
                        DMenu(picker, { picker = false }) {
                            listOf(SearchSource.Off, SearchSource.BuiltinMagpie, SearchSource.Magpie, SearchSource.Tavily).forEach { fallback ->
                                MenuItem(sourceLabel(fallback), {
                                    form.update(draft.copy(autoFallback = fallback))
                                    picker = false
                                }, selected = fallback == draft.autoFallback, enabled = !operation.busy)
                            }
                        }
                    }
                }
                SearchMode.Gateway -> {
                    Text(stringResource(R.string.search_gateway_help), style = DshType.xs13, color = color.labelSecondary)
                    Text(stringResource(R.string.search_gateway_provider), style = DshType.xs13)
                    Box {
                        val label = chosenGateway?.name ?: stringResource(when {
                            draft.builtinGateway -> R.string.search_source_magpie_integrated
                            missingGateway -> R.string.search_gateway_unavailable
                            else -> R.string.search_gateway_manual
                        })
                        DButton(label, { picker = true }, variant = BtnVariant.Outline, enabled = !operation.busy)
                        DMenu(picker, { picker = false }) {
                            MenuItem(stringResource(R.string.search_source_magpie_integrated), {
                                form.update(draft.copy(gatewayProviderId = SearchSettings.BUILTIN_GATEWAY_ID))
                                picker = false
                            }, selected = draft.builtinGateway, enabled = !operation.busy)
                            availableGateways.forEach { provider ->
                                MenuItem(provider.name, {
                                    form.update(draft.copy(gatewayProviderId = provider.id))
                                    picker = false
                                }, selected = provider.id == draft.gatewayProviderId, enabled = !operation.busy)
                            }
                            MenuItem(stringResource(R.string.search_gateway_manual), {
                                form.update(draft.copy(gatewayProviderId = null))
                                picker = false
                            }, selected = draft.gatewayProviderId == null, enabled = !operation.busy)
                        }
                    }
                    if (chosenGateway != null) Text(chosenGateway.baseUrl, style = DshType.xs13, color = color.labelSecondary)
                }
                SearchMode.Independent -> {
                    Text(stringResource(R.string.search_source), style = DshType.xs13)
                    Box {
                        DButton(sourceLabel(source), { picker = true }, variant = BtnVariant.Outline, enabled = !operation.busy)
                        DMenu(picker, { picker = false }) {
                            listOf(SearchSource.Tavily, SearchSource.DeepSeek).forEach { choice ->
                                MenuItem(sourceLabel(choice), {
                                    form.update(draft.copy(independentSource = choice))
                                    picker = false
                                }, selected = source == choice, enabled = !operation.busy)
                            }
                        }
                    }
                }
            }
            if (draft.builtinGateway || draft.prefersBuiltin) {
                Text(stringResource(R.string.search_magpie_integrated_help), style = DshType.xs13, color = color.labelSecondary)
            }
            if (hasManualSource) {
                Text(stringResource(when (source) {
                    SearchSource.Magpie -> R.string.search_magpie_help
                    SearchSource.DeepSeek -> R.string.search_deepseek_help
                    else -> R.string.search_tavily_help
                }), style = DshType.xs13, color = color.labelSecondary)
                if (source == SearchSource.DeepSeek) {
                    SettingsRow(
                        stringResource(R.string.deepseek_official_title),
                        stringResource(if (officialKeySaved) R.string.search_key_saved else R.string.search_key_enter),
                        onClick = onManageOfficial,
                    )
                } else {
                    Text(stringResource(R.string.search_address), style = DshType.xs13)
                    DInput(address, { value ->
                        if (!operation.busy) {
                            form.update(if (source == SearchSource.Magpie) draft.copy(magpieBaseUrl = value)
                                else draft.copy(tavilyBaseUrl = value))
                            if (!sameSearchAddress(address, value)) form.key = ""
                        }
                    }, Modifier.fillMaxWidth(), placeholder = if (source == SearchSource.Magpie) "http://192.168.1.2:3425/v1" else "https://api.tavily.com",
                        keyboardType = KeyboardType.Uri)
                }
                if (source != SearchSource.DeepSeek) {
                    Text(stringResource(R.string.search_key), style = DshType.xs13)
                    DInput(form.key, { if (!operation.busy) { form.key = it; form.clearKey = false } }, Modifier.fillMaxWidth(), secret = true,
                        placeholder = stringResource(if (savedKeyMatchesAddress) R.string.search_key_saved else R.string.search_key_enter))
                    if (form.keySaved) DButton(stringResource(if (form.clearKey) R.string.search_key_cleared_pending else R.string.search_key_clear),
                        { form.clearKey = !form.clearKey; form.key = "" }, variant = BtnVariant.Ghost, enabled = !operation.busy)
                }
            }
            if (canTest) {
                Box {
                    DButton(stringResource(R.string.search_result_limit, draft.maxResults), { countMenu = true },
                        variant = BtnVariant.Outline, enabled = !operation.busy)
                    DMenu(countMenu, { countMenu = false }) {
                        listOf(3, 6, 10).forEach { count ->
                            MenuItem(count.toString(), { form.update(draft.copy(maxResults = count)); countMenu = false }, selected = draft.maxResults == count, enabled = !operation.busy)
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DButton(stringResource(R.string.search_save), {
                    viewModel.save(draft, form.key, form.clearKey, form::saved)
                }, enabled = !operation.busy && !missingGateway && (source != SearchSource.DeepSeek || officialKeySaved))
                if (canTest) DButton(stringResource(when {
                    draft.builtinGateway || draft.prefersBuiltin -> R.string.search_test_magpie_integrated
                    builtin -> R.string.search_test_builtin
                    draft.mode == SearchMode.Auto && !draft.autoPreferConfigured -> R.string.search_test_fallback
                    else -> R.string.search_test
                }),
                    { viewModel.test(draft, form.key, form.clearKey) },
                    variant = BtnVariant.Outline, enabled = !operation.busy && (source != SearchSource.DeepSeek || officialKeySaved))
                if (operation.busy && operation.cancellable) DButton(stringResource(R.string.search_cancel), viewModel::cancel, variant = BtnVariant.Ghost)
            }
            operation.message?.let { Text(it, style = DshType.xs13, color = if (operation.failed) color.error else color.labelSecondary) }
            if (!saved.enabled) Text(stringResource(R.string.search_disabled_help), style = DshType.xs13, color = color.labelSecondary)
        }
    }
}

@Composable
private fun modeLabel(mode: SearchMode): String = stringResource(when (mode) {
    SearchMode.Auto -> R.string.search_mode_auto
    SearchMode.Gateway -> R.string.search_mode_gateway
    SearchMode.Independent -> R.string.search_mode_independent
})

@Composable
private fun sourceLabel(source: SearchSource): String = stringResource(sourceLabelId(source))

internal fun sourceLabelId(source: SearchSource): Int = when (source) {
    SearchSource.Auto, SearchSource.Off -> R.string.search_source_none
    SearchSource.Magpie -> R.string.search_source_magpie
    SearchSource.Tavily -> R.string.search_source_tavily
    SearchSource.DeepSeek -> R.string.search_source_deepseek
    SearchSource.BuiltinMagpie -> R.string.search_source_magpie_integrated
}

