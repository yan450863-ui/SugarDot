package io.github.jackwener.dsh.core.session

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TurnCommandResultTest {
    @Test fun recordedExitIsIndependentOfDisplayedOutput() {
        val successful = result(verification = """{"exitCode":0}""")
        val crashed = result(verification = """{"exitCode":2}""")
        val oldRecord = result(verification = null)
        assertEquals(TurnCommandState.PASSED, successful.state)
        assertEquals(0, successful.exitCode)
        assertEquals(TurnCommandState.FAILED, crashed.state)
        assertEquals(2, crashed.exitCode)
        assertEquals(TurnCommandState.UNKNOWN, oldRecord.state)
        assertNull(oldRecord.exitCode)
    }

    @Test fun lifecycleAndDenialTakePrecedenceOverReportedExit() {
        assertEquals(TurnCommandState.BLOCKED, result(ToolState.Stopped, """{"denied":true,"exitCode":0}""").state)
        assertEquals(TurnCommandState.BLOCKED, result(ToolState.Rejected, null).state)
        assertEquals(TurnCommandState.STOPPED, result(ToolState.Error, """{"aborted":true,"timedOut":true}""").state)
        assertEquals(TurnCommandState.STOPPED, result(verification = """{"stopped":true}""").state)
        assertEquals(TurnCommandState.TIMED_OUT, result(ToolState.Error, """{"timedOut":true,"signal":"SIGTERM"}""").state)
        assertEquals(TurnCommandState.FAILED, result(ToolState.Running, """{"signal":"SIGTERM","exitCode":0}""").state)
        assertEquals(TurnCommandState.RUNNING, result(ToolState.Running, """{"kind":"background","exitCode":0}""").state)
        assertEquals(TurnCommandState.BACKGROUND, result(verification = """{"kind":"promoted","exitCode":0}""").state)
    }

    @Test fun selectsShellToolResultsInOrderWithTheirActualCommandAndOutput() {
        val bash = tool("bash-key", "bash", """{"command":"echo one","cmd":"unused"}""", result = "one", error = "ignored")
        val shell = tool("shell-key", "shell_exec", """{"cmd":"echo two"}""", result = "  ", error = "diagnostic")
        val opaque = tool("legacy-key", "bash", "raw argument", result = null)
        val turn = Turn("turn", 1, null, listOf(bash, tool("other", "read_file", "{}"), shell, opaque), 0, 1,
            TurnStatus.Completed, null, Usage())

        val commands = turn.commandResults()
        assertEquals(listOf("bash-key", "shell-key", "legacy-key"), commands.map { it.id })
        assertEquals(listOf("echo one", "echo two", "raw argument"), commands.map { it.command })
        assertEquals(listOf("one", "diagnostic", ""), commands.map { it.output })
    }

    @Test fun readsWorkingDirectoryFromToolMetadataInsteadOfRequestedArguments() {
        val command = tool("command", "bash", """{"command":"pwd","cwd":"/requested"}""",
            meta = Json.parseToJsonElement("""{"cwd":"/project with spaces","verification":{"exitCode":0}}""") as JsonObject)
        assertEquals("/project with spaces", TurnCommandResult.from(command).workingDirectory)
        assertNull(TurnCommandResult.from(command.copy(meta = null)).workingDirectory)
    }

    @Test fun missingBlankAndNonStringWorkingDirectoriesStayUnknown() {
        val command = tool("command", "shell_exec", """{"cmd":"pwd","cwd":"/requested"}""")
        for (metadata in listOf("""{"verification":{"exitCode":0}}""", """{"cwd":""}""", """{"cwd":"  "}""",
            """{"cwd":123}""", """{"cwd":true}""", """{"cwd":null}""", """{"cwd":{}}""", """{"cwd":[]}""")) {
            assertNull(metadata, TurnCommandResult.from(command.copy(meta = Json.parseToJsonElement(metadata))).workingDirectory)
        }
    }

    private fun result(state: ToolState = ToolState.Done, verification: String?): TurnCommandResult =
        TurnCommandResult.from(tool("command", "bash", "{}", result = "exit 0", state = state,
            meta = verification?.let { Json.parseToJsonElement("""{"verification":$it}""") as JsonObject }))

    private fun tool(
        key: String, name: String, rawArguments: String, result: String? = null, error: String? = null,
        state: ToolState = ToolState.Done, meta: JsonObject? = null,
    ): Block.Tool = Block.Tool(
        key, "call-$key", name, rawArguments,
        if (rawArguments.startsWith('{')) Json.parseToJsonElement(rawArguments) as JsonObject else null,
        state, result, error, meta, 0, 1,
    )
}
