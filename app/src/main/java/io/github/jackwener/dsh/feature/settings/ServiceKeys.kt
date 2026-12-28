package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun ServiceSheet(title: String, close: () -> Unit, action: @Composable () -> Unit = {}, done: Boolean = true, header: @Composable () -> Unit = {},
                          content: @Composable ColumnScope.() -> Unit) {
    CapabilitySheet(close) { body ->
        Column(body.imePadding().padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).padding(start = 8.dp), style = DshType.base16m, maxLines = 2, overflow = TextOverflow.Ellipsis, color = Dsh.colors.labelPrimary)
                action()
                if (done) DButton(stringResource(R.string.fr_finish), close, variant = BtnVariant.Ghost)
            }
            header()
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 12.dp), content = content)
        }
    }
}

internal data class ServiceKey(val ref: String, val name: String, val masked: String, val protocol: String,
                               val on: Boolean, val secret: String = "") {
    override fun toString() = "ServiceKey(masked)"
    fun json() = JSONObject().put("ref", ref).put("name", name).put("protocol", protocol).put("on", on)
        .apply { if (ref.isEmpty()) put("secret", secret) }
}

internal fun keyDraft(original: List<ServiceKey>, keys: List<ServiceKey>) = JSONObject()
    .put("original", JSONArray(original.map { it.ref })).put("rows", JSONArray(keys.map { it.json() }))

internal fun primaryKeyDraft(original: List<ServiceKey>, input: String): List<ServiceKey> {
    val value = input.trim().ifEmpty { return original }
    // Existing secondary entries must survive an unrelated edit or a primary key replacement.
    val index = original.indexOfFirst { it.on }
    if (index < 0) return listOf(ServiceKey("", "", "", "", true, value)) + original
    return original.toMutableList().apply { this[index] = this[index].copy(ref = "", masked = "", secret = value) }
}
