package io.github.jackwener.dsh.core.search

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object SearchEngineInputs {
    const val CONFIG_ENV = "DSH_ANDROID_SEARCH_CONFIG"

    fun env(settings: SearchSettings): Map<String, String> {
        if (!settings.enabled) return emptyMap()
        val config = buildJsonObject {
            put("mode", "auto")
            put("engineFallback", true)
            put("maxResults", settings.maxResults)
        }
        return mapOf(CONFIG_ENV to config.toString())
    }

    fun patchRows(settings: SearchSettings): String = if (settings.enabled)
        "- id: web\n  config: {\"searchProvider\":\"android-search\",\"fetchProvider\":\"http\"}\n"
    else ""
}
