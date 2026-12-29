package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.FunctionPlan
import io.github.jackwener.dsh.core.data.FunctionVendor
import io.github.jackwener.dsh.core.designsystem.*

internal data class DefaultChatLabel(val name: String, val vendor: FunctionVendor?)

internal fun defaultChatLabel(plan: FunctionPlan?, provider: String?, model: String?): DefaultChatLabel? {
    val top = plan?.first ?: return null
    if (top.id != FunctionPlan.FOLLOW) return top.first?.let { DefaultChatLabel(it.name, top) }
    val id = model?.takeIf { it.isNotBlank() } ?: return null
    val vendor = plan.vendors.firstOrNull { it.id == provider.orEmpty() && it.models.any { m -> m.id == id } }
    val name = vendor?.models?.firstOrNull { it.id == id }?.name ?: return null
    return DefaultChatLabel(name, vendor)
}

@Composable
internal fun CapabilityGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(23.dp)).background(Dsh.colors.bgLayer1), content = content)
}

@Composable
internal fun CapabilityEntry(
    kind: FunctionModelGroup, subtitle: String?, status: String, statusTint: Color,
    divider: Boolean, chat: DefaultChatLabel?, linked: Boolean, extra: Int, muted: Boolean,
    onClick: () -> Unit
) {
    val c = Dsh.colors
    val primary = kind == FunctionModelGroup.Chat
    val accent = when (kind) {
        FunctionModelGroup.Chat -> c.selectionAccent
        FunctionModelGroup.Title -> Color(0xFF5467DB)
        FunctionModelGroup.Compress -> Color(0xFF3976CC)
        FunctionModelGroup.Subagent -> Color(0xFF5165D2)
        FunctionModelGroup.Vision -> Color(0xFF16857E)
        FunctionModelGroup.Search -> Color(0xFF187F9E)
        FunctionModelGroup.Image -> Color(0xFF9260BF)
        FunctionModelGroup.Video -> Color(0xFFBE587C)
    }
    val hue = if (c.isDark) androidx.compose.ui.graphics.lerp(accent, Color.White, .35f) else accent
    if (divider) Spacer(Modifier.fillMaxWidth().padding(start = 66.dp, end = 16.dp)
        .height(1.dp).background(c.labelTertiary.copy(alpha = .13f)))
    BoxWithConstraints(Modifier.fillMaxWidth().pressable(onClick = onClick)) {
        val tight = maxWidth < 330.dp
        val statusWidth = maxWidth * .31f
        val pad = if (tight) 10.dp else 15.dp
        val gap = if (tight) 8.dp else 12.dp
        Row(Modifier.fillMaxWidth().heightIn(min = if (primary) 81.dp else 69.dp)
            .padding(start = pad, end = pad, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(if (primary) 47.dp else if (tight) 34.dp else 39.dp)
                .background(hue.copy(alpha = if (c.isDark) .15f else .09f), RoundedCornerShape(if (primary) 16.dp else 13.dp)),
                contentAlignment = Alignment.Center) {
                val vendor = chat?.vendor
                if (primary && vendor != null) ProviderMark(vendor.icon, vendor.name, 30.dp)
                else DIcon(if (kind == FunctionModelGroup.Image) R.drawable.sugar_gallery else kind.icon,
                    size = if (primary) 24.dp else 20.dp, tint = hue)
            }
            Spacer(Modifier.width(gap))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(stringResource(kind.title), style = DshType.base16m,
                    color = if (muted) c.labelSecondary else c.labelPrimary)
                if (!subtitle.isNullOrBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                    if (linked) {
                        DIcon(R.drawable.dsw_link_outline, size = 14.dp, tint = c.selectionAccent,
                            contentDescription = stringResource(R.string.title_model_follow))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(subtitle, modifier = Modifier.weight(1f, fill = false), style = DshType.xs13,
                        color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (extra > 0) Text("+$extra", Modifier.padding(start = 5.dp), style = DshType.xs13m, color = c.selectionAccent)
                }
            }
            Spacer(Modifier.width(7.dp))
            if (!primary) {
                Spacer(Modifier.size(6.dp).background(statusTint, CircleShape))
                Spacer(Modifier.width(5.dp))
            }
            Text(status, Modifier.widthIn(max = statusWidth), style = DshType.xs13,
                color = if (primary) c.selectionAccent else c.labelSecondary)
            Spacer(Modifier.width(4.dp))
            DIcon(R.drawable.dsw_chevron_right_outline, size = 15.dp, tint = c.labelTertiary)
        }
    }
}

@Composable
internal fun CapabilityChoices(
    options: List<String>, selected: Int, enabled: Boolean, modifier: Modifier = Modifier,
    change: (Int) -> Unit
) {
    val c = Dsh.colors
    Row(modifier.selectableGroup().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEachIndexed { index, option ->
            val chosen = index == selected
            Box(Modifier.weight(1f).fillMaxHeight().heightIn(min = 42.dp).clip(RoundedCornerShape(13.dp))
                .background(if (chosen) Color(0xFF455FD8) else c.bgLayer2)
                .selectable(chosen, enabled, Role.RadioButton, onClick = { if (!chosen) change(index) })
                .padding(vertical = 8.dp, horizontal = 3.dp), contentAlignment = Alignment.Center) {
                Text(option, style = DshType.xs13m, color = if (chosen) Color.White else c.labelPrimary,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

@Composable
internal fun CapabilityPolicies(value: String, enabled: Boolean, label: @Composable (String) -> String, select: (String) -> Unit) {
    val c = Dsh.colors
    Column(Modifier.fillMaxWidth().padding(top = 4.dp).background(c.bgLayer1, RoundedCornerShape(19.dp))
        .padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(R.string.cap_manual to listOf("fixed", "order"), R.string.cap_auto to listOf("free", "cheap", "fast"))
            .forEach { (group, values) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(group), Modifier.widthIn(min = 36.dp, max = 70.dp).padding(end = 6.dp),
                        style = DshType.xs13, color = c.labelSecondary)
                    CapabilityChoices(values.map { label(it) }, values.indexOf(value), enabled, Modifier.weight(1f)) {
                        select(values[it])
                    }
                }
            }
    }
}

@Composable
internal fun CapabilitySwitch(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 8.dp), style = DshType.s14m)
        DSwitch(checked, change, enabled)
    }
}

@Composable
internal fun CapabilityRoute(text: String, chat: DefaultChatLabel? = null) {
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)
        .background(c.selectionAccent.copy(alpha = .09f), RoundedCornerShape(16.dp))
        .heightIn(min = 46.dp).padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(text, Modifier.weight(1f), style = DshType.xs13, color = c.selectionAccent)
        chat?.vendor?.let { ProviderMark(it.icon, it.name, 23.dp) }
        if (chat != null) Text(chat.name, Modifier.weight(1f, fill = false), style = DshType.s14m,
            color = c.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
