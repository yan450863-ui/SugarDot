package io.github.jackwener.dsh.core.search

import io.github.jackwener.dsh.core.provider.ProviderConfig
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object SearchEngineInputs {
    const val CONFIG_ENV = "DSH_ANDROID_SEARCH_CONFIG"
    const val KEY_ENV = "DSH_ANDROID_SEARCH_KEY"

    fun manualConfig(settings: SearchSettings): JsonObject? {
        if (!settings.enabled) return null
        val source = settings.manualSource
        if (source.secretName == null) return null
        val validated = settings.validated()
        return buildJsonObject {
            put("source", source.id)
            put("baseUrl", validated.baseUrl)
            put("maxResults", validated.maxResults)
        }
    }

    fun gatewayTarget(settings: SearchSettings, providers: List<ProviderConfig>): ProviderConfig? {
        val id = settings.gatewayProviderId?.takeUnless { settings.builtinGateway } ?: return null
        return providers.firstOrNull { it.enabled && it.id == id }
    }

    fun env(
        settings: SearchSettings,
        providers: List<ProviderConfig>,
        readProviderKey: (ProviderConfig) -> String?,
        readSecret: (String) -> String?,
    ): Map<String, String> {
        if (!settings.enabled) return emptyMap()
        val linkedGateway = settings.mode == SearchMode.Gateway && !settings.builtinGateway && settings.gatewayProviderId != null
        val gateway = if (linkedGateway) gatewayTarget(settings, providers) else null
        val target = if (linkedGateway) gateway?.let { settings.copy(gatewayProviderId = null, magpieBaseUrl = it.baseUrl) } else settings
        // An unavailable or invalid search provider must not stop the chat engine from starting.
        val config = target?.let { runCatching { manualConfig(it) }.getOrNull() }
        val wire = buildJsonObject {
            put("mode", settings.mode.id)
            put("maxResults", settings.maxResults)
            put("engineFallback", !settings.builtinGateway)
            if (settings.builtinGateway || settings.prefersBuiltin) put("builtinSelected", true)
            if (settings.mode == SearchMode.Auto && settings.autoPreferConfigured) put("preferConfigured", true)
            config?.let { put("service", it) }
        }
        val output = linkedMapOf(CONFIG_ENV to wire.toString())
        if (config != null) {
            val key = if (gateway != null) readProviderKey(gateway) else settings.manualSource.secretName?.let(readSecret)
            key?.takeIf { it.isNotBlank() }?.let { output[KEY_ENV] = it }
        }
        return output
    }

    fun patchRows(settings: SearchSettings): String = if (settings.enabled)
        "- id: web\n  config: {\"searchProvider\":\"android-search\",\"fetchProvider\":\"http\"}\n"
    else ""
}
