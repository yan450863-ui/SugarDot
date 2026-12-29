package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*

internal val Mission.awaitingPlan get() = reviewing && !active && !terminal
internal val Mission.showControls get() = !terminal || (phase == MissionPhase.Cancelled && (uncertain || jobs.isNotEmpty()))
internal val Mission.canReplan get() = !terminal && !(active && reviewing) && !uncertain && used < limit
internal val Mission.canDiscard get() = awaitingPlan && previous != null && confirmed > 0
internal val Mission.cancelLabel get() = when {
    confirmed == 0 -> R.string.p_cancel_plan
    goal -> R.string.p_cancel_goal
    else -> R.string.p_cancel_run
}
internal val Mission.meter get() = plan.steps.ifEmpty { plan.checks }
internal val Mission.nextItem get() = meter.firstOrNull { it.proof.isBlank() || it.failed }
internal val Mission.verified get() = meter.count { !it.failed && it.proof.isNotBlank() }
internal val Mission.progressText get() = "$verified/${meter.size}"

// Keep old proposals usable when older journals do not contain a reply number.
internal fun Mission.replyAnchor(conv: Conversation): String? {
    if (!awaitingPlan && (proposalTurn == null || reviewing || phase == MissionPhase.Cancelled)) return null
    val row = proposalTurn?.let { id -> conv.turns.lastOrNull { it.number == id } }
        ?: if (awaitingPlan) conv.turns.lastOrNull() else null
    return row?.takeIf { it.status != TurnStatus.Running && it.status != TurnStatus.Steered }?.key
}

@Composable
private fun MissionStatus(task: Mission): String = when {
    task.explanation != null -> stringResource(checkNotNull(task.explanation))
    task.phase == MissionPhase.Planning -> stringResource(R.string.p_preparing)
    task.phase == MissionPhase.Paused -> stringResource(R.string.p_paused_reason)
    task.phase == MissionPhase.Choice -> stringResource(R.string.p_wait_reason)
    task.active && task.current.isNotBlank() -> stringResource(R.string.p_live, task.current)
    task.active -> task.nextItem?.text ?: stringResource(R.string.p_checking)
    else -> stringResource(task.phase.label)
}

@Composable
internal fun MissionDrawerSection(task: Mission) {
    val c = Dsh.colors
    var show by rememberSaveable(task.session, task.id) { mutableStateOf(false) }
    val toggle = stringResource(if (show) R.string.pg_collapse else R.string.pg_expand)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).pressable({ show = !show }, Radius.md)
        .semantics { stateDescription = toggle }.padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(R.drawable.dsw_goal_outline, size = 17.dp, tint = c.link)
        Text(stringResource(R.string.p_overview), Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary)
        Text(if (task.active && !task.reviewing && task.meter.isNotEmpty()) task.progressText
            else stringResource(task.phase.label), style = DshType.xxs12, color = c.labelSecondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 95.dp))
        DIcon(if (show) R.drawable.dsw_chevron_up_outline else R.drawable.dsw_chevron_down_outline,
            size = 15.dp, tint = c.labelSecondary)
    }
    if (show) Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.fillMaxWidth().background(c.link.copy(alpha = .065f), Radius.md).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(if (task.goal) R.string.p_current_goal else R.string.p_current_task),
                style = DshType.xxs12m, color = c.link)
            Text(task.objective, style = DshType.s14m, color = c.labelPrimary)
            if (task.correction.isNotBlank()) Text(task.correction, style = DshType.xs13, color = c.labelSecondary)
        }
        Text(stringResource(R.string.p_now), style = DshType.xxs12m, color = c.labelSecondary)
        Text(MissionStatus(task), style = DshType.s14, color = c.labelPrimary)
        MissionSteps(task, summary = true)
    }
}

@Composable
internal fun MissionSteps(task: Mission, summary: Boolean, proposal: Boolean = false) {
    val c = Dsh.colors
    if (!summary && !proposal) Text(MissionStatus(task), style = DshType.xs13, color = c.labelSecondary)
    if (task.canDiscard && !proposal) Text(stringResource(R.string.p_replan_paused),
        style = DshType.xs13, color = c.labelSecondary)
    @Composable fun section(label: Int, items: List<Milestone>) {
        if (items.isEmpty()) return
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(label), Modifier.weight(1f), color = c.labelSecondary, style = DshType.xxs12m)
            if (!task.reviewing && items === task.meter)
                Text(stringResource(R.string.p_done_steps, task.verified, items.size), color = c.labelSecondary, style = DshType.xxs12)
        }
        items.forEachIndexed { index, item ->
            val failed = item.failed
            val proven = !failed && item.proof.isNotBlank()
            val current = !task.reviewing && item === task.nextItem && task.active
            val color = when {
                failed -> c.error
                proven -> c.success
                current -> c.link
                else -> c.labelSecondary
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Box(Modifier.size(21.dp).background(color.copy(alpha = .095f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    if (proven || failed) DIcon(if (proven) R.drawable.dsw_check_outline else R.drawable.dsw_warning_outline,
                        size = 14.dp, tint = color)
                    else Text((index + 1).toString(), color = color, style = DshType.xxs12m)
                }
                Column(Modifier.weight(1f)) {
                    Text(item.text, color = if (current) c.link else c.labelPrimary, style = DshType.xs13m)
                    val note = when {
                        failed -> listOf(stringResource(R.string.pg_fail), item.failureRef).filter { it.isNotBlank() }.joinToString(" · ")
                        item.proof == "user" -> stringResource(R.string.pg_user)
                        proven -> stringResource(R.string.pg_pass) + " · " + item.proof
                        !task.reviewing && label == R.string.pg_checks -> stringResource(R.string.pg_unknown)
                        else -> null
                    }
                    if (note != null) Text(note, style = DshType.xxs12, color = color)
                }
            }
        }
    }
    section(R.string.pg_steps, task.plan.steps)
    section(R.string.pg_checks, task.plan.checks)
    if (task.plan.limits.isNotEmpty()) {
        Text(stringResource(R.string.pg_limits), style = DshType.xxs12m, color = c.labelSecondary)
        task.plan.limits.forEach { Text(it, style = DshType.xs13, color = c.labelPrimary) }
    }
    if (!proposal) {
        if (task.jobs.isNotEmpty()) Text(task.jobs.joinToString(" · "), color = c.labelSecondary, style = DshType.xxs12)
        Text(stringResource(R.string.pg_budget, task.revision, task.used, task.limit),
            style = DshType.xxs12, color = c.labelSecondary)
    }
}
