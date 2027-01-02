package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.GitStatus

@Composable
private fun GitStatus.indicator() = when (state) {
    "clean" -> R.string.git_panel_clean to Dsh.colors.positiveInk
    "modified" -> R.string.git_panel_modified to Dsh.colors.warnLabel
    "conflict" -> R.string.git_panel_conflict to Dsh.colors.error
    "empty" -> R.string.git_panel_empty to workBlue
    else -> R.string.git_panel_unknown to workMuted
}

@Composable
internal fun GitStatusSummary(report: GitStatus, open: () -> Unit) {
    val card: @Composable (GitStatus) -> Unit = { status ->
        val (label, tone) = status.indicator()
        val stamp = stringResource(R.string.git_panel_updated, Fmt.stamp(LocalContext.current, status.updated))
        PanelSummary(R.drawable.dsw_branch_outline, "Git · " + status.repo,
            listOfNotNull(status.current, stamp).joinToString(" · "), stringResource(label), tone, open)
    }
    if (rememberHomeMotion()) Crossfade(report, label = "gitStatus", content = card) else card(report)
}

@Composable
internal fun GitStatusDetails(report: GitStatus) {
    val (label, tone) = report.indicator()
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        WorkHeading(report.repo, stringResource(R.string.git_panel_updated, Fmt.dateTime(report.updated)))
        WorkCard {
            WorkTitle(R.drawable.dsw_folder_open_outline, stringResource(R.string.w_local)) {
                Text(stringResource(label), Modifier.background(tone.copy(.11f), CircleShape)
                    .padding(horizontal = 9.dp, vertical = 4.dp), color = tone, style = DshType.xxs12m)
            }
            report.local?.let { Text(it, style = DshType.xs13, color = workInk) }
            report.remote?.let {
                Box(Modifier.fillMaxWidth().height(1.dp).background(workLine))
                WorkTitle(R.drawable.dsw_globe_outline, stringResource(R.string.git_panel_remote))
                Text(it, style = DshType.xs13, color = workInk)
            }
        }
        if (report.branches.isNotEmpty()) WorkCard {
            WorkTitle(R.drawable.dsw_branch_outline, stringResource(R.string.git_panel_branches)) {
                Text(report.branches.size.toString(), style = DshType.xs13m, color = workMuted)
            }
            report.branches.forEach { name ->
                val current = name == report.current
                val main = name == report.main
                val accent = when {
                    report.main == null -> workMuted
                    main -> workBlue
                    Dsh.colors.isDark -> Color(0xFFC8A9FF)
                    else -> Color(0xFF7444A9)
                }
                Row(Modifier.fillMaxWidth().background(if (current) accent.copy(.10f) else Color.Transparent, Radius.md)
                    .padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).background(accent, CircleShape))
                    if (report.main != null) Text(stringResource(if (main) R.string.git_panel_main else R.string.git_panel_side),
                        color = accent, style = DshType.xxs12m)
                    Text(name, Modifier.weight(1f), color = workInk, style = DshType.xs13m)
                    if (current) {
                        DIcon(R.drawable.dsw_check_circle_fill, size = 15.dp, tint = Dsh.colors.positiveInk)
                        Text(stringResource(R.string.git_panel_current), color = Dsh.colors.positiveInk, style = DshType.xxs12m)
                    }
                }
            }
        }
    }
}
