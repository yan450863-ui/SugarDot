package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*

private val MissionPhase.label get() = when (this) {
    MissionPhase.Planning -> R.string.pg_planning
    MissionPhase.Choice -> R.string.pg_choice
    MissionPhase.Running -> R.string.pg_running
    MissionPhase.Blocked -> R.string.pg_blocked
    MissionPhase.Limited -> R.string.pg_limited
    MissionPhase.Exhausted -> R.string.pg_exhausted
    MissionPhase.Done -> R.string.pg_done
    MissionPhase.Paused -> R.string.pg_paused
    MissionPhase.Cancelled -> R.string.pg_cancelled
}

private val Mission.explanation get() = when (issue) {
    "unknown" -> R.string.pg_uncertain
    "job" -> R.string.pg_job
    "quota" -> R.string.pg_quota
    "input" -> R.string.pg_input
    "dependency" -> R.string.pg_dependency
    "permission" -> R.string.pg_permission
    "failed" -> R.string.pg_failed
    "proposal" -> R.string.pg_proposal
    "unverified" -> R.string.pg_unverified
    "interrupted" -> R.string.pg_interrupted
    else -> if (jobs.isNotEmpty()) R.string.pg_job else null
}

@Composable
internal fun ModeLabel(kind: IntentKind, clear: () -> Unit) {
    val label = stringResource(if (kind == IntentKind.Plan) R.string.pg_plan else R.string.pg_goal)
    val close = stringResource(R.string.pg_clear)
    Text("$label   ×", Modifier.clip(Radius.lg).background(Dsh.colors.link.copy(alpha = .09f))
        .pressable(clear, Radius.lg).semantics { stateDescription = close }.padding(horizontal = 14.dp, vertical = 12.dp),
        style = DshType.xs13m, color = Dsh.colors.link)
}

@Composable
internal fun PlanGoalPanel(task: Mission, show: Boolean, expand: (Boolean) -> Unit, adjust: () -> Unit,
                           action: (MissionAction, String) -> Unit) {
    val c = Dsh.colors
    val accent = if (task.phase == MissionPhase.Done) c.success else c.link
    val toggle = stringResource(if (show) R.string.pg_collapse else R.string.pg_expand)
    val group = if (task.plan.steps.isNotEmpty()) task.plan.steps else task.plan.checks
    val number = if (task.reviewing || group.isEmpty()) "" else "  " + group.count { it.proof.isNotEmpty() } + "/" + group.size
    val state = stringResource(task.phase.label)
    val prefix = if (task.goal) stringResource(R.string.pg_goal) + " · " else ""
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.bgModule)) {
        Row(Modifier.fillMaxWidth().pressable({ expand(!show) }, Radius.lg)
            .semantics { stateDescription = toggle }.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            DIcon(if (task.goal) R.drawable.dsw_goal_outline else R.drawable.dsw_plan_outline, size = 17.dp, tint = accent)
            Text("$prefix$state$number · " + task.current.ifEmpty { task.objective }, Modifier.weight(1f), color = c.labelPrimary,
                style = DshType.xs13m, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (show) "⌃" else "⌄", color = c.labelSecondary, style = DshType.s14m)
        }
        if (!show) return@Column
        val scroll = key(task.ticket, task.phase) { rememberScrollState() }
        Column(Modifier.fillMaxWidth().heightIn(max = 248.dp).verticalScroll(scroll).padding(horizontal = 12.dp)
            .padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val longObjective = task.objective.length > 65 || task.objective.count { it == '\n' } > 2
            if (!longObjective) Text(task.objective, color = c.labelPrimary, style = DshType.s14m)
            Text(stringResource(R.string.pg_budget, task.revision, task.used, task.limit), color = c.labelSecondary, style = DshType.xxs12m)
            task.explanation?.let { Text(stringResource(it), color = c.labelPrimary, style = DshType.xs13m) }
            if (task.jobs.isNotEmpty()) Text(task.jobs.joinToString(" · ") { it.takeLast(8) },
                color = c.labelSecondary, style = DshType.xxs12m)
            if (task.correction.isNotBlank()) Text(stringResource(R.string.pg_change) + " · " + task.correction,
                style = DshType.xs13m, color = accent)
            @Composable fun button(label: Int, op: MissionAction, primary: Boolean = false) {
                DButton(stringResource(label), { action(op, "") },
                    variant = if (primary) BtnVariant.Primary else BtnVariant.Outline, size = BtnSize.Sm)
            }
            if (task.phase == MissionPhase.Cancelled && (task.uncertain || task.jobs.isNotEmpty()))
                button(R.string.pg_checked, MissionAction.Checked)
            if (!task.terminal) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when {
                    task.active -> {
                        button(R.string.pg_pause, MissionAction.Pause)
                        if (task.phase == MissionPhase.Running && !task.goal) button(R.string.pg_promote, MissionAction.Promote)
                        if (!task.reviewing && task.goal) button(R.string.pg_replan, MissionAction.Replan)
                    }
                    task.used >= task.limit -> button(R.string.pg_raise, MissionAction.Raise)
                    task.uncertain -> button(R.string.pg_checked, MissionAction.Checked)
                    task.phase == MissionPhase.Choice -> {
                        if (!task.goal) button(R.string.pg_execute, MissionAction.Execute, true)
                        button(if (task.goal) R.string.pg_new else R.string.pg_start, MissionAction.Goal, task.goal)
                        if (task.previous != null && task.confirmed > 0) button(R.string.pg_original, MissionAction.Original)
                    }
                    task.reviewing -> button(R.string.pg_replan, MissionAction.Replan)
                    else -> {
                        button(if (task.jobs.isEmpty()) R.string.pg_resume else R.string.pg_verify, MissionAction.Resume, true)
                        if (task.jobs.isNotEmpty()) button(R.string.pg_checked, MissionAction.Checked)
                        else button(R.string.pg_replan, MissionAction.Replan)
                    }
                }
                if (!task.active && !task.uncertain && task.used < task.limit && task.jobs.isEmpty())
                    DButton(stringResource(R.string.pg_adjust), adjust, variant = BtnVariant.Ghost, size = BtnSize.Sm)
                button(if (task.phase == MissionPhase.Choice) R.string.pg_cancel else R.string.pg_stop, MissionAction.Cancel)
            }
            @Composable fun heading(label: Int) = Text(stringResource(label), color = c.labelSecondary, style = DshType.xxs12m)
            if (longObjective)
                Text(task.objective, color = c.labelPrimary, style = DshType.xs13m)
            if (task.plan.steps.isNotEmpty()) heading(R.string.pg_steps)
            task.plan.steps.forEachIndexed { i, step ->
                val changed = task.previous?.steps?.none { it.text == step.text } == true
                Text((if (step.proof.isEmpty()) "${i + 1}. " else "✓ ") + step.text,
                    color = if (changed) accent else c.labelPrimary, style = DshType.xs13m)
            }
            heading(R.string.pg_checks)
            task.plan.checks.forEachIndexed { i, check ->
                val changed = task.previous?.checks?.none { it.text == check.text } == true
                Text(check.text, style = DshType.xs13m, color = if (changed) accent else c.labelPrimary)
                val proof = if (check.proof == "user") stringResource(R.string.pg_user) else check.proof
                Text(when {
                    proof.isNotEmpty() -> stringResource(R.string.pg_pass) + " · " + proof
                    check.failed -> listOf(stringResource(R.string.pg_fail), check.failureRef).filter { it.isNotEmpty() }.joinToString(" · ")
                    else -> stringResource(R.string.pg_unknown)
                }, style = DshType.xxs12m, color = if (proof.isEmpty()) c.labelSecondary else c.success)
                if (proof.isEmpty() && !task.reviewing && !task.active && !task.terminal && !task.uncertain && task.jobs.isEmpty())
                    DButton(stringResource(R.string.pg_confirm), { action(MissionAction.Confirm, i.toString()) },
                        variant = BtnVariant.Ghost, size = BtnSize.Sm)
            }
            if (task.plan.limits.isNotEmpty()) {
                heading(R.string.pg_limits)
                task.plan.limits.forEach { Text(it, color = c.labelSecondary, style = DshType.xs13m) }
            }
        }
    }
}
