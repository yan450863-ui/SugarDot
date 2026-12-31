package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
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
    connected: Boolean? = null, badge: String? = null, enabled: Boolean? = null, amount: String? = null,
    change: (Boolean) -> Unit = {}) {
    val c = Dsh.colors
    if (divider) HDivider(Modifier.padding(start = 58.dp, end = 14.dp))
    Row(Modifier.fillMaxWidth().pressable({ action?.invoke() }, enabled = action != null)
        .heightIn(min = 67.dp).padding(start = 13.dp, end = 9.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        ProviderMark(icon, name, 40.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val hint = when { enabled == false -> stringResource(R.string.magpie_provider_stopped)
                connected == true -> stringResource(R.string.magpie_detect_ok)
                connected == false -> stringResource(R.string.ms_issues)
                else -> stringResource(R.string.svc_untested) }
            Row(Modifier.semantics { stateDescription = hint }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(name, Modifier.weight(1f, fill = false), style = DshType.s14m.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
                    color = if (enabled == false) serviceMuted else serviceInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ServiceDot(when { enabled == false -> c.labelTertiary; connected == true -> c.success; connected == false -> c.warn; else -> serviceMuted.copy(.5f) })
            }
            if (!detail.isNullOrBlank()) Text(detail, style = DshType.xxs12, color = serviceMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (!badge.isNullOrBlank()) Text(badge, Modifier.widthIn(max = 94.dp).background((if (name == "ChatGPT") serviceGreen else serviceBlue).copy(.10f), androidx.compose.foundation.shape.RoundedCornerShape(7.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp), style = DshType.xxs12m, color = if (name == "ChatGPT") serviceGreen else serviceBlue, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (enabled != null) {
            if (amount != null) Column(Modifier.widthIn(max=70.dp), horizontalAlignment = Alignment.End) {
                Text(amount, style = DshType.s14m, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ServiceToggle(name, enabled, action != null, change)
        }
        DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary)
    }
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
