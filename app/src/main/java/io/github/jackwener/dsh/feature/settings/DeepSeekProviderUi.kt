package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.provider.parseCompactionPercent
import kotlinx.coroutines.launch

@Composable
fun DeepSeekProviderPage(vm: SettingsViewModel, onSearch: (() -> Unit)? = null) {
    val searchVm: SearchSettingsViewModel = hiltViewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val hasKey by vm.hasKeyFlow.collectAsStateWithLifecycle()
    val provider = vm.deepSeekProvider
    val scope = rememberCoroutineScope()
    val auth = settings.deepSeekAuth.takeUnless { it == "auto" }
        ?: if (!hasKey) "account" else "key"
    var compact by remember(provider.compactionPercent) { mutableStateOf(provider.compactionPercent?.toString().orEmpty()) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    io.github.jackwener.dsh.feature.account.AccountSettingsSection(vm.account, usingApiKey = false)
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.provider_unified_auth), style = DshType.xs13m)
            Segmented(listOf(stringResource(R.string.provider_unified_account), stringResource(R.string.api_key_label)),
                if (auth == "account") 0 else 1, { vm.setDeepSeekAuth(if (it == 0) "account" else "key") })
        }
    }
    if (auth == "key") {
        ProviderCredentialsCard(vm, provider)
        NativeDeepSeekBalanceCard(provider)
    }

    OfficialSearchCredentialsCard(searchVm, onSearch)
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            NativeDeepSeekContextEditor(compact) { compact = it; saved = false; error = null }
            DButton(stringResource(R.string.save), {
                scope.launch {
                    runCatching { vm.saveProvider(vm.deepSeekProvider.copy(compactionPercent = parseCompactionPercent(compact).getOrThrow()), null) }
                        .onSuccess { saved = true }
                        .onFailure { error = it.message }
                }
            }, enabled = parseCompactionPercent(compact).isSuccess)
            if (saved) Text(stringResource(R.string.provider_unified_saved), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            error?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
        }
    }
}
