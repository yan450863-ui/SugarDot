package io.github.jackwener.dsh.feature.settings

import android.animation.ValueAnimator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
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
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.LocalDshColors
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.SettingsRowIcon
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.schemeOf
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

enum class PrivacyStatsFailure { Read, Clear }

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

    fun clearStats() = loadStats(clear = true)

    private fun loadStats(clear: Boolean) {
        if (stats.value.busy) return
        mutableStats.value = stats.value.copy(busy = true, failure = null)
        viewModelScope.launch {
            var failure = PrivacyStatsFailure.Read
            try {
                if (clear) {
                    failure = PrivacyStatsFailure.Clear
                    statistics.clear()
                    mutableStats.value = PrivacyStatsUiState(busy = true)
                    failure = PrivacyStatsFailure.Read
                }
                mutableStats.value = PrivacyStatsUiState(rows = statistics.read(), loaded = true)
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
    val colors = Dsh.colors
    CompositionLocalProvider(LocalDshColors provides colors) {
        MaterialTheme(colorScheme = schemeOf(colors)) {
            PrivacyContent(settingsViewModel, viewModel)
        }
    }
}

@Composable
private fun PrivacyContent(settingsViewModel: SettingsViewModel, viewModel: PrivacySettingsViewModel) {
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
            else -> R.string.privacy_rules_paused
        }
        PrivacySwitchRow(stringResource(R.string.privacy_enabled), stringResource(description),
            config?.enabled, canChange, viewModel::setEnabled, primary = true)
        when {
            state.failure != null -> Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val message = if (state.failure == PrivacyFailure.Read) R.string.privacy_read_error else R.string.privacy_write_error
                PrivacyError(stringResource(message))
                DButton(stringResource(R.string.privacy_reload), viewModel::refresh, variant = BtnVariant.Outline, size = BtnSize.Sm)
            }
            config != null -> Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                PrivacyFlow(enabled, animate = canChange)
            }
        }
        HDivider(Modifier.padding(horizontal = 18.dp))
        PrivacyStatisticsSection(viewModel)
    }

    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsRow(stringResource(R.string.privacy_credentials), stringResource(R.string.privacy_credentials_desc), divider = false,
            titleColor = if (enabled && canChange) colors.labelPrimary else colors.labelSecondary)
        HDivider(Modifier.padding(start = 18.dp))
        SettingsRow(stringResource(R.string.privacy_level), stringResource(R.string.privacy_level_description), divider = false)
        Segmented(
            options = listOf(stringResource(R.string.privacy_level_basic), stringResource(R.string.privacy_level_balanced), stringResource(R.string.privacy_level_strict)),
            selected = (config?.protectionLevel ?: 2) - 1,
            onSelect = { viewModel.setProtectionLevel(it + 1) },
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
        )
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
            Text(stringResource(R.string.privacy_scope), Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                style = DshType.s14, color = colors.labelPrimary)
        }
    }
    if (BuildConfig.HAS_MAGPIE) MagpieRedactionWords(enabled && canChange)
    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsRow(stringResource(R.string.privacy_notice_title), stringResource(R.string.privacy_notice_desc), divider = false)
        HDivider(Modifier.padding(start = 18.dp))
        DefaultApprovalRow(settings.defaultPreset, settingsViewModel::setDefaultPreset)
    }
    BrowserPrivacySection(viewModel)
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
        HDivider(Modifier.padding(start = 18.dp))
        SettingsDisclosure(R.string.privacy_repository_access, stringResource(R.string.privacy_repository_access)) {
            RepositoryAccessSettings()
        }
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
            onValueChange = io.github.jackwener.dsh.core.designsystem.switchChange(checked, onChange, title))
    Row(Modifier.settingSearchTarget(title).fillMaxWidth().heightIn(min = 58.dp).then(toggle)
        .padding(horizontal = 18.dp, vertical = if (primary) 12.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = if (primary) DshType.base16m else DshType.base16,
                color = if (enabled || primary) colors.labelPrimary else colors.labelSecondary)
            Text(description, style = DshType.xs13, color = colors.labelSecondary)
        }
        if (checked != null) Switch(checked, onCheckedChange = null, enabled = enabled, colors = SwitchDefaults.colors(
            checkedThumbColor = colors.onSelectionAccent, checkedTrackColor = colors.selectionAccent,
            uncheckedThumbColor = colors.bgLayer1, uncheckedTrackColor = colors.labelSecondary.copy(alpha = .48f),
            uncheckedBorderColor = colors.borderL2))
    }
}

@Composable
private fun PrivacyError(message: String) {
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = DshType.xs13, color = Dsh.colors.error)
}

@Composable
private fun PrivacyStatisticsSection(viewModel: PrivacySettingsViewModel) {
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val colors = Dsh.colors
    val title = stringResource(R.string.privacy_stats_title)
    val canClear = !stats.busy && (stats.rows.isNotEmpty() || stats.failure != null)
    LaunchedEffect(viewModel) { viewModel.refreshStats() }
    Row(Modifier.settingSearchTarget(title).fillMaxWidth().padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = DshType.s14m, color = colors.labelPrimary)
        IconBtn(R.drawable.dsw_refresh_outline, viewModel::refreshStats, size = 48.dp, iconSize = 18.dp,
            contentDescription = stringResource(R.string.privacy_stats_reload), tint = colors.selectionAccent, enabled = !stats.busy)
        DButton(stringResource(R.string.privacy_stats_clear), { confirmClear = true },
            variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = canClear)
    }
    Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            stats.failure != null -> {
                val message = if (stats.failure == PrivacyStatsFailure.Clear) R.string.privacy_stats_clear_error
                    else R.string.privacy_stats_read_error
                PrivacyError(stringResource(message))
                DButton(stringResource(R.string.privacy_stats_reload), viewModel::refreshStats,
                    variant = BtnVariant.Outline, size = BtnSize.Sm)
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
        if (stats.loaded && !stats.busy && stats.failure == null) {
            Text(stringResource(R.string.privacy_stats_scope), style = DshType.xxs12, color = colors.labelSecondary)
        }
    }
    if (stats.loaded && stats.rows.isNotEmpty() && !stats.busy && stats.failure == null) {
        HDivider(Modifier.padding(start = 18.dp))
        SettingsDisclosure(R.string.privacy_stats_details, stringResource(R.string.privacy_stats_details),
            summary = stringResource(R.string.privacy_stats_services, stats.rows.size)) {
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
                viewModel.clearStats()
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
    HDivider(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp))
    SettingsRow(name, kind, divider = false, leading = {
        SettingsRowIcon(if (search) R.drawable.dsw_search_outline else R.drawable.dsw_agent_preset_outline)
    })
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PrivacyStatisticsLine(R.string.privacy_stats_masked_values, row.maskedValues, primary = true)
        PrivacyStatisticsLine(R.string.privacy_stats_masked_requests, row.maskedRequests)
        PrivacyStatisticsLine(R.string.privacy_stats_checked, row.checked)
        PrivacyStatisticsLine(R.string.privacy_stats_unchanged, row.unchanged)
        PrivacyStatisticsLine(R.string.privacy_stats_disabled, row.disabled)
        PrivacyStatisticsLine(R.string.privacy_stats_failed, row.failed)
    }
}

@Composable
private fun PrivacyStatMetric(label: Int, count: Long, modifier: Modifier = Modifier, primary: Boolean = false) {
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(R.string.privacy_stats_count, count),
            style = if (primary) DshType.display30 else DshType.l20.copy(lineHeight = DshType.display30.lineHeight),
            color = if (primary) Dsh.colors.selectionAccent else Dsh.colors.labelPrimary)
        Text(stringResource(label), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
    }
}

@Composable
private fun PrivacyStatisticsLine(label: Int, count: Long, primary: Boolean = false) {
    val colors = Dsh.colors
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f), style = DshType.xs13, color = colors.labelSecondary)
        Text(stringResource(R.string.privacy_stats_count, count),
            style = if (primary) DshType.s14m else DshType.xs13m,
            color = if (primary) colors.selectionAccent else colors.labelPrimary)
    }
}

@Composable
private fun PrivacyFlow(enabled: Boolean, animate: Boolean) {
    val colors = Dsh.colors
    val input = stringResource(R.string.privacy_flow_input)
    val local = stringResource(if (enabled) R.string.privacy_flow_local else R.string.privacy_permission_off)
    val model = stringResource(R.string.model)
    val search = stringResource(R.string.search)
    val route = stringResource(if (enabled) R.string.privacy_flow_route else R.string.privacy_flow_route_off)
    val ink = if (enabled) colors.selectionAccent else colors.labelSecondary
    BoxWithConstraints(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = route }) {
        val compact = maxWidth < 248.dp || LocalDensity.current.fontScale > 1.2f ||
            model.length > 2 || search.length > 2 || local.length > 4
        val sourceWidth = if (compact) 32.dp else 64.dp
        val targetWidth = if (compact) 32.dp else 72.dp
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().height(104.dp)) {
                Box(Modifier.fillMaxSize().padding(start = sourceWidth / 2, end = targetWidth - 16.dp),
                    contentAlignment = Alignment.Center) {
                    PrivacyCurves(enabled, animate)
                    Box(Modifier.size(44.dp).background(colors.bgLayer1, CircleShape)
                        .border(1.dp, ink.copy(alpha = .48f), CircleShape)
                        .padding(4.dp).background(if (enabled) colors.selectedFill else colors.bgLayer3, CircleShape),
                        contentAlignment = Alignment.Center) {
                        DIcon(R.drawable.dsw_shield_outline, size = 23.dp, tint = ink)
                    }
                    if (!compact) Text(local, Modifier.offset(y = 36.dp), style = DshType.xxs12m, color = ink)
                }
                Box(Modifier.align(Alignment.CenterStart).width(sourceWidth), contentAlignment = Alignment.Center) {
                    PrivacyNode(R.drawable.dsw_edit_outline, active = false)
                    if (!compact) Text(input, Modifier.offset(y = 36.dp), style = DshType.xxs12, color = colors.labelSecondary)
                }
                fun destinationModifier(alignment: Alignment) = Modifier.align(alignment).width(targetWidth)
                Row(destinationModifier(Alignment.TopEnd), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PrivacyNode(R.drawable.dsw_agent_preset_outline, enabled)
                    if (!compact) Text(model, style = DshType.xs13m, color = colors.labelPrimary)
                }
                Row(destinationModifier(Alignment.BottomEnd), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PrivacyNode(R.drawable.dsw_search_outline, enabled)
                    if (!compact) Text(search, style = DshType.xs13m, color = colors.labelPrimary)
                }
            }
            if (compact) Text(route, Modifier.padding(top = 4.dp), style = DshType.xxs12m,
                color = colors.labelSecondary, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun PrivacyNode(icon: Int, active: Boolean) {
    val colors = Dsh.colors
    Box(Modifier.size(32.dp).background(colors.bgLayer1, CircleShape)
        .border(1.dp, if (active) colors.selectionAccent.copy(alpha = .28f) else colors.borderL4, CircleShape),
        contentAlignment = Alignment.Center) {
        DIcon(icon, size = 17.dp, tint = if (active) colors.selectionAccent else colors.labelSecondary)
    }
}

@Composable
private fun PrivacyCurves(enabled: Boolean, animate: Boolean) {
    val colors = Dsh.colors
    var visible by remember { mutableStateOf(false) }
    val running = enabled && animate && visible && LocalWindowInfo.current.isWindowFocused && ValueAnimator.areAnimatorsEnabled()
    val progress = if (running) rememberInfiniteTransition(label = "privacy flow").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3800, easing = LinearEasing)), label = "privacy lights",
    ) else null
    Spacer(Modifier.fillMaxSize().onGloballyPositioned {
        visible = !it.boundsInWindow().isEmpty
    }.drawWithCache {
        val middle = size.width / 2f
        val level = size.height / 2f
        val incoming = colors.labelSecondary.copy(alpha = .32f)
        val outgoing = if (enabled) colors.business.copy(alpha = .62f) else incoming
        val gradient = Brush.horizontalGradient(0f to incoming, .49f to incoming, .51f to outgoing, 1f to outgoing)
        val stroke = Stroke(.85.dp.toPx())
        val bundle = Path()
        val tracks = mutableListOf<PathMeasure>()
        for (side in listOf(-1f, 1f)) {
            for (lane in -2..2) {
                val start = level + side * 4.dp.toPx() + lane * 1.5.dp.toPx()
                val hub = level + side * 11.dp.toPx() + lane * 3.5.dp.toPx()
                val end = level + side * (level - 16.dp.toPx()) + lane * 2.dp.toPx()
                val curve = Path().apply {
                    moveTo(0f, start)
                    cubicTo(middle * .54f, start, middle * .48f, hub, middle, hub)
                    cubicTo(middle * 1.52f, hub, middle * 1.46f, end, middle * 2f, end)
                }
                bundle.addPath(curve)
                if (running && (lane == -1 || lane == 1)) tracks.add(PathMeasure().apply { setPath(curve, false) })
            }
        }
        val spacing = 12.dp.toPx()
        val grid = colors.labelSecondary.copy(alpha = .14f)
        onDrawBehind {
            val columns = (middle / spacing).toInt()
            for (column in -columns..columns) {
                for (row in -3..2) drawCircle(grid, .65.dp.toPx(), Offset(middle + column * spacing, level + row * spacing))
            }
            drawLine(outgoing, Offset(middle, 4.dp.toPx()), Offset(middle, level - 21.dp.toPx()), .85.dp.toPx())
            drawPath(bundle, gradient, style = stroke)
            val phase = progress?.value ?: return@onDrawBehind
            tracks.forEachIndexed { index, track ->
                val position = track.getPosition(track.length * ((phase + index * .25f) % 1f))
                val light = if (position.x < middle) colors.labelSecondary else colors.business
                drawCircle(light.copy(alpha = .16f), 5.dp.toPx(), position)
                drawCircle(light, 2.3.dp.toPx(), position)
                drawCircle(colors.bgLayer1, .9.dp.toPx(), position)
            }
        }
    })
}
