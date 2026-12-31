package io.github.jackwener.dsh.core.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAgentShellTest {
    private fun message(output: String) = startupFailure(ShellResult(1, output, "ADB")).message!!

    @Test fun providerFailureTakesPriorityOverRuntimeWarnings() {
        val failure = message("runtime warning\nLocalShell: provider attach: denied\ntrace")
        assertEquals("Wireless ADB app_process exited (1): LocalShell: provider attach: denied", failure)
    }

    @Test fun processFailureKeepsOnlyTheFirstBoundedLine() {
        assertTrue(message("bad class\ntrace").endsWith(": bad class"))
        assertEquals("a".repeat(260), message("a".repeat(300)).substringAfter(": "))
    }

    @Test fun silentExitPreservesExitCodeAndStage() {
        assertTrue(message("").endsWith("(1) before Binder attachment"))
    }
}
