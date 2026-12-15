package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.feature.settings.CapabilitySheet
import kotlin.random.Random

@Composable
internal fun BuddyLibrary() {
    val preferences = LocalContext.current.getSharedPreferences(BuddyStyle.PREFERENCES, 0)
    var favorite by remember { mutableStateOf(preferences.buddyStyle(BuddyStyle.FAVORITE)) }
    var open by rememberSaveable { mutableStateOf(false) }
    val preview = favorite ?: BuddyStyle(BuddyRole.Violet, BuddyHat.None, BuddyFace.Glasses)
    PanelItem(R.drawable.dsw_sparkle, stringResource(R.string.buddy_library),
        stringResource(favorite?.role?.label ?: R.string.buddy_auto),
        leading = { BuddyPortrait(preview, Modifier.size(30.dp)) }) { open = true }
    if (open) BuddyWardrobe(preview, true, { open = false }) { choice ->
        preferences.edit().putString(BuddyStyle.FAVORITE, choice?.encode()).apply()
        favorite = choice
        open = false
    }
}

@Composable
internal fun BuddyWardrobe(initial: BuddyStyle, defaultStyle: Boolean, dismiss: () -> Unit, save: (BuddyStyle?) -> Unit) {
    var encoded by rememberSaveable(initial) { mutableStateOf(initial.encode()) }
    val draft = BuddyStyle.decode(encoded) ?: initial
    fun change(value: BuddyStyle) { encoded = value.encode() }
    CapabilitySheet(dismiss) { body ->
        Column(body.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.buddy_library), Modifier.weight(1f), style = DshType.base16m)
                TextButton(onClick = { save(draft) }) { Text(stringResource(R.string.fr_finish)) }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BuddyPortrait(draft, Modifier.size(76.dp), active = true)
                    Text(stringResource(draft.role.label), Modifier.weight(1f), style = DshType.base16m)
                    DButton(stringResource(R.string.buddy_shuffle), { change(BuddyStyle.random(Random.Default, listOf(draft))) },
                        variant = BtnVariant.Outline)
                }
                if (defaultStyle) Text(stringResource(R.string.buddy_hint), style = DshType.xs13, color = Dsh.colors.labelSecondary)
                Options(R.string.buddy_role, BuddyRole.entries, draft.role, { it.label }, { draft.copy(role = it) }, ::change)
                Options(R.string.buddy_hat, BuddyHat.entries, draft.hat, { it.label }, { draft.copy(hat = it) }, ::change)
                Options(R.string.buddy_face, BuddyFace.entries, draft.face, { it.label }, { draft.copy(face = it) }, ::change)
                if (defaultStyle) TextButton(onClick = { save(null) }) { Text(stringResource(R.string.buddy_reset)) }
            }
        }
    }
}

@Composable
private fun <Option> Options(title: Int, values: List<Option>, selected: Option, label: (Option) -> Int,
                              preview: (Option) -> BuddyStyle, choose: (BuddyStyle) -> Unit) {
    val colors = Dsh.colors
    Text(stringResource(title), style = DshType.s14m)
    Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        values.forEach { item ->
            val style = preview(item)
            val checked = item == selected
            Column(Modifier.clip(Radius.lg).background(if (checked) colors.selectionAccent else colors.selector)
                .selectable(checked, role = Role.RadioButton) { choose(style) }
                .widthIn(min = 62.dp).padding(horizontal = 8.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                BuddyPortrait(style, Modifier.size(36.dp))
                Text(stringResource(label(item)), style = DshType.xs13,
                    color = if (checked) colors.onSelectionAccent else colors.labelPrimary)
            }
        }
    }
}
