package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.*
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import org.json.JSONObject

internal val serviceEndpoints = listOf("chat", "responses", "anthropic", "gemini", "decide")
internal fun serviceHost(item: JSONObject) = serviceEndpoints.firstNotNullOfOrNull { key ->
    runCatching { java.net.URI(item.optString(key).trim()).host }.getOrNull()
}.orEmpty()

@Composable
internal fun ServiceToggle(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    NamedSwitch(label, checked, enabled, change)
}

@Composable
internal fun ServiceEntry(name: String, icon: String, detail: String?, divider: Boolean, action: (() -> Unit)?,
    connected: Boolean? = null, enabled: Boolean? = null, amount: String? = null,
    change: (Boolean) -> Unit = {}) {
    val summary = listOfNotNull(detail, amount).joinToString(" · ").ifBlank { null }
    SettingsRow(name, summary, onClick = action, divider = divider,
        titleColor = if (enabled == false) serviceMuted else serviceInk,
        leading = { ProviderMark(icon, name, 30.dp) },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (enabled == true && connected != null) {
                    DIcon(if (connected) R.drawable.dsw_check_circle_outline else R.drawable.dsw_warning_triangle_outline,
                        size = 17.dp, tint = if (connected) serviceGreen else Dsh.colors.warn)
                }
                if (enabled != null) ServiceToggle(name, enabled, action != null, change)
                DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
            }
        })
}

internal fun parseServiceHeaders(raw: String): JSONObject? = runCatching {
    val json = kotlinx.serialization.json.Json.parseToJsonElement(raw.ifBlank { "{}" }) as kotlinx.serialization.json.JsonObject
    val seen = hashSetOf<String>()
    JSONObject().apply {
        for ((key, value) in json) {
            require(key.isNotBlank() && key.none { it <= ' ' || it == ':' } && seen.add(key.lowercase()))
            require(value is kotlinx.serialization.json.JsonPrimitive && value.isString)
            require(value.content.none { it == '\r' || it == '\n' })
            put(key, value.content)
        }
    }
}.getOrNull()

// Only store display results of requests against a saved provider. No keys or response bodies.
internal data class ServiceFeedback(val amount: String? = null, val connected: Boolean? = null)
internal val serviceFeedback = mutableStateMapOf<String, ServiceFeedback>()
internal val serviceIcons = mutableStateMapOf<String, String>()

internal fun sameServiceOrigin(previous: String, next: String): Boolean = runCatching {
    val a = java.net.URI(previous.trim())
    val b = java.net.URI(next.trim())
    a.host != null && a.host.equals(b.host, true) && a.scheme.equals(b.scheme, true) && a.port == b.port && b.userInfo == null
}.getOrDefault(false)
