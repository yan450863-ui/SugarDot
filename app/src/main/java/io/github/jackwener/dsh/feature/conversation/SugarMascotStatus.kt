package io.github.jackwener.dsh.feature.conversation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnStatus
import kotlinx.coroutines.delay

internal fun runningMascotAction(live: SessionLive, latest: Turn?, modelActive: Boolean): MascotAction? {
    val turn = latest?.takeIf { it.status == TurnStatus.Running }
    return when {
        live.hasPendingRequest || live.waitingForUnlock -> MascotAction.NeedsAction
        live.waitingForNetwork -> null
        live.startingEngine -> MascotAction.Loading
        !live.assistantPreview?.text.isNullOrEmpty() || (turn?.blocks?.lastOrNull() as? Block.Text)?.streaming == true ->
            MascotAction.Replying
        RunPhase.of(turn) is RunPhase.Tool -> null
        modelActive && turn?.blocks.orEmpty().any { it is Block.Reasoning || it is Block.Tool || it is Block.Text } ->
            MascotAction.Thinking
        modelActive || turn == null -> MascotAction.Loading
        else -> null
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
