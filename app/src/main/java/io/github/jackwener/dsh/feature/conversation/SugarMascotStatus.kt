package io.github.jackwener.dsh.feature.conversation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.SessionActivityKind
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnStatus
import io.github.jackwener.dsh.core.session.sessionActivity
import kotlinx.coroutines.delay

internal fun runningMascotAction(live: SessionLive, latest: Turn?, modelActive: Boolean): MascotAction? {
    return when (sessionActivity(live, latest).kind) {
        SessionActivityKind.Unlock, SessionActivityKind.Takeover, SessionActivityKind.Approval, SessionActivityKind.Question -> MascotAction.NeedsAction
        SessionActivityKind.Starting -> MascotAction.Loading
        SessionActivityKind.Replying -> MascotAction.Replying
        SessionActivityKind.Thinking, SessionActivityKind.NextStep -> MascotAction.Thinking.takeIf { modelActive }
        SessionActivityKind.WaitingModel -> when {
            !modelActive -> null
            latest?.blocks.orEmpty().any { it is Block.Reasoning || it is Block.Tool || it is Block.Text } -> MascotAction.Thinking
            else -> MascotAction.Loading
        }
        SessionActivityKind.Idle, SessionActivityKind.Offline, SessionActivityKind.Tool -> null
    }
}

/** Play on the live transition. Opening an already finished chat leaves its history still. */
@Composable
internal fun rememberMascotOutcome(live: SessionLive, latest: Turn?): MascotAction? {
    val finished = latest?.endTime?.let { latest.key to it }
    var lastFinished by remember(live.sessionId) { mutableStateOf(finished) }
    var observedRun by remember(live.sessionId) { mutableStateOf(false) }
    var action by remember(live.sessionId) { mutableStateOf<MascotAction?>(null) }
    LaunchedEffect(live.sessionId, live.running, finished, latest?.status) {
        if (live.running) {
            observedRun = true
            return@LaunchedEffect
        }
        if (latest == null || finished == null || finished == lastFinished) return@LaunchedEffect
        lastFinished = finished
        if (!observedRun) return@LaunchedEffect
        observedRun = false
        action = when {
            latest.status == TurnStatus.Failed || latest.error != null -> MascotAction.Failed
            latest.status == TurnStatus.Completed && latest.endReason?.continuable != true -> MascotAction.Completed
            else -> null
        }
        if (action != null) {
            try {
                delay(1_150L)
            } finally {
                action = null
            }
        }
    }
    return action?.takeUnless { live.running }
}
