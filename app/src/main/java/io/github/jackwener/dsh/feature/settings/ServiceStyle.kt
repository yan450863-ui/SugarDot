package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*

internal val serviceBlue: Color @Composable get() = Dsh.colors.actionInk
internal val serviceGreen: Color @Composable get() = Dsh.colors.positiveInk
internal val serviceInk: Color @Composable get() = Dsh.colors.labelPrimary
internal val serviceMuted: Color @Composable get() = Dsh.colors.labelSecondary

@Suppress("UNUSED_PARAMETER") // The gallery also calls the previous tinted variant.
@Composable
internal fun ServiceCard(tinted: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    SettingsCard(content = content)
}

@Composable
internal fun ServiceTool(icon: Int, label: String, primary: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    IconBtn(icon, click, contentDescription = label, size = 48.dp, iconSize = 22.dp,
        tint = if (primary) serviceBlue else serviceMuted, enabled = enabled)
}

@Composable
internal fun ServiceChip(label: String, icon: Int? = null, enabled: Boolean = true, click: () -> Unit) {
    val blue = if (enabled) serviceBlue else serviceMuted
    Box(Modifier.heightIn(min = 44.dp).pressable(click, Radius.md, enabled = enabled),contentAlignment = Alignment.Center) {
        Row(Modifier.background(blue.copy(.095f), RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (icon != null) DIcon(icon, size = 14.dp, tint = blue)
            Text(label, color = blue, style = DshType.xxs12m, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun ServiceSection(label: String, summary: String? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 5.dp, top = 11.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, Modifier.weight(1f), color = serviceMuted, style = DshType.xs13m)
        if (summary != null) Text(summary, style = DshType.xxs12, color = serviceMuted)
    }
}

@Composable
internal fun ServiceInput(label: String, value: String, hint: String = label, enabled: Boolean,
                          type: androidx.compose.ui.text.input.KeyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
                          modifier: Modifier = Modifier,
                          change: (String) -> Unit) {
    DInput(value, change, modifier.semantics { contentDescription = label }, placeholder = hint, enabled = enabled,
        keyboardType = type, secret = type == androidx.compose.ui.text.input.KeyboardType.Password,
        minHeight = 48.dp)
}

@Composable
internal fun ServiceLabeledInput(label: String, value: String, hint: String = label, enabled: Boolean,
                                 type: androidx.compose.ui.text.input.KeyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
                                 change: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.width(88.dp), style = DshType.xs13m, color = serviceMuted)
        ServiceInput(label, value, hint, enabled, type, Modifier.weight(1f), change)
    }
}

@Composable
internal fun ServiceIdentity(name: String, icon: String, amount: String?, checking: Boolean,
                             enabled: Boolean, canEdit: Boolean, onBalance: () -> Unit, toggle: (Boolean) -> Unit) {
    val label = name.ifBlank { stringResource(R.string.ms_detail) }
    ServiceCard {
        SettingsRow(label, divider = false, leading = { ProviderMark(icon, label, 30.dp) },
            trailing = { ServiceToggle(label, enabled, canEdit, toggle) })
        SettingsRow(stringResource(R.string.svc_balance), amount,
            onClick = if (canEdit) onBalance else null,
            leading = { SettingsRowIcon(R.drawable.dsw_gauge_outline) },
            trailing = {
                if (checking) Spinner(18.dp)
                else DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
            })
    }
}
