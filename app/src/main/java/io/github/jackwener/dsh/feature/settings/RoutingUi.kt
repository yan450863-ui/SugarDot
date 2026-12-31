package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET

@Composable
internal fun ProviderBalanceSettings(vm: SettingsViewModel, onAddProvider: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val hasDeepSeekKey by vm.hasKeyFlow.collectAsStateWithLifecycle()
    val balanceProviders = settings.providers.filterNot { it.preset == MAGPIE_PRESET } + listOfNotNull(vm.deepSeekProvider.takeIf {
        hasDeepSeekKey || settings.deepSeekProvider != null
    })
    var balanceProviderId by rememberSaveable { mutableStateOf<String?>(null) }
    val balanceProvider = balanceProviders.firstOrNull { it.id == balanceProviderId } ?: balanceProviders.firstOrNull()
    FunctionSettingsGroup(stringResource(R.string.routing_balance), balanceProvider?.name ?: stringResource(R.string.routing_no_providers),
        R.drawable.dsw_gauge_outline) {
        if (balanceProvider == null) {
            AddRoutingProvider(onAddProvider)
        } else {
            RoutingPicker(stringResource(R.string.routing_provider), balanceProvider.name,
                balanceProviders.map { RoutingChoice(it.id, it.name) }, balanceProvider.id) { balanceProviderId = it }
            key(balanceProvider.id) { RoutedProviderBalanceCard(balanceProvider) }
        }
    }
}

@Composable
internal fun FunctionSettingsGroup(
    title: String,
    summary: String?,
    icon: Int,
    initiallyExpanded: Boolean = false,
    page: Boolean = false,
    content: @Composable () -> Unit,
) {
    val savedContent = rememberSaveableStateHolder()
    SettingsDisclosure(icon, title, summary, icon, initiallyExpanded, page) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            savedContent.SaveableStateProvider("body", content)
        }
    }
}

@Composable
private fun AddRoutingProvider(onAddProvider: () -> Unit) {
    DButton(stringResource(R.string.prov_add), onAddProvider, variant = BtnVariant.Outline)
}

private data class RoutingChoice(val id: String?, val label: String, val detail: String? = null)

@Composable
private fun RoutingPicker(
    title: String,
    summary: String,
    options: List<RoutingChoice>,
    selected: String?,
    enabled: Boolean = true,
    onChoice: (String?) -> Unit,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        RoutingLabel(title)
        DButton(summary, { picking = true }, modifier = Modifier.fillMaxWidth(), variant = BtnVariant.Outline,
            enabled = enabled, icon = R.drawable.dsw_chevron_down_outline)
    }
    if (picking && enabled) {
        DDialog({ picking = false }, title, buttons = {
            DButton(stringResource(R.string.cancel), { picking = false }, variant = BtnVariant.Outline)
        }) {
            options.forEach { option ->
                SettingsRow(option.label, option.detail, onClick = {
                    picking = false
                    onChoice(option.id)
                }, divider = false, trailing = {
                    if (selected == option.id) DIcon(R.drawable.dsw_check_outline, size = 16.dp, tint = Dsh.colors.selectionAccent)
                })
            }
        }
    }
}

@Composable
private fun RoutingLabel(text: String) {
    Text(text, style = DshType.xs13m, color = Dsh.colors.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
}
