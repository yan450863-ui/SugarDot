package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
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
    val update: String? = null,
) {
    fun matches(query: String, enabledOnly: Boolean): Boolean {
        if (enabledOnly && !enabled) return false
        val filter = query.trim()
        if (filter.isEmpty() || name.contains(filter, true) || id.contains(filter, true) || "插件".contains(filter) || "Magpie".contains(filter, true)) return true
        return (sources + providers).any { it.optString("name").contains(filter, true) || it.optString("id").contains(filter, true) }
    }
}

internal fun legacyPluginInventory(result: JSONObject): List<MagpiePluginEntry>? {
    if (result.optString("error").isNotBlank() || result.optJSONArray("plugins") == null) return null
    val supported = result.pluginRows("supported").associate { it.optString("package") to it.optString("version") }
    return result.pluginRows("plugins").mapNotNull { plugin ->
        if (!plugin.optBoolean("installed")) return@mapNotNull null
        val id = (plugin.opt("package") as? String)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        if (id == "@guotree/magpie-websearch") return@mapNotNull null
        val name = when (id) {
            "@magpie-community/opencode-workbuddy-auth" -> "WorkBuddy"
            else -> (plugin.opt("name") as? String)?.takeIf(String::isNotBlank) ?: id
        }
        val sources = plugin.pluginRows("sources")
        val providers = plugin.pluginRows("providers")
        val enabled = plugin.optBoolean("enabled", sources.any { it.optBoolean("enabled") } ||
            providers.any { it.optBoolean("signedIn") && !it.optBoolean("off") })
        val version = plugin.optString("version")
        val update = supported[id]?.takeIf { target ->
            val current = version.split('.').map { it.toIntOrNull() }
            val next = target.split('.').map { it.toIntOrNull() }
            current.size == 3 && next.size == 3 && null !in current && null !in next &&
                current.indices.firstOrNull { current[it] != next[it] }?.let { next[it]!! > current[it]!! } == true
        }
        MagpiePluginEntry(id, name, version, sources, providers, enabled, update)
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

    fun updatePlugin(entry: MagpiePluginEntry) {
        if (entry.update != null) change(R.string.magpie_plugin_install_failed, syncModels = true) {
            gateway.installPlugin(entry.id)
        }
    }

    fun remove(packageName: String) = change(R.string.magpie_plugin_remove_failed, syncModels = true) {
        gateway.removePlugin(packageName)
    }

    fun signIn(provider: String, method: Int, key: String = "", signedIn: () -> Unit = {}) {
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
            signedIn()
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
internal fun MagpiePluginsPage(onBack: () -> Unit, initialPackage: String? = null) {
    val vm: MagpiePluginsViewModel = hiltViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.refresh() }
    var selected by rememberSaveable(initialPackage) { mutableStateOf(initialPackage) }
    SettingsPage(stringResource(R.string.ext_installed_tag), onBack) {
        var query by rememberSaveable { mutableStateOf("") }
        SettingsSearch(query, hintId = R.string.magpie_plugin_filter) { query = it }
        val entries = state.entries.orEmpty().filter { it.matches(query, false) }
        when {
            entries.isNotEmpty() -> SettingsCard(Modifier.padding(top = 12.dp)) {
                entries.forEachIndexed { index, entry ->
                    SettingsRow(entry.name, entry.summary(), divider = index > 0, onClick = { selected = entry.id },
                        leading = { SettingsRowIcon(R.drawable.dsw_cordis_plugin_outline) },
                        trailing = { DIcon(R.drawable.dsw_chevron_right_outline, tint = Dsh.colors.labelSecondary) })
                }
            }
            state.busy -> SettingsRow(stringResource(R.string.ext_list_loading), divider = false, trailing = { Spinner() })
            state.entries != null && state.error == null -> SettingsRow(stringResource(R.string.magpie_plugin_no_results), divider = false)
        }
        PluginDialogs(vm, state, selected) { selected = null }
    }
}

@Composable
internal fun MagpiePluginEntry.summary(): String = listOfNotNull(
    stringResource(if (enabled) R.string.enabled else R.string.ext_status_disabled),
    version.takeIf(String::isNotBlank),
    update?.let { stringResource(R.string.ext_update_to, it) },
).joinToString(" · ")

@Composable
internal fun PluginDialogs(vm: MagpiePluginsViewModel, state: LegacyPluginState, selected: String?, close: () -> Unit) {
    val uri = LocalUriHandler.current
    LaunchedEffect(state.openUrl) {
        state.openUrl?.let { url ->
            vm.clearUrl()
            runCatching { uri.openUri(url) }.onFailure { vm.browserFailed() }
        }
    }
    val detail = state.entries?.firstOrNull { it.id == selected }
    LaunchedEffect(state.entries, selected) { if (selected != null && state.entries != null && detail == null) close() }
    if (detail != null) key(detail.id) { MagpiePluginDetails(detail, state, vm, close) }
    else state.error?.let { LegacyPluginError(it, vm::refresh) }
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
    var choosing by remember { mutableStateOf<JSONObject?>(null) }
    var keyFor by remember { mutableStateOf<Pair<String, Int>?>(null) }
    DDialog(close, entry.name, buttons = {
        DButton(stringResource(R.string.ext_uninstall), { confirmRemove = true }, variant = BtnVariant.Outline, enabled = !state.busy)
        DButton(stringResource(R.string.close), close)
    }) {
        Text(listOf(entry.id, entry.version, stringResource(if (entry.enabled) R.string.enabled else R.string.ext_status_disabled))
            .filter(String::isNotBlank).joinToString(" · "), style = DshType.xs13)
        entry.update?.let { version ->
            DButton(stringResource(R.string.ext_update_to, version), { vm.updatePlugin(entry) }, enabled = !state.busy)
        }
        if (state.busy) Text(stringResource(R.string.magpie_plugin_working), style = DshType.s14)
        state.error?.let { LegacyPluginError(it, vm::refresh) }
        if (sources.isEmpty() && providers.isEmpty() && state.error == null) {
            DButton(stringResource(R.string.magpie_refresh), vm::refresh, variant = BtnVariant.Outline, enabled = !state.busy)
        }
        if (sources.isNotEmpty()) {
            Text(stringResource(R.string.magpie_plugin_sources), style = DshType.xs13m)
            SettingsCard {
                sources.forEachIndexed { index, source ->
                    val title = source.optString("name").ifBlank { source.optString("id") }
                    val status = if (source.has("enabled")) stringResource(
                        if (source.optBoolean("enabled")) R.string.enabled else R.string.ext_status_disabled
                    ) else null
                    SettingsRow(title, status, divider = index > 0)
                }
            }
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
                        stacked = canSignIn, trailing = {
                            if (canSignIn) DButton(
                                stringResource(if (provider.optBoolean("signedIn")) R.string.acct_retry else R.string.magpie_plugin_sign_in),
                                login, variant = BtnVariant.Outline, size = BtnSize.Sm,
                            )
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
                    }, Modifier.fillMaxWidth(), variant = BtnVariant.Outline)
                }
            }
        }
    }
    keyFor?.let { (provider, method) ->
        var key by remember(provider, method) { mutableStateOf("") }
        var submitted by remember { mutableStateOf(false) }
        val feedback = rememberFeedback()
        val connected = stringResource(R.string.conn_connected)
        DDialog({ keyFor = null }, stringResource(R.string.magpie_plugin_sign_in), buttons = {
            DButton(stringResource(R.string.cancel), { keyFor = null }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.magpie_plugin_sign_in), {
                submitted = true
                vm.signIn(provider, method, key) {
                    keyFor = null
                    feedback.show(connected)
                }
            }, enabled = !state.busy && key.isNotBlank())
        }) {
            SettingsField(key, { key = it; submitted = false }, stringResource(R.string.magpie_plugin_key), secret = true, enabled = !state.busy)
            if (submitted) state.error?.let {
                val dialogFeedback = rememberFeedback()
                val message = stringResource(it)
                LaunchedEffect(message) { dialogFeedback.show(message, error = true) }
                Text(message, style = DshType.xs13, color = Dsh.colors.error)
            }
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
