package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.ScreenRoute
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.remote.DesktopMessage
import io.github.jackwener.dsh.core.remote.DesktopReply
import io.github.jackwener.dsh.core.session.SessionActivity
import io.github.jackwener.dsh.core.session.SessionActivityKind
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.sessionActivity

// A first history snapshot may end with an old reply. Only subsequent growth counts.
internal fun DesktopReply.hasReplyDelta(previous: DesktopReply?): Boolean {
    if (!running || previous == null || this === previous) return false
    val last = messages.lastOrNull() ?: return false
    val before = previous.messages.lastOrNull()
    return last.role == "assistant" && last.tool == null && last.phase != "reasoning_summary" &&
        last.text.isNotBlank() && (before == null || last.seq > before.seq ||
            last.seq == before.seq && last.text.length > before.text.length)
}

@Composable
internal fun DesktopActivityHint(page: DesktopReply, replyGrew: Boolean) {
    val last = page.messages.lastOrNull()?.takeIf {
        it.turnId == null || page.liveTurn == null || it.turnId == page.liveTurn
    }
    val tool = page.activeTools.lastOrNull { it.status == "running" }
        ?: last?.tool?.takeIf { it.status == "running" }
    if (tool != null) {
        val turn = remember(tool) {
            val message = DesktopMessage(0, "assistant", "", tool = tool)
            DesktopReplyRow(message, listOf(message)).displayTurn(true, emptyList())
        }
        ComposerActivityHint(remember { SessionLive("", running = true, hostId = "desktop") }, turn)
        return
    }
    val kind = when {
        last?.phase == "reasoning_summary" -> SessionActivityKind.Thinking
        replyGrew && last != null -> SessionActivityKind.Replying
        else -> SessionActivityKind.WaitingModel
    }
    ActivityHint(SessionActivity(kind))
}

@Composable
internal fun ComposerActivityHint(live: SessionLive, turn: Turn?, engineState: EngineState? = null, screenRoute: ScreenRoute? = null) {
    val activity = sessionActivity(live, turn)
    ActivityHint(activity, live.hostId == null && engineState == EngineState.Starting, screenRoute)
}

@Composable
private fun ActivityHint(activity: SessionActivity, startingEngine: Boolean = false, screenRoute: ScreenRoute? = null) {
    val kind = activity.kind
    val action = when (kind) {
        SessionActivityKind.Tool -> activity.tool?.sugarActivity() ?: SugarActivity.Tool
        SessionActivityKind.Unlock, SessionActivityKind.Offline -> SugarActivity.Attention
        else -> SugarActivity.Thinking
    }
    val tone = action.processKind.tone()
    val glyph = if (kind == SessionActivityKind.Replying) R.drawable.dsw_send_outline else action.glyph
    val label = when {
        kind == SessionActivityKind.Replying -> stringResource(R.string.run_replying)
        kind == SessionActivityKind.Starting && startingEngine -> stringResource(R.string.starting_engine)
        action == SugarActivity.Command && Locale.current.language == "zh" -> "正在执行命令"
        else -> stringResource(sessionActivityLabel(activity))
    }
    val text = when {
        kind != SessionActivityKind.Tool && kind != SessionActivityKind.Thinking -> label
        screenRoute == ScreenRoute.Agent -> stringResource(R.string.run_agent_screen, label)
        screenRoute == ScreenRoute.Main -> stringResource(R.string.run_main_screen, label)
        else -> label
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(28.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ProcessGlyph(glyph, tone)
        Text(text, style = DshType.xs13m, color = tone, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
