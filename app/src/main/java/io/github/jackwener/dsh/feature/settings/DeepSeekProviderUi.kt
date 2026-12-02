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
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.provider.DEEPSEEK_MODELS
import io.github.jackwener.dsh.core.provider.parseCompactionPercent
import kotlinx.coroutines.launch

@Composable
fun DeepSeekProviderPage(vm: SettingsViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val account by vm.account.state.collectAsStateWithLifecycle()
    val nativeDeepSeekAvailable by vm.nativeDeepSeekAvailable.collectAsStateWithLifecycle(initialValue = false)
    val provider = vm.deepSeekProvider
    val scope = rememberCoroutineScope()
    val auth = settings.deepSeekAuth.takeUnless { it == "auto" }
        ?: if (!vm.hasKey && account.signedIn) "account" else "key"
    var compact by remember(provider.compactionPercent) { mutableStateOf(provider.compactionPercent?.toString().orEmpty()) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    SettingsGroupTitle("DeepSeek")
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.provider_unified_auth), style = DshType.xs13m)
            Segmented(listOf(stringResource(R.string.api_key_label), stringResource(R.string.provider_unified_account)),
                if (auth == "account") 1 else 0, { vm.setDeepSeekAuth(if (it == 0) "key" else "account") })
            Text(stringResource(R.string.provider_unified_auth_note), style = DshType.xxs12, color = Dsh.colors.labelTertiary)
        }
    }
    if (auth == "account") {
        io.github.jackwener.dsh.feature.account.AccountSettingsSection(vm.account, usingApiKey = false)
    } else {
        ProviderCredentialsCard(vm, provider)
    }

    if (nativeDeepSeekAvailable) {
        SettingsGroupTitle(stringResource(R.string.provider_unified_default))
        SettingsCard {
            DEEPSEEK_MODELS.forEachIndexed { index, (id, name) ->
                SettingsRow(name, onClick = { vm.setModel("", id) }, divider = index > 0,
                    trailing = {
                        if (settings.choice.isDeepSeek && settings.choice.model == id)
                            DIcon(R.drawable.dsw_check_outline, size = 16.dp, tint = Dsh.colors.labelPrimary)
                    })
            }
        }
    }
    SettingsGroupTitle(stringResource(R.string.provider_unified_context))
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
