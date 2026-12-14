package io.github.jackwener.dsh.core.search

import io.github.jackwener.dsh.core.data.FunctionChoice
import io.github.jackwener.dsh.core.data.FunctionPlan
import io.github.jackwener.dsh.core.data.FunctionVendor
import java.net.URI

enum class SearchSource(val id: String, val secretName: String?) {
    Auto("auto", null), Off("off", null), Magpie("magpie", "search-magpie"), Tavily("tavily", "search-tavily"),
    DeepSeek("deepseek-search", "search-deepseek"), BuiltinMagpie("builtin-magpie", null);

    val allowedInAuto: Boolean get() = this == Magpie || this == Tavily || this == BuiltinMagpie

    companion object {
        fun of(id: String?): SearchSource = entries.firstOrNull { it.id == id } ?: Auto
    }
}

enum class SearchMode(val id: String) {
    Auto("auto"), Gateway("gateway"), Independent("independent");

    companion object {
        fun forSource(source: SearchSource): SearchMode = when (source) {
            SearchSource.Magpie -> Gateway
            SearchSource.Tavily, SearchSource.DeepSeek -> Independent
            else -> Auto
        }
    }
}

data class SearchSettings(
    val source: SearchSource = SearchSource.Auto,
    val magpieBaseUrl: String = "",
    val tavilyBaseUrl: String = "https://api.tavily.com",
    val maxResults: Int = 6,
    val enabled: Boolean = source != SearchSource.Off,
    val mode: SearchMode = SearchMode.forSource(source),
    val gatewayProviderId: String? = null,
    val autoFallback: SearchSource = SearchSource.Off,
    val independentSource: SearchSource = if (source == SearchSource.DeepSeek) SearchSource.DeepSeek else SearchSource.Tavily,
    val autoPreferConfigured: Boolean = false,
    val routePlan: String? = null,
) {
    // Old installations keep the DataStore plan until the first atomic search edit.
    internal fun resolvePlan(legacy: FunctionPlan?, catalog: List<FunctionVendor>, web: String = "",
                             built: String = "", configured: String = ""): FunctionPlan {
        val rows = buildList {
            add(FunctionVendor("@web", models = listOf(FunctionChoice("@web", name = web)), name = built))
            if (builtinGateway || prefersBuiltin) add(FunctionVendor("@magpie",
                models = listOf(FunctionChoice("@magpie", name = web)), name = "Magpie"))
            addAll(catalog)
            if (manualSource.secretName != null || mode == SearchMode.Gateway && gatewayProviderId != null && !builtinGateway)
                add(FunctionVendor("@service", models = listOf(FunctionChoice("@service", name = "API")), name = configured))
        }.sortedByDescending { (it.id == "@service" || it.id == "@magpie") && (mode != SearchMode.Auto || autoPreferConfigured) }
        val saved = if (routePlan == null) legacy else FunctionPlan.decode(routePlan)
        val plan = saved?.merge(rows) ?: FunctionPlan(mode == SearchMode.Auto, rows)
        return if (enabled) plan else plan.copy(vendors = plan.vendors.map { it.copy(on = false) })
    }

    val usesOfficialSearch: Boolean
        get() = mode == SearchMode.Independent && independentSource == SearchSource.DeepSeek

    /** Explicit source choice. The master switch and other providers stay as configured. */
    fun withOfficialSearch() = copy(mode = SearchMode.Independent, independentSource = SearchSource.DeepSeek)

    val builtinGateway: Boolean
        get() = mode == SearchMode.Gateway && gatewayProviderId == BUILTIN_GATEWAY_ID

    val prefersBuiltin: Boolean
        get() = mode == SearchMode.Auto && autoFallback == SearchSource.BuiltinMagpie

    val manualSource: SearchSource
        get() = when (mode) {
            SearchMode.Auto -> autoFallback.takeIf { it.allowedInAuto && it.secretName != null } ?: SearchSource.Off
            SearchMode.Gateway -> if (gatewayProviderId == null) SearchSource.Magpie else SearchSource.Off
            SearchMode.Independent -> if (independentSource == SearchSource.DeepSeek) SearchSource.DeepSeek else SearchSource.Tavily
        }

    val baseUrl: String
        get() = addressFor(manualSource)

    fun addressFor(source: SearchSource): String = when (source) {
        SearchSource.Magpie -> magpieBaseUrl
        SearchSource.Tavily -> tavilyBaseUrl
        SearchSource.DeepSeek -> "https://api.deepseek.com"
        else -> ""
    }

    fun validated(): SearchSettings {
        require(maxResults in 1..10) { "搜索结果数量须为 1–10" }
        val clean = if (autoFallback.allowedInAuto) this else copy(autoFallback = SearchSource.Off)
        return when (clean.manualSource) {
            SearchSource.Magpie -> clean.copy(magpieBaseUrl = normalizeSearchUrl(magpieBaseUrl))
            SearchSource.Tavily -> clean.copy(tavilyBaseUrl = normalizeSearchUrl(tavilyBaseUrl))
            else -> clean
        }
    }

    companion object {
        const val BUILTIN_GATEWAY_ID = "@builtin-magpie"

        fun fromStored(
            sourceId: String?, enabled: Boolean?, magpieBaseUrl: String, tavilyBaseUrl: String, maxResults: Int,
            modeId: String? = null, gatewayProviderId: String? = null, autoFallbackId: String? = null,
            independentSourceId: String? = null, autoPreferConfigured: Boolean = false,
        ): SearchSettings {
            val source = SearchSource.of(sourceId)
            return SearchSettings(
                source = if (source == SearchSource.Off) SearchSource.Auto else source,
                magpieBaseUrl = magpieBaseUrl,
                tavilyBaseUrl = tavilyBaseUrl,
                maxResults = maxResults.coerceIn(1, 10),
                enabled = enabled ?: (source != SearchSource.Off),
                mode = SearchMode.entries.firstOrNull { it.id == modeId } ?: SearchMode.forSource(source),
                gatewayProviderId = gatewayProviderId?.takeIf { it.isNotBlank() },
                autoFallback = SearchSource.of(autoFallbackId).takeIf { it.allowedInAuto } ?: SearchSource.Off,
                independentSource = if (SearchSource.of(independentSourceId ?: sourceId) == SearchSource.DeepSeek)
                    SearchSource.DeepSeek else SearchSource.Tavily,
                autoPreferConfigured = autoPreferConfigured,
            )
        }
    }
}

internal fun sameSearchAddress(first: String, second: String): Boolean = first.trim().trimEnd('/') == second.trim().trimEnd('/')

internal fun normalizeSearchUrl(raw: String): String {
    require(!raw.contains('\r') && !raw.contains('\n')) { "搜索服务地址不能包含换行" }
    val value = raw.trim()
    val uri = runCatching { URI(value) }.getOrNull()
    require(uri != null && (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) &&
        !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
        (uri.port == -1 || uri.port in 1..65535)) { "请输入有效的 HTTP 或 HTTPS 地址，地址中不能包含账号、查询参数或片段" }
    return value.trimEnd('/')
}
