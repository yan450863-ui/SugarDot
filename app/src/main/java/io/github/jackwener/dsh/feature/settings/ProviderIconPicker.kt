package io.github.jackwener.dsh.feature.settings

import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun ProviderIconPicker(icon: String, data: String, name: String, base: String, enabled: Boolean,
    fetch: suspend (JSONObject) -> JSONObject, select: (String, String) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    var builtins by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    fun request(body: suspend () -> JSONObject) {
        if (busy || !enabled) return
        busy = true
        error = null
        scope.launch {
            try {
                val result = fetch(body())
                val image = result.getString("iconData")
                require(withContext(Dispatchers.IO) { decodeProviderIcon(context, image) != null })
                select(result.getString("icon"), image)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = R.string.settings_icon_failed
            } finally { busy = false }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let {
            request {
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(it)!!.use { stream ->
                        val buffer = ByteArray(1_048_577)
                        var count = 0
                        while (count < buffer.size) {
                            val read = stream.read(buffer, count, buffer.size - count)
                            if (read < 0) break
                            count += read
                        }
                        buffer.copyOf(count)
                    }
                }
                require(bytes.size <= 1_048_576)
                JSONObject().put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.settings_icon), style = DshType.xs13m, color = Dsh.colors.labelSecondary)
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ProviderMark(data.ifBlank { "builtin:$icon" }, name)
            DButton(stringResource(R.string.settings_choose_icon), { pick.launch("image/*") },
                variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = enabled && !busy)
            DButton(stringResource(R.string.settings_fetch_icon), { request {
                val address = base.trim().let { if (it.contains("://")) it else "https://$it" }
                val site = java.net.URI(address)
                require(site.scheme.lowercase() in setOf("http", "https") && site.host != null && site.userInfo == null)
                JSONObject().put("url", "https://${site.rawAuthority}").put("name", name)
            } },
                variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = enabled && !busy && base.isNotBlank())
        }
        DButton(stringResource(R.string.settings_builtin_icons), { builtins = true }, variant = BtnVariant.Outline, enabled = enabled && !busy)
        if (busy) Spinner(18.dp)
        error?.let { Text(stringResource(it), style = DshType.xs13, color = Dsh.colors.error) }
    }
    if (builtins) DDialog({ builtins = false }, stringResource(R.string.settings_builtin_icons), buttons = {}) {
        providerBrands.forEach { (label, brand) ->
            SettingsRow(label, divider = false, leading = { ProviderMark("builtin:$brand", label) }, onClick = {
                select(brand, ""); error = null; builtins = false
            })
        }
    }
}
