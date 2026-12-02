package io.github.jackwener.dsh.core.search

import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.Json
import io.github.jackwener.dsh.core.provider.ProviderConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSettingsTest {
    @Test fun `disabled custom source keeps selection but does not expose credentials or search`() {
        val settings = SearchSettings(source = SearchSource.Magpie, magpieBaseUrl = "http://192.168.1.2:3425/v1", enabled = false)
        assertEquals(SearchSource.Magpie, settings.source)
        assertNull(SearchEngineInputs.manualConfig(settings))
        assertTrue(env(settings) { error("disabled search must not load credentials") }.isEmpty())
        assertEquals("", SearchEngineInputs.patchRows(settings))
    }

    @Test fun `disabled custom source still validates the address before storing it`() {
        val invalid = SearchSettings(source = SearchSource.Magpie, enabled = false)
        assertTrue(runCatching { invalid.validated() }.isFailure)
        assertNull(SearchEngineInputs.manualConfig(invalid))
    }

    @Test fun `old off setting migrates to disabled and preserves saved addresses`() {
        val settings = SearchSettings.fromStored("off", null, "http://lan:3425/v1", "https://api.tavily.com", 6)
        assertFalse(settings.enabled)
        assertEquals(SearchMode.Auto, settings.mode)
        assertEquals(SearchSource.Auto, settings.source)
        assertEquals("http://lan:3425/v1", settings.magpieBaseUrl)
        val magpie = SearchSettings.fromStored("magpie", null, "http://lan:3425/v1", "https://api.tavily.com", 6)
        assertTrue(magpie.enabled)
        assertEquals(SearchMode.Gateway, magpie.mode)
        assertEquals(SearchSource.Magpie, magpie.manualSource)
        val tavily = SearchSettings.fromStored("tavily", false, "", "https://api.tavily.com", 6)
        assertFalse(tavily.enabled)
        assertEquals(SearchMode.Independent, tavily.mode)
    }

    @Test fun `custom search works without a legacy credential`() {
        val settings = SearchSettings(source = SearchSource.Magpie, magpieBaseUrl = " http://192.168.1.2:3425/v1/ ")
        assertEquals("http://192.168.1.2:3425/v1", SearchEngineInputs.manualConfig(settings)!!["baseUrl"]!!.jsonPrimitive.content)
        val inputs = env(settings) { name -> if (name == "search-magpie") "test-key" else error(name) }
        assertEquals("test-key", inputs[SearchEngineInputs.KEY_ENV])
        assertFalse(inputs.getValue(SearchEngineInputs.CONFIG_ENV).contains("test-key"))
        assertTrue(SearchEngineInputs.patchRows(settings).contains("android-search"))
    }

    @Test fun `automatic without an explicit fallback emits no search credentials or target`() {
        val auto = SearchSettings()
        val inputs = env(auto) { error("must not read credentials") }
        assertEquals("auto", wire(inputs)["mode"]!!.jsonPrimitive.content)
        assertNull(wire(inputs)["service"])
        assertNull(inputs[SearchEngineInputs.KEY_ENV])
    }

    @Test fun `linked gateway binds only the selected enabled provider address and key`() {
        val gateway = ProviderConfig("gateway", "custom", "Gateway", "https://gateway.test/v1", emptyList())
        val other = gateway.copy(id = "other", baseUrl = "https://other.test/v1")
        val settings = SearchSettings(mode = SearchMode.Gateway, gatewayProviderId = "gateway", magpieBaseUrl = "https://old.test")
        val inputs = SearchEngineInputs.env(settings, listOf(other, gateway), {
            assertEquals(gateway, it)
            "selected-key"
        }) { error("must not read a manual key") }
        assertEquals("https://gateway.test/v1", wire(inputs)["service"]!!.jsonObject["baseUrl"]!!.jsonPrimitive.content)
        assertEquals("selected-key", inputs[SearchEngineInputs.KEY_ENV])
        val missing = SearchEngineInputs.env(settings, listOf(other, gateway.copy(enabled = false)),
            { error("must not read the disabled provider key") }) { error("must not use a manual fallback") }
        assertNull(wire(missing)["service"])
        assertNull(missing[SearchEngineInputs.KEY_ENV])
    }

    @Test fun `source selection uses separate key slots and preserves unknown mode compatibility`() {
        assertEquals(SearchSource.Auto, SearchSource.of("future-source"))
        assertEquals("search-magpie", SearchSource.Magpie.secretName)
        assertEquals("search-tavily", SearchSource.Tavily.secretName)
        val tavily = SearchSettings(source = SearchSource.Tavily)
        assertEquals("https://api.tavily.com", SearchEngineInputs.manualConfig(tavily)!!["baseUrl"]!!.jsonPrimitive.content)
        assertFalse(env(tavily) { "" }.containsKey(SearchEngineInputs.KEY_ENV))
    }

    @Test fun `endpoint rejects embedded credentials query fragment malformed host and invalid port`() {
        for (url in listOf("file:///tmp/search", "https://user:pass@example.com", "https://example.com?token=x",
            "https://example.com#key", "http://", "https://example.com:70000", "https://example.com\n")) {
            assertTrue(url, runCatching { SearchSettings(source = SearchSource.Magpie, magpieBaseUrl = url).validated() }.isFailure)
        }
        assertEquals("http://[::1]:3425", normalizeSearchUrl("http://[::1]:3425/"))
        assertEquals(SearchSource.Off, SearchSettings(source = SearchSource.Off, magpieBaseUrl = "broken").validated().source)
    }

    @Test fun `result count is bounded`() {
        for (count in listOf(0, 11, Int.MAX_VALUE)) {
            assertTrue(runCatching { SearchSettings(maxResults = count).validated() }.isFailure)
        }
    }

    private fun env(settings: SearchSettings, readSecret: (String) -> String?) =
        SearchEngineInputs.env(settings, emptyList(), { error("unexpected gateway") }, readSecret)

    private fun wire(env: Map<String, String>) = Json.parseToJsonElement(env.getValue(SearchEngineInputs.CONFIG_ENV)).jsonObject
}
