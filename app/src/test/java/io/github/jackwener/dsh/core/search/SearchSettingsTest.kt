package io.github.jackwener.dsh.core.search

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSettingsTest {
    @Test fun defaultSearchExportsOnlyThePublicEngineConfig() {
        val settings = SearchSettings.fromStored(sourceId = null, enabled = null)
        assertTrue(settings.enabled)
        assertEquals(6, settings.maxResults)
        val env = SearchEngineInputs.env(settings)
        assertEquals(setOf("DSH_ANDROID_SEARCH_CONFIG"), env.keys)
        assertEquals(Json.parseToJsonElement("""{"mode":"auto","engineFallback":true,"maxResults":6}"""),
            Json.parseToJsonElement(env.getValue(SearchEngineInputs.CONFIG_ENV)))
        assertTrue(SearchEngineInputs.patchRows(settings).contains("android-search"))
    }

    @Test fun bothGenerationsOfDisabledSearchOmitAllEngineInputs() {
        for (settings in listOf(SearchSettings.fromStored("off", null), SearchSettings.fromStored("auto", false),
            SearchSettings.fromStored(null, false), SearchSettings.fromStored("tavily", false))) {
            assertFalse(settings.enabled)
            assertTrue(SearchEngineInputs.env(settings).isEmpty())
            assertEquals("", SearchEngineInputs.patchRows(settings))
        }
    }

    @Test fun explicitReenableOverridesLegacyOffAndOldSourcesDoNotSelectAService() {
        assertEquals(SearchSettings(), SearchSettings.fromStored("off", true))
        for (source in listOf("magpie", "builtin-magpie", "tavily", "deepseek-search", "unknown")) {
            assertEquals(SearchSettings(), SearchSettings.fromStored(source, null))
        }
    }
}
