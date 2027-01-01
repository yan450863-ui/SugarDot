package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.ColumnScope
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DDialogFrame
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.IconBtn
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.jackwener.dsh.core.designsystem.FeedbackHost
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.ChoiceStrip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.DRadioButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.choiceTile

@Composable
internal fun SettingsWindow(
    close: () -> Unit,
    pageTitle: String? = null,
    actions: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    if (pageTitle == null) {
        DDialogFrame(close, content = content)
    } else {
        Dialog(close, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            FeedbackHost(newWindow = true) {
                SettingsPage(pageTitle, close, actions = actions, scrollContent = false) {
                    Column(Modifier.fillMaxWidth(), content = content)
                }
            }
        }
    }
}

@Composable
internal fun SettingsPanel(
    title: String, close: () -> Unit, page: Boolean = false,
    header: @Composable () -> Unit = {}, actions: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    SettingsWindow(close, if (page) title else null, actions) {
        if (!page) Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = DshType.l20, color = Dsh.colors.labelPrimary)
            actions()
            IconBtn(R.drawable.dsw_close_outline, close, size = 48.dp, contentDescription = stringResource(R.string.close))
        }
        header()
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(bottom = 20.dp), content = content)
    }
}

@Composable
internal fun SettingsHelp(title: String, content: @Composable ColumnScope.() -> Unit) {
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    IconBtn(R.drawable.dsw_info_outline, { open = true }, contentDescription = title,
        size = 48.dp, iconSize = 20.dp, tint = Dsh.colors.labelSecondary)
    if (open) DDialog({ open = false }, title, buttons = {
        DButton(stringResource(R.string.close), { open = false })
    }, content = content)
}

@Composable
internal fun SettingsDisclosure(
    id: Int,
    title: String,
    summary: String? = null,
    icon: Int? = null,
    initiallyOpen: Boolean = false,
    page: Boolean = false,
    sheet: Boolean = false,
    content: @Composable (() -> Unit) -> Unit,
) {
    val requestedPanel = io.github.jackwener.dsh.core.designsystem.LocalSearchPanel.current
    var open by androidx.compose.runtime.saveable.rememberSaveable(id) { mutableStateOf(initiallyOpen || requestedPanel == title) }
    PreferenceRow(title, summary, icon) { open = true }
    if (open) {
        val close = { open = false }
        if (sheet) ServiceSheet(title, close, done = false) { content(close) }
        else SettingsPanel(title, close, page) { content(close) }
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
    enabled: Boolean = true,
    onSelect: (Int) -> Unit,
) {
    if (icon == null && choices.size <= 4) {
        SettingsRow(title, description, stacked = true, divider = false) {
            ChoiceStrip(choices, selected, Modifier.fillMaxWidth(), enabled = { enabled }, onSelect = onSelect)
        }
        return
    }
    val colors = Dsh.colors
    SettingsDisclosure(id, title, choices.getOrNull(selected), icon = icon) { close ->
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 6.dp).selectableGroup()) {
            if (!description.isNullOrBlank()) Text(description, Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = DshType.xxxs11, color = colors.labelSecondary)
            choices.forEachIndexed { index, label ->
                val active = index == selected
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).choiceTile(active, Radius.md, enabled = enabled, role = Role.RadioButton) {
                        close(); if (!active) onSelect(index)
                    }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(label, Modifier.weight(1f), style = DshType.base16, color = if (active) colors.selectedInk else colors.labelPrimary)
                    DRadioButton(active, onClick = null, enabled = enabled)
                }
            }
        }
    }
}
