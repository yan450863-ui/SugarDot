package io.github.jackwener.dsh.feature.extensions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.extensions.MagpieMcpEndpoint
import io.github.jackwener.dsh.core.extensions.McpTestResult
import io.github.jackwener.dsh.feature.settings.SettingsField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun MagpieMcpDialog(vm: ExtensionsViewModel, onDismiss: () -> Unit) {
    var address by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var checked by remember { mutableStateOf<McpTestResult?>(null) }
    var checking by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val close = { if (!saving) onDismiss() }
    val busy = checking || saving
    val verified = checked?.ok == true

    fun submit() {
        if (checking || saving) return
        val url = MagpieMcpEndpoint.resolve(address)?.toString()
        if (url == null) {
            issue = R.string.ext_mcp_magpie_bad_address
            return
        }
        val token = key.trim().let { if (it.startsWith("Bearer ", ignoreCase = true)) it.substring(7).trim() else it }
        if (token.any { it !in '!'..'~' }) {
            issue = R.string.ext_mcp_magpie_bad_key
            return
        }
        val server = vm.magpieMcpDraft(url, token.isNotEmpty())
        val headers = if (token.isNotEmpty()) mapOf("Authorization" to "Bearer $token") else emptyMap()
        focus.clearFocus()
        issue = null
        if (verified) saving = true else checking = true
        scope.launch {
            try {
                if (verified) {
                    vm.saveMagpieMcp(server, headers)
                    onDismiss()
                } else {
                    checked = vm.testMcp(server, headers)
                    if (checked?.ok != true) issue = if (checked?.error?.code == "mcp-auth")
                        R.string.err_mcp_auth else R.string.ext_mcp_magpie_unreachable
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                issue = if (verified) R.string.sugar_settings_save_failed else R.string.ext_mcp_magpie_unreachable
            } finally {
                checking = false
                saving = false
            }
        }
    }

    DDialog(close, stringResource(R.string.ext_mcp_magpie_add), buttons = {
        DButton(stringResource(R.string.cancel), close, enabled = !saving, variant = BtnVariant.Ghost)
        DButton(stringResource(if (verified) R.string.save else R.string.ext_mcp_magpie_test), ::submit,
            enabled = address.isNotBlank() && !busy)
    }) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingsField(address, { address = it; checked = null; issue = null },
                stringResource(R.string.ext_mcp_magpie_address), enabled = !busy, keyboardType = KeyboardType.Uri,
                isError = issue == R.string.ext_mcp_magpie_bad_address)
            SettingsField(key, { key = it; checked = null; issue = null },
                stringResource(R.string.ext_mcp_magpie_key), enabled = !busy, secret = true,
                isError = issue == R.string.ext_mcp_magpie_bad_key || issue == R.string.err_mcp_auth)
        }
        val count = checked?.tools?.size ?: 0
        when {
            saving -> Notice(stringResource(R.string.system_preset_saving), Tone.Info, busy = true)
            checking -> Notice(stringResource(R.string.ext_mcp_testing), Tone.Info, busy = true)
            issue != null -> Notice(stringResource(requireNotNull(issue)), Tone.Error)
            verified && count == 0 -> Notice(stringResource(R.string.ext_mcp_magpie_empty), Tone.Warn)
            verified -> Notice(stringResource(R.string.ext_mcp_test_ok, count), Tone.Success)
        }
    }
}
