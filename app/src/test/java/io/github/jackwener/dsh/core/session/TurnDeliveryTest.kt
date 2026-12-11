package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
import org.junit.Test

class TurnDeliveryTest {
    @Test fun emptyAndAllPassedCommandLogsAreDifferent() {
        val passed = command("done", TurnCommandState.PASSED)
        assertEquals(TurnDeliveryState.COMMANDS_SUCCEEDED, turnDeliveryState(listOf(passed, passed.copy(id = "another"))))
        assertEquals(TurnDeliveryState.EMPTY_COMMAND_LOG, turnDeliveryState(emptyList()))
    }

    @Test fun unfinishedAndUnknownCommandsMakeTheLogIncompleteEvenAlongsidePassedCommands() {
        val passed = command("done", TurnCommandState.PASSED)
        for (state in listOf(TurnCommandState.RUNNING, TurnCommandState.BACKGROUND, TurnCommandState.UNKNOWN)) {
            val incomplete = command(state.name, state)
            assertEquals(state.name, TurnDeliveryState.INCOMPLETE_COMMAND_LOG, turnDeliveryState(listOf(incomplete)))
            assertEquals(state.name, TurnDeliveryState.INCOMPLETE_COMMAND_LOG, turnDeliveryState(listOf(passed, incomplete)))
        }
    }

    @Test fun eachAttentionStateOutranksBothPassedAndIncompleteCommands() {
        val passed = command("done", TurnCommandState.PASSED)
        val unknown = command("unknown", TurnCommandState.UNKNOWN)
        for (state in listOf(TurnCommandState.FAILED, TurnCommandState.BLOCKED, TurnCommandState.STOPPED, TurnCommandState.TIMED_OUT)) {
            assertEquals(state.name, TurnDeliveryState.NEEDS_ATTENTION, turnDeliveryState(listOf(passed, command(state.name, state), unknown)))
        }
    }

    @Test fun attentionCommandsLeadWithoutReorderingEitherGroup() {
        val input = listOf(
            command("success-a", TurnCommandState.PASSED),
            command("blocked", TurnCommandState.BLOCKED),
            command("unknown", TurnCommandState.UNKNOWN),
            command("failed", TurnCommandState.FAILED),
            command("success-b", TurnCommandState.PASSED),
            command("stopped", TurnCommandState.STOPPED),
            command("timeout", TurnCommandState.TIMED_OUT),
        )
        assertEquals(listOf("blocked", "failed", "stopped", "timeout", "success-a", "unknown", "success-b"), input.forTurnDelivery().map { it.id })
        assertEquals(emptyList<TurnCommandResult>(), emptyList<TurnCommandResult>().forTurnDelivery())
    }

    private fun command(id: String, state: TurnCommandState) = TurnCommandResult(id, id, "", state, exitCode = null)
}
