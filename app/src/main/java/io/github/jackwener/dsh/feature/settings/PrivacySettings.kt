package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.browser.BrowserController
import io.github.jackwener.dsh.core.browser.BrowserFailure
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.ChoiceStrip
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.SettingsRowIcon
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.SwitchControl
import io.github.jackwener.dsh.core.designsystem.settingSearchTarget
import io.github.jackwener.dsh.core.privacy.PrivacyDestination
import io.github.jackwener.dsh.core.privacy.PrivacyFailure
import io.github.jackwener.dsh.core.privacy.PrivacyRepository
import io.github.jackwener.dsh.core.privacy.PrivacyStatistics
import io.github.jackwener.dsh.core.privacy.PrivacyStatsRow
import io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK
import io.github.jackwener.dsh.feature.browser.BrowserSiteDataDialog
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class PrivacyStatsFailure { Read, Clear, Reload }

data class PrivacyStatsUiState(
    val rows: List<PrivacyStatsRow> = emptyList(),
    val busy: Boolean = false,
    val failure: PrivacyStatsFailure? = null,
    val loaded: Boolean = false,
)

@HiltViewModel
class PrivacySettingsViewModel @Inject constructor(
    private val repository: PrivacyRepository,
    private val statistics: PrivacyStatistics,
    settingsRepository: SettingsRepository,
    internal val browserController: BrowserController,
) : ViewModel() {
    val state = repository.state
    val filterInstalled get() = repository.filterInstalled

    // Sharing is independent of message redaction and survives a screen rotation.
    private val browserSaving = MutableStateFlow(false)
    val savingBrowser = browserSaving.asStateFlow()
    private val browserSaveError = MutableStateFlow<Int?>(null)
    val browserError = browserSaveError.asStateFlow()

    fun setBrowserSharing(enabled: Boolean) {
        if (enabled == browserController.sharedData.value || !browserSaving.compareAndSet(false, true)) return
        browserSaveError.value = null
        viewModelScope.launch {
            try {
                browserController.setSharedData(enabled)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: BrowserFailure) {
                browserSaveError.value = if (failure.code == "webview_update_required")
                    R.string.privacy_webview_update else R.string.privacy_write_error
            } catch (_: Exception) {
                browserSaveError.value = R.string.privacy_write_error
            } finally {
                browserSaving.value = false
            }
        }
    }

    private val mutableStats = MutableStateFlow(PrivacyStatsUiState())
    val stats = mutableStats.asStateFlow()
    val providerNames = settingsRepository.settings
        .map { settings -> settings.providers.associate { it.id to it.name } }
        .catch { error -> if (error is IOException) emit(emptyMap()) else throw error }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun refresh() {
        if (!state.value.busy || state.value.config == null) viewModelScope.launch { repository.refresh() }
    }

    fun setEnabled(enabled: Boolean) {
        if (!state.value.busy) viewModelScope.launch { repository.setEnabled(enabled) }
    }

    fun setPersonal(personal: Boolean) {
        if (!state.value.busy && state.value.config?.enabled == true) viewModelScope.launch { repository.setPersonal(personal) }
    }

    fun setProtectionLevel(level: Int) {
        if (!state.value.busy && state.value.config?.enabled == true) viewModelScope.launch { repository.setProtectionLevel(level) }
    }

    fun setImageEnabled(enabled: Boolean, onSaved: ((Boolean) -> Unit)? = null) {
        if (state.value.busy || state.value.config?.enabled != true) return
        viewModelScope.launch {
            repository.setImageEnabled(enabled)
            val result = state.value
            onSaved?.invoke(result.failure == null && result.config?.enabled == true && result.config.imageEnabled == enabled)
        }
    }

    fun setImageModel(model: String) {
        if (!state.value.busy && state.value.config?.enabled == true) viewModelScope.launch { repository.setImageModel(model) }
    }

    fun setImageMaskCellSize(size: Int) {
        if (!state.value.busy && state.value.config?.enabled == true) viewModelScope.launch { repository.setImageMaskCellSize(size) }
    }

    fun refreshStats() = loadStats(clear = false)

    fun clearStats(onCleared: () -> Unit) = loadStats(clear = true, onCleared)

    private fun loadStats(clear: Boolean, onCleared: () -> Unit = {}) {
        if (stats.value.busy) return
        mutableStats.value = stats.value.copy(busy = true, failure = null)
        viewModelScope.launch {
            var failure = PrivacyStatsFailure.Read
            try {
                if (clear) {
                    failure = PrivacyStatsFailure.Clear
                    statistics.clear()
                    mutableStats.value = PrivacyStatsUiState(busy = true)
                    failure = PrivacyStatsFailure.Reload
                }
                mutableStats.value = PrivacyStatsUiState(rows = statistics.read(), loaded = true)
                if (clear) onCleared()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                mutableStats.value = stats.value.copy(busy = false, failure = failure)
            }
        }
    }
}

@Composable
fun PrivacySettings(settingsViewModel: SettingsViewModel = hiltViewModel(), viewModel: PrivacySettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
    val config = state.config?.takeIf { state.failure == null }
    val colors = Dsh.colors
    val enabled = config?.enabled == true
    val canChange = config != null && !state.busy
    LaunchedEffect(viewModel) { viewModel.refresh() }
    SettingsCard {
        val description = when {
            state.busy -> if (config == null) R.string.privacy_loading else R.string.privacy_saving
            config == null -> R.string.privacy_status_unknown
            enabled -> R.string.privacy_enabled_description
            else -> R.string.privacy_flow_route_off
        }
        PrivacySwitchRow(stringResource(R.string.privacy_enabled), stringResource(description),
            config?.enabled, canChange, viewModel::setEnabled, primary = true)
        if (state.failure != null) {
            Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val message = if (state.failure == PrivacyFailure.Read) R.string.privacy_read_error else R.string.privacy_write_error
                PrivacyError(stringResource(message))
                DButton(stringResource(R.string.privacy_reload), viewModel::refresh, variant = BtnVariant.Outline, size = BtnSize.Sm)
            }
        }
        SettingsRow(stringResource(R.string.privacy_credentials), stringResource(R.string.privacy_credentials_desc),
            titleColor = if (enabled && canChange) colors.labelPrimary else colors.labelSecondary)
        SettingsRow(stringResource(R.string.privacy_level), stacked = true) {
            ChoiceStrip(
                labels = listOf(stringResource(R.string.privacy_level_basic), stringResource(R.string.privacy_level_balanced),
                    stringResource(R.string.privacy_level_strict)),
                selected = (config?.protectionLevel ?: 0) - 1,
                modifier = Modifier.fillMaxWidth(), enabled = { enabled && canChange },
                onSelect = { viewModel.setProtectionLevel(it + 1) },
            )
        }
        HDivider(Modifier.padding(start = 18.dp))
        PrivacySwitchRow(stringResource(R.string.privacy_personal), stringResource(R.string.privacy_personal_description),
            config?.personal, enabled && canChange, viewModel::setPersonal)
        HDivider(Modifier.padding(start = 18.dp))
        if (BuildConfig.HAS_MAGPIE) {
            PrivacySwitchRow(stringResource(R.string.privacy_image_toggle), stringResource(R.string.privacy_image_local_note),
                config?.imageEnabled, enabled && canChange, { viewModel.setImageEnabled(it) })
            if (enabled && config.imageEnabled) {
                val models = listOf("astrlink-guard", "privacy-filter")
                if (viewModel.filterInstalled || config.imageModel == "privacy-filter") SettingsChoice(R.string.privacy_image_models, stringResource(R.string.privacy_image_models), null,
                    listOf(stringResource(R.string.privacy_image_model_guard), stringResource(R.string.privacy_image_model_filter)),
                    models.indexOf(config.imageModel)) { viewModel.setImageModel(models[it]) }
                else SettingsRow(stringResource(R.string.privacy_image_models), stringResource(R.string.privacy_image_model_guard), divider = false)
                val sizes = PrivacyRepository.IMAGE_MASK_CELL_SIZES
                SettingsChoice(R.string.privacy_image_brush, stringResource(R.string.privacy_image_brush), null,
                    sizes.map { stringResource(R.string.privacy_image_brush_size, it) },
                    sizes.indexOf(config.imageMaskCellSize)) { viewModel.setImageMaskCellSize(sizes[it]) }
            }
            HDivider(Modifier.padding(start = 18.dp))
        }
        SettingsDisclosure(R.string.privacy_scope_title, stringResource(R.string.privacy_scope_title)) {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.privacy_scope), style = DshType.s14, color = colors.labelPrimary)
                Text(stringResource(R.string.privacy_level), style = DshType.base16m, color = colors.labelPrimary)
                Text(stringResource(R.string.privacy_level_description), style = DshType.s14, color = colors.labelSecondary)
            }
        }
    }
    if (BuildConfig.HAS_MAGPIE) MagpieRedactionWords(enabled && canChange)
    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsRow(stringResource(R.string.privacy_notice_title), stringResource(R.string.privacy_notice_desc), divider = false)
        HDivider(Modifier.padding(start = 18.dp))
        DefaultApprovalRow(settings.defaultPreset, settingsViewModel::setDefaultPreset)
    }
    BrowserPrivacySection(viewModel)
    SettingsCard(Modifier.padding(top = 8.dp)) { PrivacyStatisticsSection(viewModel) }
}

@Composable
internal fun BrowserEngineSection(viewModel: PrivacySettingsViewModel = hiltViewModel()) {
    val browser = viewModel.browserController
    SettingsCard(Modifier.settingSearchTarget(stringResource(R.string.browser_engine))) {
        val client = browser.jian
        val linked by client.linked.collectAsStateWithLifecycle()
        val gecko by client.gecko.collectAsStateWithLifecycle()
        val feedback = rememberFeedback()
        var available by androidx.compose.runtime.remember(linked) { mutableStateOf(false) }
        androidx.lifecycle.compose.LifecycleResumeEffect(linked) {
            val check = viewModel.viewModelScope.launch { available = linked && client.supportsView() }
            onPauseOrDispose { check.cancel() }
        }
        val choices = listOf(stringResource(R.string.browser_light), stringResource(R.string.browser_gecko))
        SettingsRow(stringResource(R.string.browser_engine), stacked = true, divider = false) {
            ChoiceStrip(choices, if (gecko) 1 else 0, Modifier.fillMaxWidth(), enabled = { it == 0 || available }, onSelect = { index ->
                client.setGecko(index == 1)
                feedback.show(choices[index])
            })
        }
    }
}

@Composable
private fun BrowserPrivacySection(viewModel: PrivacySettingsViewModel) {
    val browser = viewModel.browserController
    val shared by browser.sharedData.collectAsStateWithLifecycle()
    val saving by viewModel.savingBrowser.collectAsStateWithLifecycle()
    val error by viewModel.browserError.collectAsStateWithLifecycle()
    var browserDataOpen by rememberSaveable { mutableStateOf(false) }
    SettingsCard(Modifier.padding(top = 8.dp)) {
        PrivacySwitchRow(stringResource(R.string.privacy_browser_sharing),
            stringResource(if (shared) R.string.privacy_browser_shared else R.string.privacy_browser_separate),
            shared, !saving, viewModel::setBrowserSharing)
        error?.let { Box(Modifier.padding(horizontal = 18.dp, vertical = 4.dp)) { PrivacyError(stringResource(it)) } }
        HDivider(Modifier.padding(start = 18.dp))
        PreferenceRow(stringResource(R.string.browser_site_data), stringResource(R.string.browser_site_scope_shared),
            icon = null) { browserDataOpen = true }
    }
    if (browserDataOpen) {
        BrowserSiteDataDialog(browser, browser.siteDataScope(null)) { browserDataOpen = false }
    }
}

@Composable
private fun PrivacySwitchRow(
    title: String, description: String, checked: Boolean?, enabled: Boolean, onChange: (Boolean) -> Unit,
    primary: Boolean = false,
) {
    val colors = Dsh.colors
    val toggle = if (checked == null) Modifier.semantics(mergeDescendants = true) {}
        else Modifier.toggleable(checked, enabled = enabled, role = Role.Switch,
            onValueChange = onChange)
    Row(Modifier.settingSearchTarget(title).fillMaxWidth().heightIn(min = 58.dp).then(toggle)
        .padding(horizontal = 18.dp, vertical = if (primary) 12.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = if (primary) DshType.base16m else DshType.base16,
                color = if (enabled || primary) colors.labelPrimary else colors.labelSecondary)
            Text(description, style = DshType.xs13, color = colors.labelSecondary)
        }
        if (checked != null) SwitchControl(checked, null, enabled)
    }
}

@Composable
private fun PrivacyError(message: String) {
    val feedback = rememberFeedback()
    LaunchedEffect(message) { feedback.show(message, error = true) }
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = DshType.xs13, color = Dsh.colors.error)
}

@Composable
private fun PrivacyStatisticsSection(viewModel: PrivacySettingsViewModel) {
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val colors = Dsh.colors
    val title = stringResource(R.string.privacy_stats_title)
    val feedback = rememberFeedback()
    val cleared = stringResource(R.string.settings_stats_cleared)
    val canClear = !stats.busy && (stats.rows.isNotEmpty() || stats.failure != null)
    LaunchedEffect(viewModel) { viewModel.refreshStats() }
    Row(Modifier.settingSearchTarget(title).fillMaxWidth().padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = DshType.s14m, color = colors.labelPrimary)
        IconBtn(R.drawable.dsw_refresh_outline, viewModel::refreshStats, size = 48.dp, iconSize = 18.dp,
            contentDescription = stringResource(R.string.privacy_stats_reload), tint = colors.actionInk, enabled = !stats.busy)
        DButton(stringResource(R.string.privacy_stats_clear), { confirmClear = true },
            variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = canClear)
    }
    Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            stats.failure != null -> {
                val message = when (stats.failure) {
                    PrivacyStatsFailure.Clear -> R.string.privacy_stats_clear_error
                    PrivacyStatsFailure.Reload -> R.string.privacy_stats_reload_error
                    else -> R.string.privacy_stats_read_error
                }
                PrivacyError(stringResource(message))
            }
            stats.busy || !stats.loaded -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Spinner()
                Text(stringResource(R.string.loading), style = DshType.xs13, color = colors.labelSecondary)
            }
            stats.rows.isEmpty() -> Text(stringResource(R.string.privacy_stats_empty),
                style = DshType.s14, color = colors.labelSecondary)
            else -> PrivacyTotals(stats.rows)
        }
    }
    if (stats.loaded && stats.rows.isNotEmpty() && !stats.busy && stats.failure == null) {
        HDivider(Modifier.padding(start = 18.dp))
        SettingsDisclosure(R.string.privacy_stats_details, stringResource(R.string.privacy_stats_details),
            summary = stringResource(R.string.privacy_stats_services, stats.rows.size), page = true) {
            val providerNames by viewModel.providerNames.collectAsStateWithLifecycle()
            Text(stringResource(R.string.privacy_stats_scope), Modifier.padding(horizontal = 20.dp),
                style = DshType.xs13, color = colors.labelSecondary)
            PrivacyServiceDetails(stats.rows, providerNames)
        }
    }
    if (confirmClear) {
        DDialog({ confirmClear = false }, stringResource(R.string.privacy_stats_clear_title), buttons = {
            DButton(stringResource(R.string.cancel), { confirmClear = false }, variant = BtnVariant.Ghost)
            DButton(stringResource(R.string.privacy_stats_clear), {
                confirmClear = false
                viewModel.clearStats { feedback.show(cleared) }
            }, variant = BtnVariant.Danger, enabled = canClear)
        }) {
            Text(stringResource(R.string.privacy_stats_clear_body), style = DshType.s14)
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun PrivacyTotals(rows: List<PrivacyStatsRow>) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PrivacyStatMetric(R.string.privacy_stats_total_values, rows.sumOf { it.maskedValues },
            Modifier.padding(end = 10.dp), primary = true)
        PrivacyStatMetric(R.string.privacy_stats_masked_requests, rows.sumOf { it.maskedRequests }, Modifier.padding(end = 10.dp))
        PrivacyStatMetric(R.string.privacy_stats_checked, rows.sumOf { it.checked })
    }
}

@Composable
private fun PrivacyServiceDetails(rows: List<PrivacyStatsRow>, providerNames: Map<String, String>) {
    val rowsWithNames = rows.map { row -> row to privacyStatisticsProviderName(row, providerNames) }
    val nameCounts = rowsWithNames.groupingBy { (row, name) -> row.key.destination to name }.eachCount()
    val displayedNames = mutableMapOf<Pair<PrivacyDestination, String>, Int>()
    for ((row, name) in rowsWithNames) {
        val identity = row.key.destination to name
        val displayName = if (nameCounts.getValue(identity) > 1) {
            val number = displayedNames.getOrDefault(identity, 0) + 1
            displayedNames[identity] = number
            stringResource(R.string.privacy_stats_numbered_provider, name, number)
        } else name
        key(row.key) { PrivacyStatisticsCard(row, displayName) }
    }
}

@Composable
private fun privacyStatisticsProviderName(row: PrivacyStatsRow, providerNames: Map<String, String>): String {
    val providerId = row.key.providerId
    return if (row.key.destination == PrivacyDestination.Search) when (providerId) {
        "magpie" -> "Magpie"
        "tavily" -> "Tavily"
        "deepseek-search" -> stringResource(R.string.search_source_deepseek)
        "deepseek" -> "DeepSeek"
        "bing" -> "Bing"
        "so360" -> "360"
        "bingNews" -> "Bing News"
        "googleNews" -> "Google News"
        "ddg" -> "DuckDuckGo"
        "wikipedia" -> "Wikipedia"
        "github" -> "GitHub"
        "npm" -> "npm"
        "crossref" -> "Crossref"
        "stackoverflow" -> "Stack Overflow"
        else -> stringResource(R.string.privacy_stats_unknown_search)
    } else when (providerId) {
        NATIVE_DEEPSEEK -> "DeepSeek"
        "unknown" -> stringResource(R.string.privacy_stats_unknown_model)
        else -> providerNames[providerId]?.takeIf { it.isNotBlank() } ?: stringResource(R.string.privacy_stats_removed_model)
    }
}

@Composable
private fun PrivacyStatisticsCard(row: PrivacyStatsRow, name: String) {
    val search = row.key.destination == PrivacyDestination.Search
    val kind = stringResource(if (search) R.string.privacy_stats_search_kind else R.string.privacy_stats_model_kind)
    HDivider(Modifier.padding(start = 18.dp, end = 18.dp, top = 12.dp))
    SettingsRow(name, kind, divider = false, leading = {
        SettingsRowIcon(if (search) R.drawable.dsw_search_outline else R.drawable.dsw_agent_preset_outline)
    })
    Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PrivacyStatisticsLine(R.string.privacy_stats_masked_values, row.maskedValues, primary = true)
        PrivacyStatisticsLine(R.string.privacy_stats_masked_requests, row.maskedRequests)
        PrivacyStatisticsLine(R.string.privacy_stats_checked, row.checked)
        PrivacyStatisticsLine(R.string.privacy_stats_unchanged, row.unchanged)
        PrivacyStatisticsLine(R.string.privacy_stats_disabled, row.disabled)
        PrivacyStatisticsLine(R.string.privacy_stats_failed, row.failed)
        if (row.scans > 0) {
            PrivacyRate(R.string.privacy_stats_scan_complete, row.scans - row.fallbacks, row.scans)
            PrivacyRate(R.string.privacy_stats_fallback, row.fallbacks, row.scans)
        }
        if (row.tokens > 0) PrivacyRate(R.string.privacy_stats_reuse, row.reused, row.tokens)
        if (row.lookups > 0) PrivacyRate(R.string.privacy_stats_rule_hits, row.hits, row.lookups)
        if (row.measured > 0) PrivacyStatisticsLine(R.string.privacy_stats_average,
            stringResource(R.string.privacy_stats_ms, row.micros / 1000.0 / row.measured))
    }
}

@Composable
private fun PrivacyStatMetric(label: Int, count: Long, modifier: Modifier = Modifier, primary: Boolean = false) {
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(R.string.privacy_stats_count, count),
            style = if (primary) DshType.display30 else DshType.l20.copy(lineHeight = DshType.display30.lineHeight),
            color = if (primary) Dsh.colors.actionInk else Dsh.colors.labelPrimary)
        Text(stringResource(label), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
    }
}

@Composable
private fun PrivacyStatisticsLine(label: Int, count: Long, primary: Boolean = false) {
    PrivacyStatisticsLine(label, stringResource(R.string.privacy_stats_count, count), primary)
}

@Composable
private fun PrivacyRate(label: Int, value: Long, total: Long) {
    PrivacyStatisticsLine(label, stringResource(R.string.privacy_stats_percent, value * 100.0 / total))
}

@Composable
private fun PrivacyStatisticsLine(label: Int, value: String, primary: Boolean = false) {
    val colors = Dsh.colors
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f), style = DshType.xs13, color = colors.labelSecondary)
        Text(value, style = if (primary) DshType.s14m else DshType.xs13m,
            color = if (primary) colors.actionInk else colors.labelPrimary)
    }
}
