package io.github.jackwener.dsh.feature.settings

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

internal val serviceBlue: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.link else Color(0xFF437BC6)
internal val serviceGreen: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.success else Color(0xFF25896F)
internal val serviceInk: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.labelPrimary else Color(0xFF293851)
internal val serviceMuted: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.labelSecondary else Color(0xFF657B9C)

@Composable
internal fun ServiceCard(tinted: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(19.dp)
    val end = if (tinted) lerp(c.bgLayer1, serviceBlue, .066f) else c.bgLayer1
    Column(Modifier.fillMaxWidth().clip(shape).background(Brush.linearGradient(listOf(c.bgLayer1, end)))
        .border(1.dp, serviceBlue.copy(.11f), shape), content = content)
}

@Composable
internal fun ServiceTool(icon: Int, label: String, primary: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(13.dp)
    Box(Modifier.size(44.dp).pressable(click, shape, enabled = enabled, onClickLabel = label), contentAlignment = Alignment.Center) {
        val start = if (primary) Color(0xFF72B8FF) else c.bgLayer1
        val end = if (primary) Color(0xFF5583EE) else c.bgLayer1.copy(.7f)
        Box(Modifier.size(37.dp).background(Brush.linearGradient(listOf(start,end)),shape).border(1.dp,serviceBlue.copy(.13f),shape), contentAlignment = Alignment.Center) {
            DIcon(icon, size = if (primary) 22.dp else 18.dp, tint = if (primary) Color.White else serviceMuted, contentDescription = label)
        }
    }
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
internal fun ServiceDot(tone: Color) {
    Box(Modifier.size(10.dp).background(tone.copy(.15f), CircleShape),contentAlignment = Alignment.Center) {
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
internal fun ServiceIdentity(name: String, icon: String, amount: String?, checking: Boolean,
                             enabled: Boolean, canEdit: Boolean, toggle: (Boolean) -> Unit) {
    val label = name.ifBlank { stringResource(R.string.ms_detail) }
    val c = Dsh.colors
    val edge = lerp(c.bgLayer1, serviceBlue, if (c.isDark) .32f else .23f)
    Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(c.bgLayer1, edge)), RoundedCornerShape(21.dp))
        .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ProviderMark(icon, label, 36.dp)
            Text(label, Modifier.weight(1f), style = DshType.l20, color = serviceInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ServiceToggle(label, enabled, canEdit, toggle)
        }
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.svc_balance), style = DshType.xxs12, color = serviceMuted)
        if (checking) Spinner(21.dp) else Text(amount ?: "?", style = DshType.l20, color = serviceInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
