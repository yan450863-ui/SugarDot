package io.github.jackwener.dsh.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshMarkdown
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.magpie.MagpieGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import javax.inject.Inject

private const val WEB_SEARCH_PACKAGE = "@guotree/magpie-websearch"
private const val WEB_SEARCH_NAME = "magpie-websearch"

internal data class MagpiePluginEntry(
    val id: String,
    val name: String,
    val summary: String,
    val providers: List<String> = emptyList(),
)

internal data class MagpieSignIn(val id: String, val provider: String, val instructions: String)

internal data class PluginMessage(val res: Int? = null, val text: String? = null)

@HiltViewModel
internal class MagpiePluginsViewModel @Inject constructor(private val gateway: MagpieGateway) : ViewModel() {
    private val inventory = MutableStateFlow<Map<String, JSONObject>>(emptyMap())
    val state = inventory.asStateFlow()
    private val catalog = MutableStateFlow<List<MagpiePluginEntry>?>(null)
    val entries = catalog.asStateFlow()
    private val pending = MutableStateFlow<String?>(null)
    val busy = pending.asStateFlow()
    private val failure = MutableStateFlow<PluginMessage?>(null)
    val error = failure.asStateFlow()
    private val running = MutableStateFlow<MagpieSignIn?>(null)
    val signIn = running.asStateFlow()
    private val link = MutableStateFlow<String?>(null)
    val openUrl = link.asStateFlow()
    private val allowed = MutableStateFlow<Set<String>>(emptySet())
    val supported = allowed.asStateFlow()

    fun refresh() = change(R.string.magpie_plugin_failed) { gateway.plugins() }

    suspend fun market(language: String) {
        catalog.value = null
        catalog.value = try {
            gateway.pluginMarket().pluginRows("entries").map {
                val id = it.getString("package")
                val summaries = it.optJSONObject("summary")
                val providers = it.optJSONArray("providers")?.let { array ->
                    (0 until array.length()).mapNotNull { i -> array.optString(i).takeIf(String::isNotBlank) }
                }.orEmpty()
                MagpiePluginEntry(id, it.optString("name").ifBlank { id },
                    summaries?.optString(language)?.ifBlank { summaries.optString("en") }.orEmpty(), providers)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun readme(id: String, language: String): String = try {
        gateway.pluginReadme(id, language).optString("readme")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ""
    }

    fun install(packageName: String) = change(R.string.magpie_plugin_install_failed) { gateway.installPlugin(packageName) }
    fun remove(packageName: String) = change(R.string.magpie_plugin_remove_failed) { gateway.removePlugin(packageName) }

    fun setSource(id: String, enabled: Boolean, key: String, url: String) = change(R.string.magpie_plugin_source_invalid) {
        gateway.savePluginSearchSource(JSONObject().put("id", id).put("enabled", enabled).put("key", key).put("url", url))
    }

    /** Starts a sign-in: the browser page for an OAuth method, done at once for a key. */
    fun signIn(provider: String, method: Int, key: String = "") {
        if (pending.value != null || running.value != null) return
        pending.value = provider
        failure.value = null
        viewModelScope.launch {
            try {
                val start = gateway.startPluginSignIn(provider, method, key)
                val problem = start.optString("error")
                if (problem.isNotEmpty()) {
                    failure.value = PluginMessage(text = problem)
                    return@launch
                }
                if (start.optString("state") == "done") {
                    adopt(gateway.plugins())
                    runCatching { gateway.settings() }
                    return@launch
                }
                val id = start.optString("id")
                if (id.isBlank()) {
                    failure.value = PluginMessage(R.string.magpie_plugin_sign_in_start_failed)
                    return@launch
                }
                running.value = MagpieSignIn(id, provider, start.optString("instructions"))
                start.optString("url").takeIf(String::isNotEmpty)?.let { link.value = it }
                // The sign-in runs on its own; the page is not "working" on
                // anything while the browser has it.
                pending.value = null
                poll(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure.value = PluginMessage(R.string.magpie_plugin_sign_in_start_failed)
            } finally {
                pending.value = null
            }
        }
    }

    fun cancelSignIn() {
        val current = running.value ?: return
        running.value = null
        viewModelScope.launch { runCatching { gateway.cancelPluginSignIn(current.id) } }
    }

    fun clearUrl() {
        link.value = null
    }

    // An OAuth sign-in finishes on the plugin's own clock (five minutes at
    // most); the page shows it as done as soon as the account is there.
    private suspend fun poll(id: String) {
        repeat(300) {
            delay(1_000)
            val status = try {
                gateway.pluginSignInStatus(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@repeat
            }
            when (status.optString("state")) {
                "done" -> {
                    running.value = null
                    adopt(gateway.plugins())
                    runCatching { gateway.settings() }
                    return
                }
                "failed" -> {
                    running.value = null
                    failure.value = PluginMessage(text = status.optString("error").ifBlank { null })
                    return
                }
                "canceled", "unknown" -> {
                    running.value = null
                    return
                }
            }
        }
        running.value = null
        failure.value = PluginMessage(R.string.magpie_plugin_sign_in_timeout)
    }

    private fun change(fallback: Int, action: suspend () -> JSONObject) {
        if (pending.value != null) return
        pending.value = "change"
        failure.value = null
        viewModelScope.launch {
            try {
                val result = action()
                adopt(result)
                failure.value = when (result.optString("error")) {
                    "" -> null
                    "load_failed" -> PluginMessage(R.string.magpie_plugin_load_failed)
                    "install_failed" -> PluginMessage(R.string.magpie_plugin_install_failed)
                    "remove_failed" -> PluginMessage(R.string.magpie_plugin_remove_failed)
                    else -> PluginMessage(fallback)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure.value = PluginMessage(fallback)
            } finally {
                pending.value = null
            }
        }
    }

    private fun adopt(result: JSONObject) {
        result.optJSONArray("supported")?.let { array ->
            allowed.value = (0 until array.length()).mapNotNull(array::optJSONObject)
                .map { it.optString("package") }.filter(String::isNotBlank).toSet()
        }
        val array = result.optJSONArray("plugins") ?: return
        inventory.value = (0 until array.length()).mapNotNull(array::optJSONObject)
            .associateBy { it.optString("package") }
    }
}

private fun JSONObject.pluginRows(key: String): List<JSONObject> = optJSONArray(key)?.let { array ->
    (0 until array.length()).mapNotNull(array::optJSONObject)
}.orEmpty()

@Composable
internal fun MagpiePluginsPage(onBack: () -> Unit, embedded: Boolean = false) {
    val vm: MagpiePluginsViewModel = hiltViewModel()
    val inventory by vm.state.collectAsStateWithLifecycle()
    val catalog by vm.entries.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val signIn by vm.signIn.collectAsStateWithLifecycle()
    val openUrl by vm.openUrl.collectAsStateWithLifecycle()
    val supportedPackages by vm.supported.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    val uri = LocalUriHandler.current
    val searchEntry = MagpiePluginEntry(WEB_SEARCH_PACKAGE, WEB_SEARCH_NAME, stringResource(R.string.magpie_plugin_search_summary))
    var query by rememberSaveable { mutableStateOf("") }
    var showMarket by rememberSaveable { mutableStateOf(!embedded) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var marketAttempt by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(vm) { vm.refresh() }
    LaunchedEffect(vm, locale.language, marketAttempt) { vm.market(locale.language) }
    LaunchedEffect(openUrl) {
        openUrl?.let { url ->
            vm.clearUrl()
            runCatching { uri.openUri(url) }
        }
    }
    val entries = listOf(searchEntry) + catalog.orEmpty().filterNot { it.id == WEB_SEARCH_PACKAGE }
    val detail = entries.firstOrNull { it.id == selected }
    val closeDetail = { selected = null }
    BackHandler(detail != null, closeDetail)
    if (detail != null) {
        val content: @Composable () -> Unit = {
            if (embedded) DButton(stringResource(R.string.back), closeDetail, variant = BtnVariant.Ghost)
            MagpiePluginDetails(detail, locale.toLanguageTag(), inventory, busy, error, signIn, supportedPackages, vm)
        }
        if (embedded) content() else SettingsPage(detail.name, closeDetail, content = content)
    } else {
        val content: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    io.github.jackwener.dsh.core.designsystem.Segmented(
                        listOf(stringResource(R.string.ext_installed_tag), stringResource(R.string.ext_market_tab)),
                        if (showMarket) 1 else 0, { showMarket = it == 1 }, modifier = Modifier.weight(1f))
                    DButton(stringResource(R.string.magpie_refresh), vm::refresh, variant = BtnVariant.Ghost, enabled = busy == null)
                }
                SettingsField(query, { query = it }, stringResource(R.string.magpie_plugin_filter))
                val filter = query.trim()
                val matches = entries.filter { entry ->
                    (showMarket || inventory[entry.id]?.optBoolean("installed") == true) &&
                        listOf(entry.name, entry.id, entry.summary).any { it.contains(filter, ignoreCase = true) }
                }
                SettingsCard {
                    matches.forEachIndexed { index, entry ->
                        val supported = entry.id == WEB_SEARCH_PACKAGE || entry.id in supportedPackages
                        val label = when {
                            !supported -> stringResource(R.string.settings_unverified)
                            inventory[entry.id]?.optBoolean("installed") == true -> stringResource(R.string.magpie_plugin_installed)
                            else -> stringResource(R.string.magpie_plugin_mobile)
                        }
                        SettingsRow(entry.name, label, divider = index > 0, onClick = { selected = entry.id })
                    }
                    if (matches.isEmpty() && catalog != null) {
                        SettingsRow(stringResource(R.string.magpie_plugin_no_results), divider = false)
                    }
                    if (catalog == null) SettingsRow(stringResource(R.string.loading), divider = false)
                }
                if (catalog?.isEmpty() == true) {
                    DButton(stringResource(R.string.magpie_plugin_retry_catalog), { marketAttempt++ }, variant = BtnVariant.Outline)
                }
            }
        }
        if (embedded) content() else SettingsPage(stringResource(R.string.magpie_plugins), onBack, content = content)
    }
}

@Composable
private fun MagpiePluginDetails(
    entry: MagpiePluginEntry,
    language: String,
    inventory: Map<String, JSONObject>,
    busy: String?,
    error: PluginMessage?,
    signIn: MagpieSignIn?,
    supportedPackages: Set<String>,
    vm: MagpiePluginsViewModel,
) {
    val plugin = inventory[entry.id]
    val supported = entry.id == WEB_SEARCH_PACKAGE || entry.id in supportedPackages
    val installed = supported && plugin?.optBoolean("installed") == true
    val version = plugin?.optString("version").orEmpty()
    val sources = plugin?.pluginRows("sources").orEmpty()
    val providers = plugin?.pluginRows("providers").orEmpty()
    var readme by rememberSaveable(entry.id, language) { mutableStateOf<String?>(null) }
    var confirmInstall by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var sourceId by rememberSaveable { mutableStateOf<String?>(null) }
    var readmeAttempt by rememberSaveable { mutableStateOf(0) }
    var choosing by remember { mutableStateOf<JSONObject?>(null) }
    var keyFor by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val uri = LocalUriHandler.current
    LaunchedEffect(entry.id, language, readmeAttempt) { readme = vm.readme(entry.id, language).take(60_000) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard {
            SettingsRow(entry.id, entry.summary.takeIf(String::isNotBlank), divider = false)
            if (supported) SettingsRow(version.ifBlank { "—" }, "MIT", divider = false)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DButton("npm", { uri.openUri("https://www.npmjs.com/package/${android.net.Uri.encode(entry.id, "@/")}") },
                variant = BtnVariant.Outline)
            if (entry.id == WEB_SEARCH_PACKAGE) {
                DButton(stringResource(R.string.magpie_plugin_source_code),
                    { uri.openUri("https://github.com/guotree/magpie-websearch") }, variant = BtnVariant.Outline)
            }
        }
        when {
            !supported -> Text(stringResource(R.string.magpie_plugin_desktop), style = DshType.s14, color = Dsh.colors.labelSecondary)
            busy != null -> Text(stringResource(R.string.magpie_plugin_working), style = DshType.s14, color = Dsh.colors.labelSecondary)
            plugin == null -> DButton(stringResource(R.string.magpie_refresh), vm::refresh, variant = BtnVariant.Outline)
            else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!installed) {
                    DButton(stringResource(R.string.magpie_plugin_install), { confirmInstall = true })
                } else {
                    DButton(stringResource(R.string.ext_uninstall), { confirmRemove = true }, variant = BtnVariant.Outline)
                }
            }
        }
        error?.let { message ->
            Text(message.text ?: stringResource(message.res ?: R.string.magpie_plugin_failed),
                style = DshType.s14, color = Dsh.colors.error)
        }
        if (installed && providers.isNotEmpty()) {
            SettingsGroupTitle(stringResource(R.string.magpie_plugin_providers))
            SettingsCard {
                providers.forEachIndexed { index, provider ->
                    val user = provider.optString("user")
                    val status = if (provider.optBoolean("signedIn")) {
                        stringResource(R.string.magpie_plugin_signed_in_as, user.ifBlank { provider.optString("name") })
                    } else {
                        stringResource(R.string.magpie_plugin_not_signed_in)
                    }
                    SettingsRow(provider.optString("name"), status, divider = index > 0,
                        onClick = if (busy != null || signIn != null) null else ({ chooseSignIn(provider, vm, { choosing = it }, { keyFor = it }) }))
                }
            }
            Text(stringResource(R.string.magpie_plugin_models_hint), style = DshType.s14, color = Dsh.colors.labelSecondary)
        }
        if (signIn != null) {
            SettingsCard {
                Text(stringResource(R.string.magpie_plugin_sign_in_waiting), style = DshType.s14)
                if (signIn.instructions.isNotBlank()) {
                    Text(signIn.instructions, style = DshType.s14, color = Dsh.colors.labelSecondary)
                }
                Text(stringResource(R.string.magpie_plugin_sign_in_hint), style = DshType.s14, color = Dsh.colors.labelSecondary)
                DButton(stringResource(R.string.magpie_plugin_sign_in_cancel), vm::cancelSignIn, variant = BtnVariant.Outline)
            }
        }
        if (installed && sources.isNotEmpty()) {
            SettingsGroupTitle(stringResource(R.string.magpie_plugin_sources))
            SettingsCard {
                sources.sortedWith(compareByDescending<JSONObject> { it.optBoolean("enabled") }
                    .thenByDescending { it.optBoolean("keyOptional") }.thenBy { it.optString("name") }).forEachIndexed { index, source ->
                    val status = when {
                        source.optBoolean("enabled") -> R.string.magpie_plugin_enabled
                        source.optBoolean("keyOptional") -> R.string.magpie_plugin_no_key
                        else -> R.string.magpie_plugin_needs_key
                    }
                    SettingsRow(source.optString("name"), stringResource(status), divider = index > 0,
                        onClick = if (busy != null) null else ({ sourceId = source.optString("id") }))
                }
            }
        }
        SettingsGroupTitle("README")
        val description = readme
        when {
            description == null -> Text(stringResource(R.string.loading))
            description.isBlank() -> DButton(stringResource(R.string.magpie_plugin_retry_readme), { readmeAttempt++ }, variant = BtnVariant.Outline)
            else -> DshMarkdown(description, Modifier.padding(horizontal = 4.dp), offlinePreview = true)
        }
    }
    if (confirmInstall) DDialog({ confirmInstall = false }, stringResource(R.string.magpie_plugin_install), buttons = {
        DButton(stringResource(R.string.cancel), { confirmInstall = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.magpie_plugin_install), {
            confirmInstall = false
            vm.install(entry.id)
        })
    }) { Text(stringResource(R.string.magpie_plugin_install_confirm, entry.id, version.ifBlank { "—" }), style = DshType.s14) }
    if (confirmRemove) DDialog({ confirmRemove = false }, stringResource(R.string.ext_uninstall), buttons = {
        DButton(stringResource(R.string.cancel), { confirmRemove = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.ext_uninstall), { confirmRemove = false; vm.remove(entry.id) }, variant = BtnVariant.Danger)
    }) { Text(stringResource(R.string.ext_uninstall_confirm, entry.name), style = DshType.s14) }
    choosing?.let { provider ->
        val methods = provider.pluginRows("methods")
        DDialog({ choosing = null }, stringResource(R.string.magpie_plugin_sign_in_choose), buttons = {
            DButton(stringResource(R.string.cancel), { choosing = null }, variant = BtnVariant.Outline)
        }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(provider.optString("name"), style = DshType.s14)
                methods.forEachIndexed { index, method ->
                    val label = method.optString("label").ifBlank { method.optString("type") }
                    DButton(label, {
                        choosing = null
                        if (method.optString("type") == "api") {
                            keyFor = provider.optString("id") to index
                        } else {
                            vm.signIn(provider.optString("id"), index)
                        }
                    }, variant = BtnVariant.Outline)
                }
            }
        }
    }
    keyFor?.let { (provider, method) ->
        var key by remember(provider, method) { mutableStateOf("") }
        DDialog({ keyFor = null }, stringResource(R.string.magpie_plugin_sign_in), buttons = {
            DButton(stringResource(R.string.cancel), { keyFor = null }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.magpie_plugin_sign_in), {
                keyFor = null
                vm.signIn(provider, method, key)
            }, enabled = key.isNotBlank())
        }) {
            SettingsField(key, { key = it }, stringResource(R.string.magpie_plugin_key), secret = true)
        }
    }
    sources.firstOrNull { it.optString("id") == sourceId }?.let { source ->
        MagpiePluginSourceDialog(source, { sourceId = null }) { enabled, key, url ->
            sourceId = null
            vm.setSource(source.optString("id"), enabled, key, url)
        }
    }
}

// A provider with one way in signs in as soon as it is tapped; with more,
// the ways are offered first.
private fun chooseSignIn(
    provider: JSONObject,
    vm: MagpiePluginsViewModel,
    choose: (JSONObject) -> Unit,
    key: (Pair<String, Int>) -> Unit,
) {
    val methods = provider.pluginRows("methods")
    val only = methods.singleOrNull()
    if (only != null) {
        if (only.optString("type") == "api") key(provider.optString("id") to 0)
        else vm.signIn(provider.optString("id"), 0)
        return
    }
    choose(provider)
}

@Composable
private fun MagpiePluginSourceDialog(source: JSONObject, onClose: () -> Unit, save: (Boolean, String, String) -> Unit) {
    val hasKey = source.optBoolean("hasKey")
    val keyOptional = source.optBoolean("keyOptional")
    val needUrl = source.optBoolean("needUrl")
    var key by remember { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf(source.optString("url")) }
    DDialog(onClose, source.optString("name"), buttons = {
        if (source.optBoolean("enabled")) {
            DButton(stringResource(R.string.off), { save(false, "", "") }, variant = BtnVariant.Outline)
        } else {
            DButton(stringResource(R.string.cancel), onClose, variant = BtnVariant.Outline)
        }
        DButton(stringResource(R.string.magpie_plugin_enable), { save(true, key, url) },
            enabled = (keyOptional || hasKey || key.isNotBlank()) && (!needUrl || url.isNotBlank()))
    }) {
        if (keyOptional) Text(stringResource(R.string.magpie_plugin_no_key), style = DshType.s14)
        SettingsField(key, { key = it }, stringResource(
            if (hasKey) R.string.magpie_plugin_key_saved else R.string.magpie_plugin_key),
            secret = true)
        if (needUrl) SettingsField(url, { url = it }, stringResource(R.string.magpie_plugin_url))
    }
}
