package io.github.jackwener.dsh.feature.settings

import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI

internal fun websiteIconAddress(input: String): String {
    val raw = input.trim()
    val url = URI(if ("://" in raw) raw else "https://$raw")
    require(url.scheme.equals("https", true) && !url.host.isNullOrEmpty() && url.userInfo == null)
    return if (url.path.orEmpty() in listOf("", "/") && url.query == null) url.resolve("/favicon.ico").toString()
        else url.toString()
}

internal suspend fun JSONObject.checkedIcon(context: android.content.Context): String {
    val data = getString("iconData")
    require(withContext(Dispatchers.IO) { decodeProviderIcon(context, data) != null })
    return data
}

private val iconPresets = listOf("openai" to "OpenAI", "deepseek-color" to "DeepSeek", "qwen-color" to "Qwen",
    "claude-color" to "Claude", "gemini-color" to "Gemini", "grok" to "Grok", "kimi" to "Kimi",
    "doubao-color" to "Doubao", "zhipu-color" to "GLM", "magpie" to "Magpie")

@Composable
internal fun ServiceIconSheet(initial: String, name: String, fetch: suspend (JSONObject) -> JSONObject,
                              close: () -> Unit, applyIcon: (String, String, String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun load(uri: android.net.Uri? = null) {
        busy = true
        failed = false
        scope.launch {
            try {
                val url = if (uri == null) websiteIconAddress(address) else ""
                val request = JSONObject().put("name", name)
                if (uri == null) request.put("iconURL", url) else {
                    val data = withContext(Dispatchers.IO) {
                        val bytes = ByteArray(1024 * 1024 + 1)
                        var count = 0
                        requireNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
                            while (count < bytes.size) {
                                val read = stream.read(bytes, count, bytes.size - count)
                                if (read < 0) break
                                count += read
                            }
                        }
                        require(count in 1 until bytes.size)
                        Base64.encodeToString(bytes, 0, count, Base64.NO_WRAP)
                    }
                    request.put("data", data)
                }
                val result = fetch(request)
                val data = result.checkedIcon(context)
                applyIcon(result.getString("icon"), data, url)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) load(uri) }
    ServiceSheet(stringResource(R.string.svc_icon_edit), close, done = false) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            iconPresets.chunked(5).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    row.forEach { (id, title) ->
                        Box(Modifier.size(50.dp).pressable({ applyIcon(id, "", "") }, enabled = !busy)
                            .semantics { contentDescription = title }, contentAlignment = Alignment.Center) {
                            ProviderMark("builtin:$id", title, 34.dp)
                        }
                    }
                }
            }
            val label = stringResource(R.string.svc_icon_url)
            Text(label, style = DshType.xs13m, color = serviceMuted)
            ServiceInput(label, address, "https://example.com/favicon.ico", !busy, KeyboardType.Uri) {
                failed = false
                address = it
            }
            if (failed) Text(stringResource(R.string.svc_icon_error), style = DshType.xs13, color = Dsh.colors.error)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ServiceChip(stringResource(R.string.svc_icon_upload), R.drawable.dsw_upload_outline, !busy) { picker.launch("image/*") }
                DButton(stringResource(if (busy) R.string.svc_checking else R.string.save), { load() },
                    Modifier.weight(1f), enabled = !busy && address.isNotBlank())
            }
        }
    }
}
