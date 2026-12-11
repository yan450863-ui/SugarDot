package io.github.jackwener.dsh.feature.extensions

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.SettingsRowIcon
import io.github.jackwener.dsh.core.extensions.BetaAccess
import javax.inject.Inject

@HiltViewModel class BetaViewModel @Inject constructor(val access: BetaAccess) : ViewModel()

@Composable
internal fun BetaEntry(vm: BetaViewModel = hiltViewModel()) {
    val inactive by vm.access.inactive.collectAsStateWithLifecycle()
    if (!vm.access.included || inactive) return
    var confirm by rememberSaveable { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    SettingsCard(Modifier.padding(top = 12.dp)) {
        SettingsRow(stringResource(R.string.beta_provider), BuildConfig.BETA_MODEL_NAME, divider = false,
            leading = { SettingsRowIcon(R.drawable.dsw_user_outline) })
        SettingsRow(stringResource(R.string.beta_remove), dividerInset = 62.dp, onClick = { confirm = true },
            leading = { SettingsRowIcon(R.drawable.dsw_trash_outline, tint = Dsh.colors.error) })
        if (failed) SettingsRow(stringResource(R.string.beta_remove_failed))
    }
    if (confirm) DDialog({ confirm = false }, stringResource(R.string.beta_remove), buttons = {
        DButton(stringResource(R.string.cancel), { confirm = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.beta_confirm), {
            confirm = false
            failed = runCatching { vm.access.retire() }.isFailure
        })
    }) {
        Text(stringResource(R.string.beta_remove_confirm), style = DshType.s14)
    }
}
