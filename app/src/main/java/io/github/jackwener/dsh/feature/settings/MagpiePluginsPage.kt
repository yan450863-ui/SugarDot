package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.SettingsRowIcon
import io.github.jackwener.dsh.core.magpie.MagpieGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import javax.inject.Inject

internal data class MagpiePluginEntry(
    val id: String,
    val name: String,
    val version: String,
    val sources: List<JSONObject>,
    val providers: List<JSONObject>,
    val enabled: Boolean,
) {
    fun matches(query: String, enabledOnly: Boolean): Boolean {
        if (enabledOnly && !enabled) return false
        val filter = query.trim()
        if (filter.isEmpty() || name.contains(filter, true) || id.contains(filter, true) || "旧版插件".contains(filter)) return true
        return (sources + providers).any { it.optString("name").contains(filter, true) || it.optString("id").contains(filter, true) }
    }
}

internal fun legacyPluginInventory(result: JSONObject): List<MagpiePluginEntry>? {
    if (result.optString("error").isNotBlank() || result.optJSONArray("plugins") == null) return null
    return result.pluginRows("plugins").mapNotNull { plugin ->
        if (!plugin.optBoolean("installed")) return@mapNotNull null
        val id = (plugin.opt("package") as? String)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val name = when (id) {
            "@guotree/magpie-websearch" -> "联网搜索"
            "@magpie-community/opencode-workbuddy-auth" -> "WorkBuddy"
            else -> (plugin.opt("name") as? String)?.takeIf(String::isNotBlank) ?: id
        }
        val sources = plugin.pluginRows("sources")
        val providers = plugin.pluginRows("providers")
        val enabled = plugin.optBoolean("enabled", sources.any { it.optBoolean("enabled") } ||
            providers.any { it.optBoolean("signedIn") && !it.optBoolean("off") })
        MagpiePluginEntry(id, name, plugin.optString("version"), sources, providers, enabled)
    }.distinctBy { it.id }
}

internal data class MagpieSignIn(val id: String, val instructions: String)

internal data class LegacyPluginState(
    val entries: List<MagpiePluginEntry>? = null,
    val busy: Boolean = false,
    val error: Int? = null,
    val signIn: MagpieSignIn? = null,
    val openUrl: String? = null,
) {
    fun updated(result: JSONObject, fallback: Int): LegacyPluginState {
        val installed = legacyPluginInventory(result) ?: return copy(error = fallback)
        return copy(entries = installed, error = null)
    }
}

@HiltViewModel
internal class MagpiePluginsViewModel @Inject constructor(private val gateway: MagpieGateway) : ViewModel() {
    private val mutable = MutableStateFlow(LegacyPluginState())
    val state = mutable.asStateFlow()
    private var loginJob: Job? = null

    fun refresh() = change(R.string.magpie_plugin_failed) { gateway.plugins() }

    fun remove(packageName: String) = change(R.string.magpie_plugin_remove_failed, syncModels = true) {
        gateway.removePlugin(packageName)
    }

    fun setSource(id: String, enabled: Boolean, key: String, url: String) = change(R.string.magpie_plugin_source_invalid) {
        gateway.savePluginSearchSource(JSONObject().put("id", id).put("enabled", enabled).put("key", key).put("url", url))
    }

    fun signIn(provider: String, method: Int, key: String = "") {
        if (mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, error = null)
        loginJob = viewModelScope.launch {
            try {
                val start = gateway.startPluginSignIn(provider, method, key)
                if (start.optString("error").isNotEmpty()) {
                    mutable.value = mutable.value.copy(error = R.string.magpie_plugin_sign_in_failed)
                    return@launch
                }
                if (start.optString("state") != "done") {
                    val id = start.optString("id")
                    if (id.isBlank()) {
                        mutable.value = mutable.value.copy(error = R.string.magpie_plugin_sign_in_start_failed)
                        return@launch
                    }
                    mutable.value = mutable.value.copy(
                        signIn = MagpieSignIn(id, start.optString("instructions")),
                        openUrl = start.optString("url").takeIf(String::isNotBlank),
                    )
                    if (!poll(id)) return@launch
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.value = mutable.value.copy(error = R.string.magpie_plugin_sign_in_failed)
                return@launch
            } finally {
                mutable.value = mutable.value.copy(busy = false, signIn = null, openUrl = null)
            }
            change(R.string.magpie_plugin_failed, syncModels = true) { gateway.plugins() }
        }
    }

    fun cancelSignIn() {
        val current = mutable.value.signIn ?: return
        loginJob?.cancel()
        viewModelScope.launch { runCatching { gateway.cancelPluginSignIn(current.id) } }
    }

    fun clearUrl() {
        mutable.value = mutable.value.copy(openUrl = null)
    }

    fun browserFailed() {
        cancelSignIn()
        mutable.value = mutable.value.copy(error = R.string.magpie_plugin_sign_in_start_failed)
    }

    private suspend fun poll(id: String): Boolean {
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
                "done" -> return true
                "failed" -> {
                    mutable.value = mutable.value.copy(error = R.string.magpie_plugin_sign_in_failed)
                    return false
                }
                "canceled", "unknown" -> return false
            }
        }
        mutable.value = mutable.value.copy(error = R.string.magpie_plugin_sign_in_timeout)
        return false
    }

    private fun change(fallback: Int, syncModels: Boolean = false, action: suspend () -> JSONObject) {
        if (mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val result = action()
                mutable.value = mutable.value.updated(result, fallback)
                if (syncModels && mutable.value.error == null) runCatching { gateway.settings() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.value = mutable.value.copy(error = fallback)
            } finally {
                mutable.value = mutable.value.copy(busy = false)
            }
        }
    }
}

private fun JSONObject.pluginRows(key: String): List<JSONObject> = optJSONArray(key)?.let { array ->
    (0 until array.length()).mapNotNull(array::optJSONObject)
}.orEmpty()

@Composable
internal fun MagpiePluginsPage(onBack: () -> Unit, embedded: Boolean = false) {
    if (embedded) {
        LegacyInstalledPlugins("")
        return
    }
    SettingsPage(stringResource(R.string.ext_installed_tag), onBack) {
        var query by rememberSaveable { mutableStateOf("") }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsField(query, { query = it }, stringResource(R.string.magpie_plugin_filter))
            LegacyPluginList(query, enabledOnly = false, standalone = true)
        }
    }
}

@Composable
internal fun LegacyInstalledPlugins(query: String, enabledOnly: Boolean = false) {
    if (BuildConfig.HAS_MAGPIE) LegacyPluginList(query, enabledOnly, standalone = false)
}

@Composable
private fun LegacyPluginList(query: String, enabledOnly: Boolean, standalone: Boolean) {
    val vm: MagpiePluginsViewModel = hiltViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val uri = LocalUriHandler.current
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(vm) { vm.refresh() }
    LaunchedEffect(state.openUrl) {
        state.openUrl?.let { url ->
            vm.clearUrl()
            runCatching { uri.openUri(url) }.onFailure { vm.browserFailed() }
        }
    }
    val entries = state.entries
    val matches = entries.orEmpty().filter { it.matches(query, enabledOnly) }
    val detail = entries?.firstOrNull { it.id == selected }
    LaunchedEffect(entries, selected) {
        if (entries != null && detail == null) selected = null
    }
    if (matches.isNotEmpty()) {
        SettingsCard {
            matches.forEachIndexed { index, entry ->
                val manage = { selected = entry.id }
                val summary = listOf("旧版插件", "原设置已保留", entry.version).filter(String::isNotBlank).joinToString(" · ")
                SettingsRow(entry.name, summary, divider = index > 0, onClick = manage,
                    leading = { SettingsRowIcon(R.drawable.dsw_cordis_plugin_outline) },
                    trailing = { DButton(stringResource(R.string.sugar_manage), manage, variant = BtnVariant.Outline, size = BtnSize.Sm) })
            }
        }
    } else if (standalone && state.error == null) {
        Text(when {
            entries == null -> stringResource(R.string.loading)
            entries.isEmpty() -> "没有已安装的旧版插件"
            else -> stringResource(R.string.magpie_plugin_no_results)
        }, style = DshType.s14, color = Dsh.colors.labelSecondary)
    }
    if (detail != null) {
        key(detail.id) { MagpiePluginDetails(detail, state, vm) { selected = null } }
    } else {
        state.error?.let { LegacyPluginError(it, vm::refresh) }
    }
    state.signIn?.let { signIn ->
        DDialog(vm::cancelSignIn, stringResource(R.string.magpie_plugin_sign_in_waiting), buttons = {
            DButton(stringResource(R.string.magpie_plugin_sign_in_cancel), vm::cancelSignIn, variant = BtnVariant.Outline)
        }) {
            if (signIn.instructions.isNotBlank()) Text(signIn.instructions, style = DshType.s14)
            Text(stringResource(R.string.magpie_plugin_sign_in_hint), style = DshType.s14)
        }
    }
}

@Composable
private fun LegacyPluginError(message: Int, refresh: () -> Unit) {
    SettingsRow(stringResource(message), divider = false, titleColor = Dsh.colors.error,
        trailing = { DButton(stringResource(R.string.magpie_refresh), refresh, variant = BtnVariant.Ghost) })
}

@Composable
private fun MagpiePluginDetails(
    entry: MagpiePluginEntry,
    state: LegacyPluginState,
    vm: MagpiePluginsViewModel,
    close: () -> Unit,
) {
    val sources = entry.sources
    val providers = entry.providers
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var sourceId by rememberSaveable { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf<JSONObject?>(null) }
    var keyFor by remember { mutableStateOf<Pair<String, Int>?>(null) }
    DDialog(close, entry.name, buttons = {
        DButton(stringResource(R.string.ext_uninstall), { confirmRemove = true }, variant = BtnVariant.Outline, enabled = !state.busy)
        DButton(stringResource(R.string.close), close)
    }) {
        Text(listOf(entry.id, entry.version).filter(String::isNotBlank).joinToString(" · "), style = DshType.xs13)
        if (state.busy) Text(stringResource(R.string.magpie_plugin_working), style = DshType.s14)
        state.error?.let { LegacyPluginError(it, vm::refresh) }
        if (sources.isEmpty() && providers.isEmpty() && state.error == null) {
            DButton(stringResource(R.string.magpie_refresh), vm::refresh, variant = BtnVariant.Outline, enabled = !state.busy)
        }
        if (providers.isNotEmpty()) {
            Text(stringResource(R.string.magpie_plugin_providers), style = DshType.xs13m)
            SettingsCard {
                providers.forEachIndexed { index, provider ->
                    val user = provider.optString("user")
                    val status = if (provider.optBoolean("signedIn")) {
                        stringResource(R.string.magpie_plugin_signed_in_as, user.ifBlank { provider.optString("name") })
                    } else {
                        stringResource(R.string.magpie_plugin_not_signed_in)
                    }
                    val canSignIn = !state.busy && provider.pluginRows("methods").isNotEmpty()
                    val login = { chooseSignIn(provider, vm, { choosing = it }, { keyFor = it }) }
                    SettingsRow(provider.optString("name").ifBlank { provider.optString("id") }, status, divider = index > 0,
                        onClick = if (canSignIn) login else null, trailing = {
                            if (canSignIn) DButton(
                                if (provider.optBoolean("signedIn")) "重新登录" else stringResource(R.string.magpie_plugin_sign_in),
                                login, variant = BtnVariant.Ghost, size = BtnSize.Sm,
                            )
                        })
                }
            }
            Text(stringResource(R.string.magpie_plugin_models_hint), style = DshType.s14, color = Dsh.colors.labelSecondary)
        }
        if (sources.isNotEmpty()) {
            Text(stringResource(R.string.magpie_plugin_sources), style = DshType.xs13m)
            SettingsCard {
                sources.sortedWith(compareByDescending<JSONObject> { it.optBoolean("enabled") }
                    .thenByDescending { it.optBoolean("keyOptional") }.thenBy { it.optString("name") }).forEachIndexed { index, source ->
                    val id = source.optString("id")
                    val name = source.optString("name").ifBlank { id }
                    val status = when {
                        source.optBoolean("enabled") -> R.string.magpie_plugin_enabled
                        source.optBoolean("hasKey") -> R.string.ext_status_disabled
                        source.optBoolean("keyOptional") -> R.string.magpie_plugin_no_key
                        else -> R.string.magpie_plugin_needs_key
                    }
                    SettingsRow(name, stringResource(status), divider = index > 0,
                        onClick = if (state.busy) null else ({ sourceId = id }), trailing = {
                            Box(Modifier.semantics { contentDescription = name }) {
                                DSwitch(source.optBoolean("enabled"), { enabled ->
                                    if (enabled && !source.canEnableLegacySource()) sourceId = id
                                    else vm.setSource(id, enabled, "", source.optString("url"))
                                }, enabled = !state.busy)
                            }
                        })
                }
            }
        }
    }
    if (confirmRemove) DDialog({ confirmRemove = false }, stringResource(R.string.ext_uninstall), buttons = {
        DButton(stringResource(R.string.cancel), { confirmRemove = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.ext_uninstall), {
            confirmRemove = false
            vm.remove(entry.id)
        }, variant = BtnVariant.Danger, enabled = !state.busy)
    }) { Text("卸载「${entry.name}」后，依赖它的功能将不可用，且无法从这里重新安装。", style = DshType.s14) }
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
                        if (method.needsPluginKey()) {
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

private fun JSONObject.needsPluginKey() = optString("type") == "api" && !optBoolean("keyless")

private fun chooseSignIn(
    provider: JSONObject,
    vm: MagpiePluginsViewModel,
    choose: (JSONObject) -> Unit,
    key: (Pair<String, Int>) -> Unit,
) {
    val methods = provider.pluginRows("methods")
    val only = methods.singleOrNull()
    if (only != null) {
        if (only.needsPluginKey()) key(provider.optString("id") to 0)
        else vm.signIn(provider.optString("id"), 0)
        return
    }
    choose(provider)
}

internal fun JSONObject.canEnableLegacySource(key: String = "", url: String = optString("url")): Boolean =
    (optBoolean("keyOptional") || optBoolean("hasKey") || key.isNotBlank()) && (!optBoolean("needUrl") || url.isNotBlank())

@Composable
private fun MagpiePluginSourceDialog(source: JSONObject, onClose: () -> Unit, save: (Boolean, String, String) -> Unit) {
    val hasKey = source.optBoolean("hasKey")
    val keyOptional = source.optBoolean("keyOptional")
    val needUrl = source.optBoolean("needUrl")
    var key by remember { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf(source.optString("url")) }
    DDialog(onClose, source.optString("name"), buttons = {
        if (source.optBoolean("enabled")) {
            DButton(stringResource(R.string.ext_disable), { save(false, "", "") }, variant = BtnVariant.Outline)
        } else {
            DButton(stringResource(R.string.cancel), onClose, variant = BtnVariant.Outline)
        }
        DButton(stringResource(R.string.magpie_plugin_enable), { save(true, key, url) },
            enabled = source.canEnableLegacySource(key, url))
    }) {
        if (keyOptional) Text(stringResource(R.string.magpie_plugin_no_key), style = DshType.s14)
        SettingsField(key, { key = it }, stringResource(
            if (hasKey) R.string.magpie_plugin_key_saved else R.string.magpie_plugin_key),
            secret = true)
        if (needUrl) SettingsField(url, { url = it }, stringResource(R.string.magpie_plugin_url))
    }
}
