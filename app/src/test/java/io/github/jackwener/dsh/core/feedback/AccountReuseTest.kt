package io.github.jackwener.dsh.core.feedback

import io.github.jackwener.dsh.core.extensions.McpRows
import io.github.jackwener.dsh.core.extensions.McpServer
import org.junit.Assert.*
import org.junit.Test

class AccountReuseTest {
    @Test fun onlyFixedCliOperations() {
        assertEquals("\"status\"", RepositoryAccess.parseCommand("gh auth status")?.get("action").toString())
        assertEquals("\"user/app\"", RepositoryAccess.parseCommand("gh issue list --repo user/app")?.get("repo").toString())
        listOf("gh auth token", "gh issue list --repo x/..", "gh issue list --repo u/r; echo test",
            "gh auth status\n", "gh issue list --repo u/r?x", "gh issue list --repo u/r --json body",
            "gh issue list --repo https://example.org/u/r").forEach { assertNull(RepositoryAccess.parseCommand(it)) }
    }
    @Test fun expiredGrantIsNotLoadedOrRendered() {
        val server = McpServer("test", url = "https://example.org/mcp", agentsAnywhereExpiresAt = 100L,
            headerNames = listOf("Authorization"))
        assertFalse(server.grantExpired(99))
        assertTrue(server.grantExpired(100))
        assertTrue(McpRows.secretEnv(listOf(server)) { error("must not read expired grant") }.isEmpty())
        assertEquals("", McpRows.render(listOf(server), "/test"))
        assertNotEquals(server.secretName("Authorization"), server.copy(agentsAnywhereExpiresAt = null).secretName("Authorization"))
    }
}
