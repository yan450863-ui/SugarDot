package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.RiskConfirmDialog
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.model.PermissionPreset

@Composable
internal fun ApprovalChip(
    preset: PermissionPreset,
    narrow: Boolean,
    onPreset: (PermissionPreset) -> Unit,
    open: Boolean,
    onOpen: (Boolean) -> Unit,
    settled: () -> Boolean,
    permissionDefault: PermissionPreset? = null,
    followsDefault: Boolean = false,
    onFollow: () -> Unit = {},
) {
    val c = Dsh.colors
    val presetLabel = stringResource(PresetUi.label(preset))
    val desc = stringResource(R.string.session_approval_desc, presetLabel)
    val full = preset == PermissionPreset.Full
    var confirmFull by remember { mutableStateOf(false) }
    LaunchedEffect(open, preset) { confirmFull = false }
    Row(Modifier.heightIn(min = 28.dp).widthIn(max = 180.dp).clip(Radius.sm)
        .background(if (full) c.warnTertiary else c.selector).pressable({ if (settled()) onOpen(true) }, Radius.sm)
        .semantics(mergeDescendants = true) { contentDescription = desc }.padding(start = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(PresetUi.icon(preset), size = 14.dp, tint = if (full) c.warnLabel else c.labelSecondary)
        if (!narrow) {
            Spacer(Modifier.width(4.dp))
            Text(presetLabel, Modifier.weight(1f, fill = false), style = DshType.xs13m,
                color = if (full) c.warnLabel else c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Chevron(Modifier.padding(start = 2.dp), size = 12.dp)
    }
    if (open) DDialog({ onOpen(false) }, stringResource(R.string.session_approval), buttons = {
        DButton(stringResource(R.string.close), { onOpen(false) })
    }) {
        if (permissionDefault != null) DefaultPermissionChoice(preset, permissionDefault, followsDefault) {
            onFollow()
            onOpen(false)
        }
        PermissionPreset.entries.forEach { candidate ->
            MenuItem(stringResource(PresetUi.label(candidate)), {
                if (candidate == PermissionPreset.Full && preset != PermissionPreset.Full) {
                    confirmFull = true
                } else if (candidate != preset || followsDefault) onPreset(candidate)
            }, PresetUi.icon(candidate), stringResource(PresetUi.desc(candidate)),
                selected = !followsDefault && candidate == preset)
        }
    }
    if (confirmFull) RiskConfirmDialog(
        stringResource(R.string.full_confirm_title), stringResource(R.string.full_confirm_body), stringResource(R.string.full_confirm_check),
        stringResource(R.string.full_confirm_ok), stringResource(R.string.cancel),
        onConfirm = {
            confirmFull = false
            onPreset(PermissionPreset.Full)
        }, onDismiss = { confirmFull = false },
    )
}

@Composable
internal fun DefaultPermissionChoice(current: PermissionPreset, default: PermissionPreset,
                                     follows: Boolean, onFollow: () -> Unit) {
    var confirm by remember(current, default) { mutableStateOf(false) }
    MenuItem(stringResource(R.string.permission_follow_default, stringResource(PresetUi.label(default))), {
        if (default == PermissionPreset.Full && current != default) confirm = true else onFollow()
    }, selected = follows)
    if (confirm) RiskConfirmDialog(
        stringResource(R.string.full_confirm_title), stringResource(R.string.full_confirm_body), stringResource(R.string.full_confirm_check),
        stringResource(R.string.full_confirm_ok), stringResource(R.string.cancel),
        onConfirm = { confirm = false; onFollow() }, onDismiss = { confirm = false },
    )
}
