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

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun PlanCardHost(vm: ConversationController, task: Mission, settling: Boolean) {
    val context = LocalContext.current
    var busy by remember(task.session, task.ticket) { mutableStateOf(false) }
    var editing by rememberSaveable(task.session, task.ticket) { mutableStateOf(false) }
    var draft by rememberSaveable(task.session, task.ticket) { mutableStateOf("") }
    var cancelling by remember(task.ticket) { mutableStateOf(false) }
    fun submit(action: MissionAction, value: String = "") {
        if (busy || !task.awaitingPlan || vm.id != task.session) return
        busy = true
        vm.taskAction(task.session, task, action, raw = value, value = value) { accepted ->
            busy = false
            if (accepted) editing = false
            else android.widget.Toast.makeText(context, R.string.pg_stale, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    PlanReplyCard(task, busy, settling, { editing = true }) { op ->
        if (op == MissionAction.Cancel && task.confirmed > 0) cancelling = true else submit(op)
    }
    if (cancelling && task.awaitingPlan) CancelMissionDialog(task.cancelLabel, { cancelling = false }) {
        cancelling = false
        submit(MissionAction.Cancel)
    }
    if (editing && task.awaitingPlan) AlertDialog(onDismissRequest = { editing = false },
        title = { Text(stringResource(if (task.issue == "input") R.string.p_add_info else R.string.pg_adjust)) },
        text = { OutlinedTextField(value = draft, onValueChange = { draft = it }, minLines = 3, maxLines = 6,
            placeholder = { Text(stringResource(R.string.pg_adjust_hint)) }) },
        confirmButton = { TextButton(enabled = !busy && !settling && draft.isNotBlank(),
            onClick = { submit(MissionAction.Revise, draft.trim()) }) { Text(stringResource(R.string.p_confirm)) } },
        dismissButton = { TextButton(onClick = { editing = false }) { Text(stringResource(R.string.p_keep)) } })
}

@Composable
internal fun PlanReplyCard(task: Mission, busy: Boolean, settling: Boolean, adjust: () -> Unit,
                           action: (MissionAction) -> Unit) {
    val c = Dsh.colors
    var open by rememberSaveable(task.session, task.id, task.revision, task.awaitingPlan) { mutableStateOf(false) }
    val shape = RoundedCornerShape(20.dp)
    val ready = task.phase == MissionPhase.Choice
    val enabled = !busy && !settling
    val change = task.canDiscard
    val expandable = task.plan.steps.isNotEmpty() || task.plan.checks.isNotEmpty() || task.plan.limits.isNotEmpty()
    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp).clip(shape)
        .background(if (task.awaitingPlan) c.bgBase else c.bgModule)
        .border(1.dp, c.borderL1, shape).padding(horizontal = 15.dp).padding(top = 13.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            DIcon(R.drawable.dsw_checklist_outline, size = 17.dp, tint = c.labelSecondary)
            Text(stringResource(R.string.p_card), style = DshType.xs13m, color = c.labelSecondary)
            Text(stringResource(R.string.p_rev, task.revision), Modifier.weight(1f), color = c.labelSecondary, style = DshType.xxs12)
            Text(stringResource(if (ready) R.string.p_waiting else task.phase.label),
                Modifier.clip(CircleShape).background(c.link.copy(alpha = .08f)).padding(horizontal = 10.dp, vertical = 3.dp),
                style = DshType.xxs12m, color = c.link)
        }
        Text(task.objective, color = c.labelPrimary, style = DshType.body.copy(fontWeight = FontWeight.SemiBold),
            maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
        if (task.awaitingPlan) {
            val reason = task.explanation
            val summary = when {
                reason != null -> stringResource(reason)
                task.correction.isNotBlank() -> task.correction
                else -> task.plan.steps.take(2).joinToString(" · ") { it.text }
            }
            if (summary.isNotBlank() && summary != task.objective && (!open || reason != null || task.correction.isNotBlank()))
                Text(summary, style = DshType.s14, color = c.labelSecondary,
                    maxLines = if (open || reason != null) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
        }
        if (open) MissionSteps(task, summary = false, proposal = true)
        if (task.awaitingPlan) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(9.dp),
                verticalAlignment = Alignment.CenterVertically) {
                when {
                    task.uncertain || task.jobs.isNotEmpty() -> {
                        if (!task.uncertain && ready && task.used < task.limit)
                            CardButton(R.string.pg_verify, R.drawable.dsw_refresh_outline, true, enabled) {
                                action(if (task.goal) MissionAction.Goal else MissionAction.Execute)
                            }
                        CardButton(R.string.pg_checked, null, false, enabled) { action(MissionAction.Checked) }
                    }
                    task.used >= task.limit -> CardButton(R.string.pg_raise, null, true, enabled) { action(MissionAction.Raise) }
                    ready -> {
                        if (!task.goal) CardButton(R.string.pg_execute, R.drawable.dsw_play_outline, true, enabled) { action(MissionAction.Execute) }
                        CardButton(if (task.goal) R.string.p_merge else R.string.pg_start, R.drawable.dsw_goal_outline, task.goal, enabled) {
                            action(MissionAction.Goal)
                        }
                    }
                    task.issue == "input" -> CardButton(R.string.p_add_info, R.drawable.dsw_edit_outline, true, enabled, adjust)
                    else -> CardButton(R.string.p_retry, R.drawable.dsw_refresh_outline, true, enabled) { action(MissionAction.Replan) }
                }
            }
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            if (task.awaitingPlan && task.canReplan && task.issue != "input")
                CardLink(R.string.pg_adjust, enabled, adjust)
            if (expandable) CardLink(if (open) R.string.p_hide_steps else R.string.p_show_steps, true) { open = !open }
            if (change) CardLink(R.string.p_undo, enabled) { action(MissionAction.DiscardRevision) }
            if (task.awaitingPlan) CardLink(task.cancelLabel, !busy) { action(MissionAction.Cancel) }
        }
    }
}

@Composable
private fun RowScope.CardButton(label: Int, icon: Int?, primary: Boolean, enabled: Boolean, click: () -> Unit) {
    val c = Dsh.colors
    val color = if (primary) c.labelOnPrimary else c.link
    val base = if (primary) c.brandPrimary else c.link.copy(alpha = .1f)
    Row(Modifier.weight(1f).heightIn(min = 46.dp).clip(Radius.md)
        .background(if (enabled) base else base.copy(alpha = base.alpha * .54f))
        .pressable(click, Radius.md, enabled).padding(horizontal = 5.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) DIcon(icon, size = 16.dp, tint = color)
        Text(stringResource(label), color = color, style = DshType.s14m)
    }
}

@Composable
private fun CardLink(label: Int, enabled: Boolean, click: () -> Unit) {
    Box(Modifier.heightIn(min = 42.dp).pressable(click, Radius.md, enabled).padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center) {
        Text(stringResource(label), color = Dsh.colors.labelSecondary, style = DshType.xs13m)
    }
}
