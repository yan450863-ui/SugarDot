package io.github.jackwener.dsh.core.image

import io.github.jackwener.dsh.core.magpie.MAGPIE_API
import io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.isUsableHeaderName
import io.github.jackwener.dsh.core.provider.isUsableHeaderValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URI

const val IMAGE_GATEWAY_URL = "http://127.0.0.1:3081/v1"

@Serializable
data class ImageProviderRoute(val baseUrl: String, val models: List<String>)

@Serializable
data class ImageRoutingSettings(
    val providers: Map<String, ImageProviderRoute> = emptyMap(),
    val defaultModel: String? = null,
    val gatewayEnabled: Boolean = false,
)

enum class ImageGatewayStatus { Off, Starting, Listening, Stopping, Unavailable }

internal fun imageRouteId(providerId: String, model: String) = "$providerId/$model"

internal fun normalizedImageBaseUrl(input: String): String? {
    val base = input.trim().trimEnd('/').removeSuffix("/images/generations").trimEnd('/')
    val url = runCatching { URI(base) }.getOrNull() ?: return null
    val host = url.host?.lowercase()?.removeSurrounding("[", "]") ?: return null
    if (url.rawUserInfo != null || url.rawQuery != null || url.rawFragment != null || base.length > 2048) return null
    if (url.port != -1 && url.port !in 1..65535) return null
    if (url.port == 3081 && (host == "localhost" || host == "::1" || host.startsWith("127."))) return null
    if (url.scheme.equals("https", true)) return base
    if (!url.scheme.equals("http", true)) return null
    val ip = host.split('.').map { it.toIntOrNull()?.takeIf { part -> part in 0..255 } }
    val privateIpv4 = ip.size == 4 && ip.all { it != null } &&
        (ip[0] == 10 || ip[0] == 127 || (ip[0] == 192 && ip[1] == 168) || (ip[0] == 172 && (ip[1] ?: 0) in 16..31))
    val privateIpv6 = ':' in host && (host == "::1" || host.startsWith("fc") || host.startsWith("fd"))
    return base.takeIf { host == "localhost" || privateIpv4 || privateIpv6 || host.endsWith(".local") }
}

/** The private engine channel gets only enabled routes and the selected credential, never backup keys. */
internal fun imageRoutingPayload(
    settings: ImageRoutingSettings,
    providers: List<ProviderConfig>,
    keyOf: (ProviderConfig) -> String?,
    headerOf: (String) -> String?,
    gatewayKey: String?,
) = buildJsonObject {
    settings.defaultModel?.let { put("defaultModel", it) }
    put("gatewayEnabled", settings.gatewayEnabled)
    if (settings.gatewayEnabled && gatewayKey != null) put("gatewayKey", gatewayKey)
    putJsonArray("routes") {
        for (provider in providers) {
            val config = settings.providers[provider.id] ?: continue
            if (!provider.enabled) continue
            val configuredBase = config.baseUrl.ifBlank { provider.baseUrl }
            // This exact authority uses the private Unix socket, never DNS or HTTP.
            val base = if (provider.preset == MAGPIE_PRESET && provider.baseUrl == MAGPIE_API && configuredBase == MAGPIE_API) {
                MAGPIE_API
            } else normalizedImageBaseUrl(configuredBase) ?: continue
            val key = keyOf(provider)?.takeIf(String::isNotBlank)
            if (key == null && (provider.credentials.isNotEmpty() || provider.hasKey || provider.selectedCredentialId != null)) continue
            val headers = provider.headers.mapNotNull { header ->
                val value = if (header.secret) headerOf(provider.headerSecretName(header.name)) else header.value
                if (value.isNullOrBlank() || !isUsableHeaderName(header.name) || !isUsableHeaderValue(value)) null
                else header.name to value
            }.toMap()
            for (model in config.models) addJsonObject {
                put("id", imageRouteId(provider.id, model))
                put("label", provider.name)
                put("model", model)
                put("baseUrl", base)
                key?.let { put("key", it) }
                if (headers.isNotEmpty()) putJsonObject("headers") { headers.forEach { (name, value) -> put(name, value) } }
            }
        }
    }
}

