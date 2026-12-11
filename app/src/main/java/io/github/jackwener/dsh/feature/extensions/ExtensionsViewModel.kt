package io.github.jackwener.dsh.feature.extensions

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.extensions.ChangeView
import io.github.jackwener.dsh.core.extensions.DetailResult
import io.github.jackwener.dsh.core.extensions.ExtException
import io.github.jackwener.dsh.core.extensions.ExtensionsRepository
import io.github.jackwener.dsh.core.extensions.InstallFlow
import io.github.jackwener.dsh.core.extensions.LogResult
import io.github.jackwener.dsh.core.extensions.MarketCatalog
import io.github.jackwener.dsh.core.extensions.PluginRegistries
import io.github.jackwener.dsh.core.extensions.RegistryMode
import io.github.jackwener.dsh.core.extensions.UserError
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 设置 → 扩展 (插件 · 技能). Thin glue: the logic lives in ExtensionsStore / InstallFlow / the *State classes. */
@HiltViewModel
class ExtensionsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    val repo: ExtensionsRepository,
    private val settingsRepo: SettingsRepository,
    private val engine: EngineManager,
    catalog: MarketCatalog,
) : ViewModel() {
    val store = repo.store
    private val client = repo.client
    val engineState: StateFlow<EngineState> = engine.state
    val settings: StateFlow<Settings> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    val install = InstallFlow(store, viewModelScope)
    val market = MarketState(catalog, client, viewModelScope)
    val skills = SkillsState(client, viewModelScope)
    private val language: String get() = context.resources.configuration.locales[0].toLanguageTag()

    /** 插件 · 技能 (0, 1). Shared imports select the matching tab. */
    val tab = MutableStateFlow(1)

    /** In-place failure of the last plugin action (switch, update, uninstall …), keyed by plugin name. */
    val actionErrors = MutableStateFlow<Map<String, UserError>>(emptyMap())
    /** Plugins with an action in flight (switch disabled meanwhile). */
    val busy = MutableStateFlow<Set<String>>(emptySet())

    private var opened = false
    private var refreshing: Job? = null

    /** Opening Extensions connects to the current SDK even before the first chat. */
    fun openOnce() {
        if (opened) return
        opened = true
        open()
    }

    fun open() {
        if (refreshing?.isActive == true) return
        refreshing = viewModelScope.launch {
            store.refresh()
        }
    }

    fun retry() = open()

    fun startSafeMode() = viewModelScope.launch { repo.startInSafeMode() }

    // ---- plugin actions ----

    private fun act(name: String, call: suspend io.github.jackwener.dsh.core.extensions.ExtensionsClient.() -> ChangeView) = viewModelScope.launch {
        busy.update { it + name }
        actionErrors.update { it - name }
        val view = store.change(name, call)
        if (view.failed) actionErrors.update { it + (name to (view.error ?: UserError("error"))) }
        busy.update { it - name }
    }

    fun setEnabled(name: String, on: Boolean) = act(name) { setEnabled(name, on) }
    fun setRowEnabled(name: String, entryId: String, on: Boolean) = act(name) { setRowEnabled(entryId, on) }
    fun update(name: String, version: String? = null) = act(name) { update(name, version) }
    fun updateAll() = viewModelScope.launch { store.list.value?.updates?.forEach { update(it.name, it.update?.version).join() } }
    fun remove(name: String) = act(name) { remove(name) }
    fun resume(name: String) = act(name) { resume(name) }
    fun restartNow() = store.restartNow()
    fun enableEngineKeepAlive() = viewModelScope.launch { engine.setKeepAlive(true) }

    fun setAskBeforeCall(name: String, on: Boolean) = viewModelScope.launch {
        try { client.askBeforeCall(name, on); store.refresh() }
        catch (e: ExtException) { actionErrors.update { it + (name to e.error) } }
    }

    // ---- detail page ----

    val details = MutableStateFlow<Map<String, DetailResult>>(emptyMap())
    fun loadDetail(name: String) = viewModelScope.launch {
        if (name in details.value) return@launch
        val d = runCatching { client.detail(name, language) }.getOrElse { DetailResult() }
        details.update { it + (name to d) }
    }

    fun configEditor(entryId: String) = ConfigEditor(client, viewModelScope, entryId, language).also { it.load() }

    val log = MutableStateFlow<LogResult?>(null)
    fun loadLog(name: String?, requestId: String? = null) = viewModelScope.launch {
        log.value = runCatching { client.log(name, requestId) }.getOrElse { LogResult(it.message.orEmpty()) }
    }
    fun closeLog() { log.value = null }

    // ---- install sources ----

    /** A file picked in the + menu: staged, then the same flow as a typed link. */
    fun installFile(uri: Uri) = viewModelScope.launch {
        runCatching { repo.stage(uri) }.onSuccess { install.start(it.path) }
            .onFailure { install.start("") }
    }

    /** 换个下载源重试: swap the primary registry (npm 官方 ⇄ npmmirror), apply it, then try again. */
    fun retryOtherRegistry(input: String) = viewModelScope.launch {
        val primary = store.list.value?.registries?.firstOrNull() ?: PluginRegistries.plan(settings.value.pluginRegistry, settings.value.pluginRegistryCustom,
            java.util.Locale.getDefault(), java.util.TimeZone.getDefault().id).first()
        val next = if (primary.contains("npmmirror")) RegistryMode.Npmjs else RegistryMode.Npmmirror
        settingsRepo.setPluginRegistry(next, settings.value.pluginRegistryCustom)
        store.restartNow()
        // restartNow runs the restart in the store's scope; wait until it settled before retrying.
        kotlinx.coroutines.delay(300)
        store.restart.first { it == io.github.jackwener.dsh.core.extensions.RestartState.Idle }
        install.start(input)
    }

    fun setRegistry(mode: RegistryMode, custom: String = settings.value.pluginRegistryCustom) = viewModelScope.launch { repo.setRegistry(mode, custom) }

    // ---- skills ----

    fun importSkillFile(uri: Uri) = viewModelScope.launch {
        runCatching { repo.stage(uri) }.onSuccess { skills.preview(it.path) }
    }

}
