package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.designsystem.BoundedBottomSheet
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.choiceTile

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsDisclosure(
    id: Int,
    title: String,
    summary: String? = null,
    icon: Int? = null,
    initiallyOpen: Boolean = false,
    content: @Composable (() -> Unit) -> Unit,
) {
    val requestedPanel = io.github.jackwener.dsh.core.designsystem.LocalSearchPanel.current
    var open by androidx.compose.runtime.saveable.rememberSaveable(id) { mutableStateOf(initiallyOpen || requestedPanel == title) }
    PreferenceRow(title, summary, icon) { open = true }
    if (open) {
        val close = { open = false }
        BoundedBottomSheet(onDismissRequest = close,
            containerColor = Dsh.colors.bgLayer1) {
            Text(title, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                style = DshType.l20, color = Dsh.colors.labelPrimary)
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
                .padding(bottom = 20.dp)) { content(close) }
        }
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
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).choiceTile(active, Radius.md, role = Role.RadioButton) {
                        close(); if (!active) onSelect(index)
                    }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(label, Modifier.weight(1f), style = DshType.base16, color = if (active) colors.selectedInk else colors.labelPrimary)
                    if (active) DIcon(R.drawable.dsw_check_outline, size = 16.dp, tint = colors.selectedInk)
                    else Box(Modifier.width(16.dp))
                }
            }
        }
    }
}
