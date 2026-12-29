package io.github.jackwener.dsh.core.session

internal enum class SessionActivityKind {
    Idle, Starting, Offline, Unlock, Takeover, Approval, Question, Thinking, WaitingModel, Replying, Tool, NextStep,
}

internal data class SessionActivity(
    val kind: SessionActivityKind,
    val tool: Block.Tool? = null,
    val completedTools: Int = 0,
)

internal fun sessionActivity(live: SessionLive, turn: Turn? = null): SessionActivity {
    val gate = when {
        !live.running -> SessionActivityKind.Idle
        live.startingEngine -> SessionActivityKind.Starting
        live.waitingForUnlock -> SessionActivityKind.Unlock
        live.waitingForNetwork -> SessionActivityKind.Offline
        live.takeover != null -> SessionActivityKind.Takeover
        live.approval != null || live.permission != null -> SessionActivityKind.Approval
        live.question != null -> SessionActivityKind.Question
        else -> null
    }
    if (gate != null) return SessionActivity(gate)
    val blocks = turn?.takeIf { it.status == TurnStatus.Running }?.blocks.orEmpty()
    val tools = blocks.filterIsInstance<Block.Tool>()
    tools.lastOrNull { it.state == ToolState.Running }?.let { return SessionActivity(SessionActivityKind.Tool, tool = it) }
    val last = blocks.lastOrNull()
    return when {
        !live.assistantPreview?.text.isNullOrEmpty() || (last as? Block.Text)?.streaming == true ->
            SessionActivity(SessionActivityKind.Replying)
        live.assistantPreview?.thinking == true -> SessionActivity(SessionActivityKind.Thinking)
        live.assistantPreview != null -> SessionActivity(SessionActivityKind.WaitingModel)
        last is Block.Reasoning -> SessionActivity(SessionActivityKind.Thinking)
        tools.isNotEmpty() -> SessionActivity(SessionActivityKind.NextStep, completedTools = tools.count { it.state == ToolState.Done })
        else -> SessionActivity(SessionActivityKind.WaitingModel)
    }
}
