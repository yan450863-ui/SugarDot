package io.github.jackwener.dsh.feature.settings

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*

internal val serviceBlue: Color @Composable get() = Dsh.colors.actionInk
internal val serviceGreen: Color @Composable get() = Dsh.colors.positiveInk
internal val serviceInk: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.labelPrimary else Color(0xFF293851)
internal val serviceMuted: Color @Composable get() = Dsh.colors.labelSecondary

@Composable
internal fun ServiceCard(tinted: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(19.dp)
    val end = if (tinted) lerp(c.bgLayer1, serviceBlue, .066f) else c.bgLayer1
    Column(Modifier.fillMaxWidth().clip(shape).background(Brush.linearGradient(listOf(c.bgLayer1, end)))
        .border(1.dp, if (c.isDark) serviceBlue.copy(.11f) else c.borderL2, shape), content = content)
}

@Composable
internal fun ServiceTool(icon: Int, label: String, primary: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(13.dp)
    Box(Modifier.size(48.dp).pressable(click, shape, enabled = enabled, onClickLabel = label), contentAlignment = Alignment.Center) {
        val start = if (primary) c.selectionAccent else c.bgLayer1
        val end = if (primary) c.actionInk else c.bgLayer1
        Box(Modifier.size(37.dp).background(Brush.linearGradient(listOf(start,end)),shape).border(1.dp,serviceBlue.copy(.13f),shape), contentAlignment = Alignment.Center) {
            DIcon(icon, size = if (primary) 22.dp else 18.dp, tint = if (primary) c.onSelectionAccent else serviceMuted, contentDescription = label)
        }
    }
}

@Composable
internal fun ServiceChip(label: String, icon: Int? = null, enabled: Boolean = true, compact: Boolean = false, click: () -> Unit) {
    val blue = if (enabled) serviceBlue else serviceMuted
    val padding = if (compact) PaddingValues(horizontal = 8.dp, vertical = 3.dp)
        else PaddingValues(horizontal = 10.dp, vertical = 6.dp)
    Box(Modifier.sizeIn(minWidth = if (compact) 48.dp else 0.dp, minHeight = if (compact) 48.dp else 44.dp).pressable(click, Radius.md, enabled = enabled),
        contentAlignment = Alignment.Center) {
        Row(Modifier.background(blue.copy(.095f), Radius.tile).padding(padding),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (icon != null) DIcon(icon, size = 14.dp, tint = blue)
            Text(label, color = blue, style = DshType.xxs12m, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun ServiceDot(tone: Color, testing: Boolean = false) {
    val pulse = if (testing) rememberInfiniteTransition(label = "testing").animateFloat(
        .3f, 1f, infiniteRepeatable(tween(550), RepeatMode.Reverse), label = "light") else null
    Box(Modifier.size(10.dp).graphicsLayer { alpha = pulse?.value ?: 1f }
        .background(tone.copy(.15f), CircleShape), contentAlignment = Alignment.Center) {
        Box(Modifier.size(6.dp).background(tone, CircleShape))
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
        Text(label, Modifier.widthIn(min = 76.dp, max = 96.dp), style = DshType.xs13m, color = serviceMuted)
        ServiceInput(label, value, hint, enabled, type, Modifier.weight(1f), change)
    }
}

@Composable
internal fun ServiceIdentity(name: String, icon: String, enabled: Boolean, canEdit: Boolean,
                             signedIn: Boolean? = null, connected: Boolean? = null, editIcon: (() -> Unit)? = null,
                             refreshIcon: (() -> Unit)? = null,
                             toggle: (Boolean) -> Unit) {
    val label = name.ifBlank { stringResource(R.string.ms_detail) }
    val c = Dsh.colors
    val status = when {
        !enabled -> R.string.magpie_provider_stopped
        signedIn == true -> R.string.deepseek_official_signed_in
        signedIn == false -> R.string.ms_signed_out
        connected == false -> R.string.ms_issues
        connected == true -> R.string.conn_connected
        else -> R.string.ms_enabled
    }
    ServiceCard(tinted = true) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            var menu by remember { mutableStateOf(false) }
            Box(Modifier.size(50.dp).then(if (editIcon == null) Modifier else Modifier.pressable({ menu = true },
                enabled = canEdit, onClickLabel = stringResource(R.string.svc_icon))), contentAlignment = Alignment.Center) {
                ProviderMark(icon, label, 43.dp)
                if (editIcon != null) DIcon(R.drawable.dsw_edit_outline, Modifier.align(Alignment.BottomEnd)
                    .background(c.selectionAccent, CircleShape).border(1.5.dp, c.bgLayer1, CircleShape).padding(5.dp),
                    size = 12.dp, tint = c.onSelectionAccent,
                    contentDescription = stringResource(R.string.svc_icon))
                if (editIcon != null) DMenu(menu, { menu = false }) {
                    MenuItem(stringResource(R.string.svc_icon_change), { menu = false; editIcon() }, R.drawable.dsw_edit_outline)
                    MenuItem(stringResource(R.string.magpie_refresh), { menu = false; refreshIcon?.invoke() },
                        R.drawable.dsw_refresh_outline, enabled = refreshIcon != null)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(label, style = DshType.l20, color = serviceInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ServiceDot(when { !enabled || signedIn == false -> serviceMuted; connected == false -> c.error; else -> c.success })
                    Text(stringResource(status), style = DshType.xxs12, color = serviceMuted)
                }
            }
            ServiceToggle(label, enabled, canEdit, toggle)
        }
    }
}
