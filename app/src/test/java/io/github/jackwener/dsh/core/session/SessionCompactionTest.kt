package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.engine.EngineRoute
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.ProviderHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionCompactionTest {
    private val provider = ProviderConfig("summary", "custom", "Summary", "http://192.168.1.10:3425/v1", listOf("short"))

    @Test fun defaultAndMalformedSelectionsFollowTheConversation() {
        assertNull(route(Settings()))
        assertNull(route(Settings(compactionModel = "short")))
        assertNull(route(pinned(provider).copy(compactionModel = "other")))
        assertNull(route(pinned(provider).copy(providers = emptyList())))
        assertNull(route(pinned(provider.copy(enabled = false))))
        assertNull(route(pinned(provider.copy(baseUrl = "file:///tmp/summary"))))
    }

    @Test fun onlyAnActuallyAvailableSelectedCredentialCanActivateTheTarget() {
        val keyed = provider.copy(hasKey = true, headers = listOf(ProviderHeader("X-Token", secret = true)))
        val both = mapOf(keyed.keyEnv to "key", keyed.headerEnv("X-Token") to "token")
        val expected = EngineRoute(provider.id, "short", "")
        assertEquals(expected, route(pinned(provider))) // keyless LAN endpoint
        assertEquals(expected, route(pinned(keyed), both))
        assertNull(route(pinned(keyed), both - keyed.keyEnv))
        assertNull(route(pinned(keyed), both - keyed.headerEnv("X-Token")))
        assertNull(route(pinned(keyed.copy(hasKey = false, selectedCredentialId = ""))))
    }

    @Test fun nativeSelectionUsesCurrentAuthenticationOnlyWhileAvailable() {
        val state = Settings(compactionProvider = "", compactionModel = "deepseek-flash")
        assertEquals(SessionModel("", "deepseek-flash"), SessionCompaction.pinned(state))
        assertEquals(EngineRoute("deepseek-account", "deepseek-flash", ""),
            SessionCompaction.route(state, "deepseek-account", true, emptyMap()))
        assertEquals(EngineRoute("deepseek-official", "deepseek-flash", ""), route(state))
        assertNull(SessionCompaction.route(state, "deepseek-account", false, emptyMap()))
        assertNull(route(state.copy(compactionModel = "unknown")))
    }

    private fun pinned(provider: ProviderConfig) = Settings(
        providers = listOf(provider), compactionProvider = provider.id, compactionModel = "short",
    )

    private fun route(settings: Settings, environment: Map<String, String> = emptyMap()): EngineRoute? =
        SessionCompaction.route(settings, "deepseek-official", true, environment)
}
