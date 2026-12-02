package io.github.jackwener.dsh.core.session

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal enum class TurnCommandState { PASSED, FAILED, BLOCKED, STOPPED, TIMED_OUT, RUNNING, BACKGROUND, UNKNOWN }

/** One recorded command. PASSED describes its exit status, not the outcome of the task. */
internal data class TurnCommandResult(
    val id: String,
    val command: String,
    val output: String,
    val state: TurnCommandState,
    val exitCode: Int?,
    val workingDirectory: String? = null,
) {
    companion object {
        fun from(tool: Block.Tool): TurnCommandResult {
            val meta = tool.meta as? JsonObject
            val verification = meta?.o("verification")
            val exitCode = verification?.s("exitCode")?.toIntOrNull()
            val workingDirectory = (meta?.get("cwd") as? JsonPrimitive)
                ?.takeIf { it.isString && it.content.isNotBlank() }?.content
            val state = when {
                tool.state == ToolState.Rejected || verification?.b("denied") == true -> TurnCommandState.BLOCKED
                tool.state == ToolState.Stopped || verification?.b("aborted") == true ||
                    verification?.b("stopped") == true -> TurnCommandState.STOPPED
                verification?.b("timedOut") == true -> TurnCommandState.TIMED_OUT
                tool.state == ToolState.Error || !verification?.s("signal").isNullOrBlank() -> TurnCommandState.FAILED
                tool.state == ToolState.Running -> TurnCommandState.RUNNING
                verification?.s("kind") in setOf("background", "promoted") -> TurnCommandState.BACKGROUND
                exitCode == 0 -> TurnCommandState.PASSED
                exitCode != null -> TurnCommandState.FAILED
                else -> TurnCommandState.UNKNOWN
            }
            return TurnCommandResult(
                id = tool.key,
                command = tool.args?.s("command") ?: tool.args?.s("cmd") ?: tool.arguments,
                output = tool.result?.takeIf { it.isNotBlank() } ?: tool.error.orEmpty(),
                state = state,
                exitCode = exitCode,
                workingDirectory = workingDirectory,
            )
        }
    }
}

internal fun Turn.commandResults(): List<TurnCommandResult> = blocks.asSequence()
    .filterIsInstance<Block.Tool>()
    .filter { it.name == "bash" || it.name == "shell_exec" }
    .map { TurnCommandResult.from(it) }
    .toList()
