package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.feature.account.AccountSettingsSection

@Composable
fun DeepSeekProviderPage(vm: SettingsViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val hasKey by vm.hasKeyFlow.collectAsStateWithLifecycle()
    val provider = vm.deepSeekProvider
    val account by vm.account.state.collectAsStateWithLifecycle()
    ServiceIdentity("DeepSeek", "builtin:deepseek-color", provider.enabled, true, signedIn = account.signedIn) {
        vm.setProviderEnabled(provider, it)
    }
    ServiceSection(stringResource(R.string.provider_unified_account))
    val auth = settings.deepSeekAuth.takeUnless { it == "auto" } ?: if (hasKey) "key" else "account"
    var keyExpanded by rememberSaveable { mutableStateOf(false) }
    AccountSettingsSection(vm.account, usingApiKey = auth == "key" && hasKey) {
        val c = Dsh.colors
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsCard {
                SettingsRow(stringResource(R.string.deepseek_account_api_key),
                    stringResource(if (hasKey) R.string.deepseek_account_key_set else R.string.deepseek_account_key_unset),
                    divider = false, onClick = { keyExpanded = !keyExpanded }, trailing = {
                        DIcon(if (keyExpanded) R.drawable.dsw_chevron_down_outline else R.drawable.dsw_chevron_right_outline,
                            size = 14.dp, tint = c.labelSecondary)
                    })
            }
            if (keyExpanded) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Segmented(listOf(stringResource(R.string.provider_unified_account), stringResource(R.string.api_key_label)),
                        if (auth == "account") 0 else 1, { vm.setDeepSeekAuth(if (it == 0) "account" else "key") })
                    ProviderCredentialsCard(vm, provider, showTitle = false)
                    if (auth == "key" && hasKey) NativeDeepSeekBalanceCard(provider)
                }
            }
        }
    }
}
