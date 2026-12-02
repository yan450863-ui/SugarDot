package io.github.jackwener.dsh.core.session

internal enum class TurnDeliveryState { COMMANDS_SUCCEEDED, NEEDS_ATTENTION, EMPTY_COMMAND_LOG, INCOMPLETE_COMMAND_LOG }

internal val TurnCommandState.needsAttention: Boolean
    get() = when (this) {
        TurnCommandState.FAILED, TurnCommandState.BLOCKED, TurnCommandState.STOPPED, TurnCommandState.TIMED_OUT -> true
        TurnCommandState.PASSED, TurnCommandState.RUNNING, TurnCommandState.BACKGROUND, TurnCommandState.UNKNOWN -> false
    }

internal fun turnDeliveryState(commands: List<TurnCommandResult>): TurnDeliveryState = when {
    commands.isEmpty() -> TurnDeliveryState.EMPTY_COMMAND_LOG
    commands.any { it.state.needsAttention } -> TurnDeliveryState.NEEDS_ATTENTION
    commands.all { it.state == TurnCommandState.PASSED } -> TurnDeliveryState.COMMANDS_SUCCEEDED
    else -> TurnDeliveryState.INCOMPLETE_COMMAND_LOG
}

internal fun List<TurnCommandResult>.forTurnDelivery(): List<TurnCommandResult> {
    val (attention, rest) = partition { it.state.needsAttention }
    return attention + rest
}
