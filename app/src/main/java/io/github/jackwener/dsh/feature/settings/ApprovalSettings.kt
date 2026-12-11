package io.github.jackwener.dsh.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.RiskConfirmDialog
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.feature.conversation.PresetUi

@Composable
internal fun DefaultApprovalRow(preset: PermissionPreset, onPreset: (PermissionPreset) -> Unit) {
    var confirmFull by remember { mutableStateOf(false) }
    SettingsChoice(R.string.set_permission, stringResource(R.string.set_permission), stringResource(R.string.permission_inheritance_desc),
        PermissionPreset.entries.map { stringResource(PresetUi.label(it)) }, preset.ordinal) { index ->
        val selected = PermissionPreset.entries[index]
        if (selected == PermissionPreset.Full && preset != PermissionPreset.Full) confirmFull = true
        else onPreset(selected)
    }
    if (confirmFull) RiskConfirmDialog(
        stringResource(R.string.full_confirm_title), stringResource(R.string.full_confirm_body), stringResource(R.string.full_confirm_check),
        stringResource(R.string.full_confirm_ok), stringResource(R.string.cancel),
        onConfirm = { confirmFull = false; onPreset(PermissionPreset.Full) }, onDismiss = { confirmFull = false },
    )
}
