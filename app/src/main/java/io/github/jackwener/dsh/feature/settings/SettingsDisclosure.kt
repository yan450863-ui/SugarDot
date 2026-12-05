package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.SettingsRowIcon

private class DisclosureState {
    var current by mutableStateOf<Int?>(null)
    var bounds: Rect? = null
    var host: LayoutCoordinates? = null

    fun close() {
        current = null
        bounds = null
    }
}

private val LocalDisclosure = staticCompositionLocalOf<DisclosureState?> { null }

@Composable
internal fun SettingsDisclosureHost(content: @Composable (Modifier) -> Unit) {
    val disclosure = remember { DisclosureState() }
    val modifier = Modifier.onGloballyPositioned { disclosure.host = it }
        .pointerInput(disclosure) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val opened = disclosure.current ?: return@awaitEachGesture
                val host = disclosure.host?.takeIf { it.isAttached } ?: return@awaitEachGesture
                if (disclosure.bounds?.contains(host.localToRoot(down.position)) != false) return@awaitEachGesture
                // Let the target handle the tap before collapsing; collapsing on down would move it.
                do {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                    if (change.changedToUpIgnoreConsumed()) {
                        if (disclosure.current == opened) disclosure.close()
                        break
                    }
                } while (change.pressed)
            }
        }
    CompositionLocalProvider(LocalDisclosure provides disclosure) { content(modifier) }
}

@Composable
internal fun SettingsDisclosure(
    id: Int,
    title: String,
    summary: String? = null,
    icon: Int? = null,
    content: @Composable (() -> Unit) -> Unit,
) {
    val disclosure = LocalDisclosure.current ?: remember { DisclosureState() }
    val expanded = disclosure.current == id
    DisposableEffect(disclosure, id) {
        onDispose { if (disclosure.current == id) disclosure.close() }
    }
    Column(Modifier.fillMaxWidth().onGloballyPositioned {
        if (disclosure.current == id) disclosure.bounds = it.boundsInRoot()
    }) {
        SettingsDisclosureHeader(title, summary, expanded, icon = icon) {
            if (expanded) disclosure.close() else {
                disclosure.close()
                disclosure.current = id
            }
        }
        if (expanded) content(disclosure::close)
    }
}

@Composable
internal fun SettingsDisclosureHeader(
    title: String,
    summary: String?,
    expanded: Boolean,
    group: Boolean = false,
    icon: Int? = null,
    enabled: Boolean = true,
    onToggle: () -> Unit,
) {
    val colors = Dsh.colors
    val state = stringResource(if (expanded) R.string.sugar_settings_expanded else R.string.sugar_settings_collapsed)
    val enlarged = LocalDensity.current.fontScale >= 1.2f
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (group) 44.dp else 48.dp).clip(Radius.md)
            .semantics { stateDescription = state }.clickable(enabled = enabled, role = Role.Button, onClick = onToggle)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        icon?.let {
            if (group) DIcon(it, size = 18.dp, tint = colors.labelSecondary)
            else SettingsRowIcon(it)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = if (group) DshType.xxs12m else DshType.s14m,
                color = if (group) colors.labelSecondary else colors.labelPrimary)
            if (!summary.isNullOrBlank()) Text(summary, style = DshType.xxxs11, color = colors.labelSecondary,
                maxLines = if (enlarged) 2 else 1, overflow = TextOverflow.Ellipsis)
        }
        DIcon(if (expanded) R.drawable.dsw_chevron_up_outline else R.drawable.dsw_chevron_down_outline,
            size = 16.dp, tint = colors.labelSecondary)
    }
}

@Composable
internal fun SettingsChoice(
    id: Int,
    title: String,
    description: String?,
    choices: List<String>,
    selected: Int,
    icon: Int? = null,
    onSelect: (Int) -> Unit,
) {
    val colors = Dsh.colors
    SettingsDisclosure(id, title, choices.getOrNull(selected), icon = icon) { close ->
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 6.dp).selectableGroup()) {
            if (!description.isNullOrBlank()) Text(description, Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = DshType.xxxs11, color = colors.labelSecondary)
            choices.forEachIndexed { index, label ->
                val active = index == selected
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(Radius.md)
                        .then(if (active) Modifier.background(colors.sidebarActive) else Modifier)
                        .selectable(active, role = Role.RadioButton) { close(); if (!active) onSelect(index) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(label, Modifier.weight(1f), style = DshType.s14, color = colors.labelPrimary)
                    if (active) DIcon(R.drawable.dsw_check_outline, size = 16.dp, tint = colors.info)
                    else Box(Modifier.width(16.dp))
                }
            }
        }
    }
}
