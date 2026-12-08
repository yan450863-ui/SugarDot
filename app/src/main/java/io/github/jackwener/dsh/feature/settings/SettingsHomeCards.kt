package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*

@Composable
internal fun SettingsHomeHero(vm: SettingsViewModel, open: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    SettingsCard(Modifier.clickable(role = Role.Button, onClick = open)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.set_model), Modifier.weight(1f), style = DshType.l20, color = Dsh.colors.labelPrimary)
                DIcon(R.drawable.dsw_chevron_right_outline, size = 18.dp)
            }
            settings.choice.model.takeIf { it.isNotBlank() }?.let {
                Text(it, style = DshType.xs13, color = Dsh.colors.labelSecondary, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("ChatGPT" to "openai", "DeepSeek" to "deepseek-color", "Magpie" to "magpie").forEach { (name, icon) ->
                    ProviderMark("builtin:$icon", name, 30.dp)
                }
            }
        }
    }
}

@Composable
internal fun SettingsHomeShortcuts(capabilities: () -> Unit, extensions: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(Triple(R.string.settings_default_capabilities, R.drawable.dsw_context_injection_outline, capabilities),
            Triple(R.string.set_extensions, R.drawable.dsw_cordis_plugin_outline, extensions)).forEachIndexed { index, (label, icon, action) ->
            SettingsCard(Modifier.weight(1f).clickable(role = Role.Button, onClick = action)) {
                Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    DIcon(icon, size = 24.dp, tint = if (index == 0) Dsh.colors.business else Dsh.colors.success)
                    Spacer(Modifier.height(3.dp))
                    Text(stringResource(label), style = DshType.base16m, color = Dsh.colors.labelPrimary)
                    Text(stringResource(if (index == 0) R.string.settings_capability_summary else R.string.settings_extension_summary),
                        style = DshType.xxs12, color = Dsh.colors.labelSecondary)
                }
            }
        }
    }
}
