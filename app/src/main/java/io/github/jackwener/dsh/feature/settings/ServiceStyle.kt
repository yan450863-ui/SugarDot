package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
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
internal fun EndpointControl(protocol: String, url: String, enabled: Boolean, choose: () -> Unit, edit: (String) -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val c = Dsh.colors
    val blue = serviceBlue
    Column(Modifier.padding(horizontal = 12.dp, vertical = 11.dp).fillMaxWidth().background(
        Brush.linearGradient(listOf(lerp(c.bgLayer1, blue, .055f), lerp(c.bgLayer1, blue, .115f))), shape)
        .border(1.dp, blue.copy(.15f), shape).padding(horizontal = 11.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { ServiceChip(protocol + "  ﹀", enabled = enabled, click = choose) }
            Text(stringResource(R.string.magpie_base), color = serviceMuted, style = DshType.xxs12)
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 38.dp).padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            DIcon(R.drawable.dsw_code_outline, size = 15.dp, tint = blue)
            BasicTextField(url, edit, Modifier.weight(1f).semantics { contentDescription = protocol + " URL" }, enabled = enabled,
                singleLine = true, textStyle = DshType.s14.copy(color = serviceInk), cursorBrush = SolidColor(blue),
                decorationBox = { field -> if (url.isEmpty()) Text("https://", style = DshType.s14, color = serviceMuted); field() })
        }
    }
}

@Composable
internal fun ServiceIdentity(name: String, edit: (String) -> Unit, icon: String, enabled: Boolean, canEdit: Boolean, mark: () -> Unit, toggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val label = stringResource(R.string.magpie_name)
        Box(Modifier.size(44.dp).background(if (Dsh.colors.isDark) Color(0xFFCFD8E6) else serviceBlue.copy(.07f), Radius.md)
            .pressable(mark, enabled = canEdit), contentAlignment = Alignment.Center) {
            ProviderMark(icon,name,35.dp)
            DIcon(R.drawable.dsw_edit_outline,Modifier.align(Alignment.BottomEnd).background(Dsh.colors.bgLayer1,CircleShape),
                size = 15.dp, tint = serviceBlue, contentDescription = stringResource(R.string.settings_icon))
        }
        Column(Modifier.weight(1f)) {
            BasicTextField(name, edit, Modifier.fillMaxWidth().semantics { contentDescription = label }, enabled = canEdit, singleLine = true,
                textStyle = DshType.base16m.copy(color = serviceInk, fontWeight = FontWeight.Bold), cursorBrush = SolidColor(serviceBlue),
                decorationBox = { field -> if (name.isEmpty()) Text(label, color = serviceMuted); field() })
            Text(stringResource(R.string.svc_third), style = DshType.xxs12, color = serviceMuted)
        }
        ServiceToggle(name.ifBlank { label }, enabled, canEdit, toggle)
    }
    HDivider(Modifier.padding(horizontal = 14.dp))
}
