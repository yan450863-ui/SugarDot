package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.*

internal val MissionPhase.label get() = when (this) {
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

internal val Mission.explanation get() = when (issue) {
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
    if (!task.showControls) return
    val c = Dsh.colors
    var menu by remember(task.ticket, task.phase) { mutableStateOf(false) }
    var stopping by remember(task.ticket, task.phase) { mutableStateOf(false) }
    val max = (LocalConfiguration.current.screenHeightDp * .3f).dp.coerceIn(96.dp, 270.dp)
    val cancel = task.cancelLabel
    val label = when {
        task.phase == MissionPhase.Planning -> R.string.pg_planning
        task.phase == MissionPhase.Paused -> R.string.p_hold
        task.phase == MissionPhase.Choice -> R.string.pg_choice
        task.phase == MissionPhase.Running -> null
        else -> task.phase.label
    }
    val toggle = stringResource(if (show) R.string.p_hide_steps else R.string.p_show_steps)
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.link.copy(alpha = .066f))) {
        // The dock is laid out against the bottom inset. Inserting before the bar grows upwards.
        if (show) key(task.id, task.revision) {
            Column(Modifier.fillMaxWidth().heightIn(max = max).verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(task.objective, color = c.labelPrimary, style = DshType.s14m)
                MissionSteps(task, summary = false)
                MissionRecovery(task, adjust, action)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 46.dp).pressable({ expand(!show) }, Radius.md)
                .semantics { stateDescription = toggle }.padding(start = 8.dp, end = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                DIcon(if (task.goal) R.drawable.dsw_goal_outline else R.drawable.dsw_plan_outline, size = 17.dp, tint = c.link)
                Text(label?.let { stringResource(it) } ?: task.nextItem?.text ?: task.objective,
                    Modifier.weight(1f, fill = false), style = DshType.s14m, color = c.labelPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (task.meter.isNotEmpty() && !task.reviewing)
                    Text(task.progressText, color = c.labelSecondary, style = DshType.xxs12m, maxLines = 1)
                DIcon(if (show) R.drawable.dsw_chevron_down_outline else R.drawable.dsw_chevron_up_outline,
                    size = 13.dp, tint = c.labelSecondary)
            }
            when {
                task.terminal -> Unit
                task.active -> MiniControl(R.string.pg_pause, R.drawable.dsw_pause_outline) { action(MissionAction.Pause, "") }
                task.awaitingPlan || task.uncertain || task.used >= task.limit ->
                    MiniControl(if (show) R.string.pg_collapse else R.string.pg_expand) { expand(!show) }
                else -> MiniControl(if (task.jobs.isNotEmpty()) R.string.p_unknown_job else R.string.p_resume,
                    R.drawable.dsw_play_outline) { action(MissionAction.Resume, "") }
            }
            if (!task.terminal) Box {
                val more = stringResource(R.string.p_more)
                Box(Modifier.size(44.dp).pressable({ menu = true }, Radius.md)
                    .semantics { contentDescription = more }, contentAlignment = Alignment.Center) {
                    DIcon(R.drawable.dsw_ellipsis_outline, size = 20.dp, tint = c.labelPrimary)
                }
                if (menu) Popup(popupPositionProvider = AboveGoalBar, onDismissRequest = { menu = false },
                    properties = PopupProperties(focusable = true)) {
                    Column(Modifier.widthIn(min = 156.dp, max = 228.dp).width(IntrinsicSize.Max)
                        .shadow(8.dp, Radius.lg).background(c.bgBase, Radius.lg).padding(5.dp)) {
                        if (task.canReplan) MenuAction(R.string.pg_replan, R.drawable.dsw_refresh_outline) {
                            menu = false
                            action(MissionAction.Replan, "")
                        }
                        MenuAction(cancel, R.drawable.dsw_stop_fill, danger = true) {
                            menu = false
                            if (task.confirmed > 0) stopping = true else action(MissionAction.Cancel, "")
                        }
                    }
                }
            }
        }
    }
    if (stopping) CancelMissionDialog(cancel, { stopping = false }) {
        stopping = false
        action(MissionAction.Cancel, "")
    }
}

internal object AboveGoalBar : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                                   popupContentSize: IntSize): IntOffset {
        val x = if (layoutDirection == LayoutDirection.Rtl) anchorBounds.left else anchorBounds.right - popupContentSize.width
        return IntOffset(x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            (anchorBounds.top - popupContentSize.height - anchorBounds.height / 8).coerceAtLeast(0))
    }
}

@Composable
private fun MenuAction(text: Int, icon: Int, danger: Boolean = false, click: () -> Unit) {
    val color = if (danger) Dsh.colors.error else Dsh.colors.labelPrimary
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).pressable(click, Radius.md).padding(horizontal = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(icon, size = 17.dp, tint = color)
        Text(stringResource(text), color = color, style = DshType.s14m)
    }
}

@Composable
private fun MiniControl(label: Int, icon: Int? = null, click: () -> Unit) {
    Row(Modifier.heightIn(min = 44.dp).pressable(click, Radius.md).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (icon != null) DIcon(icon, size = 15.dp, tint = Dsh.colors.link)
        Text(stringResource(label), color = Dsh.colors.link, style = DshType.xs13m)
    }
}

@Composable
internal fun CancelMissionDialog(label: Int, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(label)) }, text = { Text(stringResource(R.string.p_cancel_note)) },
        confirmButton = { TextButton(onClick = confirm) { Text(stringResource(label), color = Dsh.colors.error) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.p_keep)) } })
}

@Composable
internal fun MissionRecovery(task: Mission, adjust: () -> Unit, action: (MissionAction, String) -> Unit) {
    if (task.active) return
    @Composable fun option(label: Int, op: MissionAction) = MiniControl(label) { action(op, "") }
    if (task.uncertain || task.jobs.isNotEmpty()) option(R.string.pg_checked, MissionAction.Checked)
    if (task.terminal) return
    if (task.used >= task.limit) option(R.string.pg_raise, MissionAction.Raise)
    if (!task.uncertain && task.used < task.limit && task.awaitingPlan) {
        if (task.phase == MissionPhase.Choice) {
            if (!task.goal) option(R.string.pg_execute, MissionAction.Execute)
            option(if (task.goal) R.string.pg_new else R.string.pg_start, MissionAction.Goal)
        }
        if (task.canReplan) option(R.string.pg_replan, MissionAction.Replan)
        MiniControl(R.string.pg_adjust, click = adjust)
    }
    if (task.canDiscard) option(R.string.p_undo, MissionAction.DiscardRevision)
    if (!task.reviewing && !task.uncertain && task.used < task.limit && task.jobs.isEmpty())
        MiniControl(R.string.pg_adjust, click = adjust)
}
