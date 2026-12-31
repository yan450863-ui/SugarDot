package io.github.jackwener.dsh.feature.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow

internal data class ReleaseNote(val version: String, val date: String?, @StringRes val note: Int)

// Entries track shipped mobile packages; internal build 40 never shipped independently.
internal val releaseNotes = listOf(
    ReleaseNote("4.2.1", "2027-01-01", R.string.release_note_sugar_4_2_1),
    ReleaseNote("4.2.0", "2027-01-01", R.string.release_note_sugar_4_2_0),
    ReleaseNote("4.1.11", "2026-12-31", R.string.release_note_sugar_4_1_11),
    ReleaseNote("4.1.10", "2026-12-31", R.string.release_note_sugar_4_1_10),
    ReleaseNote("4.1.9", "2026-12-31", R.string.release_note_sugar_4_1_9),
    ReleaseNote("4.1.8", "2026-12-30", R.string.release_note_sugar_4_1_8),
    ReleaseNote("4.1.7", "2026-12-30", R.string.release_note_sugar_4_1_7),
    ReleaseNote("4.1.6", "2026-12-29", R.string.release_note_sugar_4_1_6),
    ReleaseNote("4.1.5", "2026-12-29", R.string.release_note_sugar_4_1_5),
    ReleaseNote("4.1.4", "2026-12-29", R.string.release_note_sugar_4_1_4),
    ReleaseNote("4.1.3", "2026-12-28", R.string.release_note_sugar_4_1_3),
    ReleaseNote("4.1.2", "2026-12-27", R.string.release_note_sugar_4_1_2),
    ReleaseNote("4.1.1", "2026-12-27", R.string.release_note_sugar_4_1_1),
    ReleaseNote("4.1.0", "2026-12-27", R.string.release_note_sugar_4_1_0),
    ReleaseNote("4.0.35", "2026-12-25", R.string.release_note_sugar_4_0_35),
    ReleaseNote("4.0.33", "2026-12-25", R.string.release_note_sugar_4_0_33),
    ReleaseNote("4.0.32", "2026-12-21", R.string.release_note_sugar_4_0_32),
    ReleaseNote("4.0.21", "2026-12-19", R.string.release_note_sugar_4_0_21),
    ReleaseNote("4.0.12", "2026-12-18", R.string.release_note_sugar_4_0_12),
    ReleaseNote("4.0.11", "2026-12-17", R.string.release_note_sugar_4_0_11),
    ReleaseNote("4.0.9", "2026-12-16", R.string.release_note_sugar_4_0_9),
    ReleaseNote("4.0.8", "2026-12-16", R.string.release_note_sugar_4_0_8),
    ReleaseNote("4.0.7", "2026-12-15", R.string.release_note_sugar_4_0_7),
    ReleaseNote("4.0.6", "2026-12-15", R.string.release_note_sugar_4_0_6),
    ReleaseNote("4.0.5", "2026-12-15", R.string.release_note_sugar_4_0_5),
    ReleaseNote("4.0.4", "2026-12-14", R.string.release_note_sugar_4_0_4),
    ReleaseNote("4.0.3", "2026-12-14", R.string.release_note_sugar_4_0_3),
    ReleaseNote("4.0.2", "2026-12-13", R.string.release_note_sugar_4_0_2),
    ReleaseNote("4.0.1", "2026-12-13", R.string.release_note_sugar_4_0_1),
    ReleaseNote("4.0.0", "2026-12-13", R.string.release_note_sugar_4_0_0),
    ReleaseNote("3.1.16", "2026-12-13", R.string.release_note_sugar_3_1_16),
    ReleaseNote("3.1.15", "2026-12-12", R.string.release_note_sugar_3_1_15),
    ReleaseNote("3.1.14", "2026-12-12", R.string.release_note_sugar_3_1_14),
    ReleaseNote("3.1.13", "2026-12-12", R.string.release_note_sugar_3_1_13),
    ReleaseNote("3.1.12", "2026-12-12", R.string.release_note_sugar_3_1_12),
    ReleaseNote("3.1.11", "2026-12-11", R.string.release_note_sugar_3_1_11),
    ReleaseNote("3.1.10", "2026-12-11", R.string.release_note_sugar_3_1_10),
    ReleaseNote("3.1.9", "2026-12-11", R.string.release_note_sugar_3_1_9),
    ReleaseNote("3.1.8", "2026-12-10", R.string.release_note_sugar_3_1_8),
    ReleaseNote("3.1.7", "2026-12-10", R.string.release_note_sugar_3_1_7),
    ReleaseNote("3.1.6", "2026-12-09", R.string.release_note_sugar_3_1_6),
    ReleaseNote("3.1.5", "2026-12-06", R.string.release_note_sugar_3_1_5),
    ReleaseNote("3.1.1", "2026-12-04", R.string.release_note_sugar_3_1_1),
    ReleaseNote("3.1.0", "2026-12-04", R.string.release_note_sugar_3_1_0),
    ReleaseNote("3.0.0", "2026-12-04", R.string.release_note_sugar_3_0_0),
    ReleaseNote("2.7.0", "2026-12-04", R.string.release_note_sugar_2_7_0),
    ReleaseNote("2.1.3", "2026-12-04", R.string.release_note_sugar_2_1_3),
    ReleaseNote("2.1.2", "2026-12-03", R.string.release_note_sugar_2_1_2),
    ReleaseNote("2.1.1", "2026-12-03", R.string.release_note_sugar_2_1_1),
    ReleaseNote("2.1", "2026-12-03", R.string.release_note_sugar_2_1),
    ReleaseNote("2.0.3", "2026-12-03", R.string.release_note_2_0_3),
    ReleaseNote("2.0.2", "2026-12-02", R.string.release_note_2_0_2),
    ReleaseNote("2.0.1", "2026-12-02", R.string.release_note_2_0_1),
    ReleaseNote("2.0", "2026-12-02", R.string.release_note_2_0),
    ReleaseNote("1.2.19", "2026-12-02", R.string.release_note_1_2_19),
    ReleaseNote("1.2.18", "2026-12-02", R.string.release_note_1_2_18),
    ReleaseNote("1.2.17", "2026-12-02", R.string.release_note_1_2_17),
    ReleaseNote("1.2.16", "2026-12-02", R.string.release_note_1_2_16),
    ReleaseNote("1.2.15", "2026-12-01", R.string.release_note_1_2_15),
    ReleaseNote("1.2.14", "2026-12-01", R.string.release_note_1_2_14),
    ReleaseNote("1.2.13", "2026-12-01", R.string.release_note_1_2_13),
    ReleaseNote("1.2.12", "2026-12-01", R.string.release_note_1_2_12),
    ReleaseNote("1.2.11", "2026-12-01", R.string.release_note_1_2_11),
    ReleaseNote("1.2.10", "2026-12-01", R.string.release_note_1_2_10),
    ReleaseNote("1.2.9", "2026-12-01", R.string.release_note_1_2_9),
    ReleaseNote("1.2.8", "2026-12-01", R.string.release_note_1_2_8),
    ReleaseNote("1.2.7", "2026-12-01", R.string.release_note_1_2_7),
    ReleaseNote("1.2.6", "2026-12-01", R.string.release_note_1_2_6),
    ReleaseNote("1.2.5", "2026-12-01", R.string.release_note_1_2_5),
    ReleaseNote("1.2.4", "2026-12-01", R.string.release_note_1_2_4),
    ReleaseNote("1.2.3", "2026-12-01", R.string.release_note_1_2_3),
    ReleaseNote("1.2.2", "2026-12-01", R.string.release_note_1_2_2),
    ReleaseNote("1.2.1", "2026-12-01", R.string.release_note_1_2_1),
    ReleaseNote("1.2", "2026-12-01", R.string.release_note_1_2),
    ReleaseNote("1.1", "2026-11-30", R.string.release_note_1_1),
    ReleaseNote("1.0", "2026-11-30", R.string.release_note_1_0),
    ReleaseNote("0.3.11-linux.4.7", "2026-11-30", R.string.release_note_4_7),
    ReleaseNote("0.3.11-linux.4.6", "2026-11-30", R.string.release_note_4_6),
    ReleaseNote("0.3.11-linux.4.5", "2026-11-30", R.string.release_note_4_5),
    ReleaseNote("0.3.11-linux.4.3", "2026-11-30", R.string.release_note_4_3),
    ReleaseNote("0.3.11-linux.4.2", "2026-11-30", R.string.release_note_4_2),
    ReleaseNote("0.3.11-linux.4.1", "2026-11-30", R.string.release_note_4_1),
    ReleaseNote("0.3.11-linux.4", "2026-11-30", R.string.release_note_4),
    ReleaseNote("0.3.11-linux.3.2", "2026-11-30", R.string.release_note_3_2),
    ReleaseNote("0.3.11-linux.3.1", "2026-11-30", R.string.release_note_3_1),
    ReleaseNote("0.3.11-linux.3", "2026-11-29", R.string.release_note_3),
    ReleaseNote("0.3.11-linux.2.2", null, R.string.release_note_2_2),
    ReleaseNote("0.3.11-linux.2.1", null, R.string.release_note_2_1),
    ReleaseNote("0.3.11-linux.2", null, R.string.release_note_2),
    ReleaseNote("v0.1", null, R.string.release_note_v01),
)

@Composable
internal fun ReleaseHistorySection() {
    releaseNotes.groupBy { it.date }.forEach { (date, entries) ->
        SettingsGroupTitle(date ?: stringResource(R.string.release_history_date_unknown))
        SettingsCard {
            entries.forEachIndexed { index, item ->
                val current = item.version == BuildConfig.VERSION_NAME
                val title = if (current) "${item.version} · ${stringResource(R.string.release_history_current)}" else item.version
                var expanded by rememberSaveable(item.version) { mutableStateOf(current || item == releaseNotes.first()) }
                SettingsRow(title, if (expanded) stringResource(item.note) else null,
                    onClick = { expanded = !expanded }, divider = index > 0,
                    titleColor = if (current) Dsh.colors.actionInk else Dsh.colors.labelPrimary) {
                    val state = stringResource(if (expanded) R.string.sugar_settings_expanded else R.string.sugar_settings_collapsed)
                    DIcon(if (expanded) R.drawable.dsw_chevron_down_outline else R.drawable.dsw_chevron_right_outline,
                        Modifier.semantics { stateDescription = state }, size = 16.dp, tint = Dsh.colors.labelSecondary)
                }
            }
        }
    }
}
