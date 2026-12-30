package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*

@Composable
internal fun SettingsSearch(query: String, modifier: Modifier = Modifier, close: (() -> Unit)? = null, hintId: Int = R.string.settings_search_hint, change: (String) -> Unit) {
    val c = Dsh.colors
    val hint = stringResource(hintId)
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusedState = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val focused = focusedState.value
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.lg).background(c.bgLayer1)
        .border(if (focused) 1.dp else Hairline, if (focused) c.info else c.borderL2, Radius.lg)
        .padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(query, change, Modifier.weight(1f).onFocusChanged { focusedState.value = it.isFocused }
            .semantics { contentDescription = hint }, singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { keyboard?.hide() }),
            textStyle = DshType.base16.copy(color = c.labelPrimary), cursorBrush = SolidColor(c.info),
            decorationBox = { field ->
                Row(Modifier.heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DIcon(R.drawable.dsw_search_outline, size = 19.dp, tint = c.labelSecondary)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text(hint, style = DshType.base16, color = c.labelSecondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                }
            })
        if (query.isNotEmpty() || close != null) {
            IconBtn(R.drawable.dsw_close_outline, {
                if (query.isNotEmpty()) change("") else close?.invoke()
            }, size = 48.dp, contentDescription = stringResource(
                if (query.isNotEmpty()) R.string.settings_search_clear else R.string.close))
        }
    }
}

@Composable
internal fun PreferenceRow(title: String, summary: String?, icon: Int?, inlineSummary: Boolean = false,
    beforeArrow: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val c = Dsh.colors
    val source = androidx.compose.runtime.remember { MutableInteractionSource() }
    if (LocalOverview.current && icon != null) {
        OverviewRow(title, icon, onClick) {
            if (!summary.isNullOrBlank()) Text(summary, Modifier.widthIn(max = 115.dp), style = DshType.xxs12,
                color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            beforeArrow?.invoke()
        }
        return
    }
    val stacked = !inlineSummary && (LocalDensity.current.fontScale > 1.2f || title.length > 11 || androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 350)
    Row(Modifier.settingSearchTarget(title).fillMaxWidth().heightIn(min = 58.dp).pressMotion(source, Radius.md, .992f)
        .clip(Radius.md).clickable(source, ripple(color = c.selectionAccent), role = Role.Button, onClick = onClick)
        .padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        icon?.let { SettingsRowIcon(it) }
        Column(Modifier.weight(1f)) {
            Text(title, style = DshType.base16, color = c.labelPrimary)
            if (stacked && !summary.isNullOrBlank()) Text(summary, style = DshType.s14, color = c.labelSecondary,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (!stacked && !summary.isNullOrBlank()) Text(summary, Modifier.widthIn(max = 132.dp),
            style = DshType.s14, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        beforeArrow?.invoke()
        DIcon(R.drawable.dsw_chevron_right_outline, size = 15.dp, tint = c.labelSecondary.copy(alpha = .65f))
    }
}
