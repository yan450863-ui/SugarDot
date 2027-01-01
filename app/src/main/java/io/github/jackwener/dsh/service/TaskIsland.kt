package io.github.jackwener.dsh.service

import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.ScreenRoute
import io.github.jackwener.dsh.core.session.Mission
import io.github.jackwener.dsh.core.session.MissionPhase
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.b

/** Never show tool arguments, app names or question text over another app. */
internal fun CapsuleStatus?.islandLabel(replying: Boolean = false): Int = when (this) {
    null -> R.string.float_idle
    is CapsuleStatus.Working -> when {
        route == ScreenRoute.Main || route == ScreenRoute.Agent -> R.string.float_control
        step != null -> R.string.float_execute
        replying -> R.string.float_reply
        else -> R.string.float_think
    }
    is CapsuleStatus.NeedsYou -> when (need) {
        CapsuleStatus.Need.Approval -> R.string.float_approval
        CapsuleStatus.Need.Permission -> R.string.float_access
        CapsuleStatus.Need.Takeover -> R.string.float_takeover
        CapsuleStatus.Need.Question -> R.string.float_question
    }
    is CapsuleStatus.Ended -> when (end) {
        CapsuleStatus.End.Done -> R.string.float_done
        CapsuleStatus.End.Stopped -> R.string.float_stop
        CapsuleStatus.End.Failed -> R.string.float_fail
    }
}

internal val SessionLive.wasPaused: Boolean get() = !running && events.lastOrNull {
    it.type in setOf("app/stopped", "turn/start", "turn/end", "app/error")
}?.let { it.type == "app/stopped" && it.data.b("paused") == true } == true

internal enum class FloatAction { Pause, Resume }

internal fun SessionLive.floatAction(mission: Mission?): FloatAction? = when {
    hostId != null -> null
    running -> FloatAction.Pause
    mission != null && !mission.terminal -> if (mission.phase == MissionPhase.Paused && !mission.reviewing &&
        !mission.uncertain && mission.used < mission.limit) FloatAction.Resume else null
    wasPaused -> FloatAction.Resume
    else -> null
}

internal fun SessionLive.floatLabel(route: ScreenRoute): Int {
    if (wasPaused) return R.string.sidebar_paused
    val status = AgentStatus.of(this, route)
    if (status is CapsuleStatus.Ended && System.currentTimeMillis() - events.last().time >= AgentStatus.ENDED_MS)
        return R.string.float_idle
    return status.islandLabel(assistantPreview?.let { !it.thinking && it.text.isNotBlank() } == true)
}

internal enum class FloatingEntry { Ball, Island }

internal fun floatingEntry(visible: Boolean, expanded: Boolean, island: Boolean, label: Int): FloatingEntry? = when {
    !visible || expanded -> null
    !island -> FloatingEntry.Ball
    label == R.string.float_idle -> null
    else -> FloatingEntry.Island
}
