package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.engine.EngineRoute
import io.github.jackwener.dsh.core.provider.isUsableHeaderName
import java.net.URI

object SessionCompaction {
    /** A saved target whose provider and model are still configured. No credential access here. */
    fun pinned(settings: Settings): SessionModel? {
        val provider = settings.compactionProvider ?: return null
        val model = settings.compactionModel?.takeIf { it.isNotBlank() } ?: return null
        val selection = SessionModel(provider, model)
        if (!SessionModels.available(selection, settings)) return null
        if (selection.isDeepSeek) return selection.takeUnless { settings.deepSeekProvider?.enabled == false }
        val base = settings.providers.firstOrNull { it.id == provider }?.baseUrl ?: return null
        return selection.takeIf { supportsEndpoint(base) }
    }

    internal fun supportsEndpoint(base: String): Boolean {
        val url = runCatching { URI(base.trim()) }.getOrNull() ?: return false
        return (url.scheme.equals("https", true) || url.scheme.equals("http", true)) &&
            !url.host.isNullOrBlank() && url.rawUserInfo == null && url.rawQuery == null && url.rawFragment == null
    }

    /** Null leaves the compactor on the conversation route. Keep unavailable selections for recovery. */
    fun route(
        settings: Settings,
        deepSeekRoute: String,
        deepSeekReady: Boolean,
        environment: Map<String, String>,
    ): EngineRoute? {
        val selection = pinned(settings) ?: return null
        if (selection.isDeepSeek) {
            return EngineRoute(deepSeekRoute, selection.model, "").takeIf { deepSeekReady }
        }
        val provider = settings.providers.firstOrNull { it.id == selection.provider } ?: return null
        val needsKey = provider.hasKey || provider.credentials.isNotEmpty() || provider.selectedCredentialId != null
        if (needsKey && (!provider.hasKey || environment[provider.keyEnv].isNullOrBlank())) return null
        if (provider.headers.any { it.secret && isUsableHeaderName(it.name) && environment[provider.headerEnv(it.name)].isNullOrBlank() }) return null
        return EngineRoute(selection.provider, selection.model, "")
    }
}
