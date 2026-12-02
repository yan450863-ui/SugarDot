package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.privacy.PrivacyDestination
import io.github.jackwener.dsh.core.privacy.PrivacyFailure
import io.github.jackwener.dsh.core.privacy.PrivacyRepository
import io.github.jackwener.dsh.core.privacy.PrivacyStatistics
import io.github.jackwener.dsh.core.privacy.PrivacyStatsRow
import io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK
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
) : ViewModel() {
    val state = repository.state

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
fun PrivacySettings(viewModel: PrivacySettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val config = state.config
    val colors = Dsh.colors
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.refresh() }
    Spacer(Modifier.height(8.dp))
    SettingsCard {
        SettingsRow(stringResource(R.string.privacy_enabled), stringResource(R.string.privacy_enabled_description), divider = false,
            trailing = {
                DSwitch(config?.enabled == true, viewModel::setEnabled,
                    enabled = !state.busy && config != null && state.failure == null)
            })
        SettingsRow(stringResource(R.string.privacy_personal), stringResource(R.string.privacy_personal_description),
            titleColor = if (config?.enabled == true) colors.labelPrimary else colors.labelTertiary,
            trailing = {
                DSwitch(config?.personal == true, viewModel::setPersonal,
                    enabled = !state.busy && config?.enabled == true && state.failure == null)
            })
    }
    if (io.github.jackwener.dsh.BuildConfig.HAS_MAGPIE) MagpieRedactionWords(config?.enabled == true && !state.busy && state.failure == null)
    Text(stringResource(R.string.privacy_scope), Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
        style = DshType.xs13, color = colors.labelTertiary)
    if (state.busy) Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Spinner()
        Text(stringResource(if (config == null) R.string.privacy_loading else R.string.privacy_saving),
            style = DshType.xs13, color = colors.labelTertiary)
    }
    state.failure?.let { failure ->
        Text(stringResource(if (failure == PrivacyFailure.Read) R.string.privacy_read_error else R.string.privacy_write_error),
            Modifier.padding(4.dp), style = DshType.xs13, color = colors.error)
        DButton(stringResource(R.string.privacy_reload), viewModel::refresh, variant = BtnVariant.Outline, enabled = !state.busy)
    }
    SettingsGroupTitle(stringResource(R.string.privacy_stats_title))
    if (stats.loaded && stats.rows.isNotEmpty() && stats.failure == null) {
        Text(stringResource(R.string.sugar_privacy_request_summary, stats.rows.sumOf { it.maskedRequests }),
            Modifier.padding(horizontal = 4.dp), style = DshType.xs13, color = colors.labelSecondary)
    }
    PrivacyStatisticsSection(viewModel, stats)
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun PrivacyStatisticsSection(viewModel: PrivacySettingsViewModel, stats: PrivacyStatsUiState) {
    val providerNames by viewModel.providerNames.collectAsStateWithLifecycle()
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val colors = Dsh.colors
    LaunchedEffect(viewModel) {
        viewModel.refreshStats()
    }
    Text(stringResource(R.string.privacy_stats_scope), Modifier.padding(horizontal = 4.dp),
        style = DshType.xs13, color = colors.labelSecondary)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DButton(stringResource(R.string.privacy_stats_reload), viewModel::refreshStats,
            variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !stats.busy)
        DButton(stringResource(R.string.privacy_stats_clear), { confirmClear = true },
            variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = !stats.busy && (stats.rows.isNotEmpty() || stats.failure != null))
    }
    if (stats.failure != null) {
        val message = if (stats.failure == PrivacyStatsFailure.Clear) R.string.privacy_stats_clear_error else R.string.privacy_stats_read_error
        Text(stringResource(message), Modifier.padding(4.dp), style = DshType.xs13, color = colors.error)
    }
    if (stats.busy || (!stats.loaded && stats.failure == null)) {
        Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Spinner()
            Text(stringResource(R.string.loading), style = DshType.xs13, color = colors.labelSecondary)
        }
    } else if (stats.loaded && stats.rows.isEmpty() && stats.failure == null) {
        Text(stringResource(R.string.privacy_stats_empty), Modifier.padding(4.dp), style = DshType.s14, color = colors.labelSecondary)
    }
    val rowsWithNames = stats.rows.map { row -> row to privacyStatisticsProviderName(row, providerNames) }
    val nameCounts = rowsWithNames.groupingBy { (row, name) -> row.key.destination to name }.eachCount()
    val displayedNames = mutableMapOf<Pair<PrivacyDestination, String>, Int>()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((row, name) in rowsWithNames) key(row.key) {
            val identity = row.key.destination to name
            val displayName = if (nameCounts.getValue(identity) > 1) {
                val number = displayedNames.getOrDefault(identity, 0) + 1
                displayedNames[identity] = number
                stringResource(R.string.privacy_stats_numbered_provider, name, number)
            } else name
            PrivacyStatisticsCard(row, displayName)
        }
    }
    if (confirmClear) {
        DDialog({ confirmClear = false }, stringResource(R.string.privacy_stats_clear_title), buttons = {
            DButton(stringResource(R.string.cancel), { confirmClear = false }, variant = BtnVariant.Ghost)
            DButton(stringResource(R.string.privacy_stats_clear), {
                confirmClear = false
                viewModel.clearStats()
            }, variant = BtnVariant.Danger)
        }) {
            Text(stringResource(R.string.privacy_stats_clear_body), style = DshType.s14)
        }
    }
}

@Composable
private fun privacyStatisticsProviderName(row: PrivacyStatsRow, providerNames: Map<String, String>): String {
    val providerId = row.key.providerId
    return if (row.key.destination == PrivacyDestination.Search) when (providerId) {
        "magpie" -> "Magpie"
        "tavily" -> "Tavily"
        "deepseek" -> "DeepSeek"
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
    SettingsCard {
        SettingsRow(name, kind, divider = false)
        Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PrivacyStatisticsLine(R.string.privacy_stats_checked, row.checked)
            PrivacyStatisticsLine(R.string.privacy_stats_masked_requests, row.maskedRequests)
            PrivacyStatisticsLine(R.string.privacy_stats_masked_values, row.maskedValues, primary = true)
            PrivacyStatisticsLine(R.string.privacy_stats_unchanged, row.unchanged)
            PrivacyStatisticsLine(R.string.privacy_stats_disabled, row.disabled)
            PrivacyStatisticsLine(R.string.privacy_stats_failed, row.failed)
        }
    }
}

@Composable
private fun PrivacyStatisticsLine(label: Int, count: Long, primary: Boolean = false) {
    val colors = Dsh.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f), style = DshType.xs13, color = colors.labelSecondary)
        Text(stringResource(R.string.privacy_stats_count, count),
            style = if (primary) DshType.s14m else DshType.xs13m, color = colors.labelPrimary)
    }
}
