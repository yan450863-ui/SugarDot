package io.github.jackwener.dsh.feature.extensions

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.extensions.AgentsAnywhereConnection
import io.github.jackwener.dsh.core.extensions.AgentsAnywhereConnection.Status
import io.github.jackwener.dsh.core.extensions.McpServer
import io.github.jackwener.dsh.core.extensions.McpServerStatus
import io.github.jackwener.dsh.core.platform.Browser
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
internal fun AgentsAnywhereDialog(connection: AgentsAnywhereConnection, existing: McpServer? = null, onClose: () -> Unit) {
    val status by connection.status.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = Dsh.colors
    var address by rememberSaveable { mutableStateOf(existing?.url.orEmpty()) }
    var allowTasks by rememberSaveable { mutableStateOf(false) }
    val busy = status == Status.Preparing || status == Status.Saving
    val waiting = status == Status.Waiting
    val dismiss = { if (!busy) { connection.cancel(); onClose() } }
    LaunchedEffect(status) {
        if (status == Status.Connected) dismiss()
    }
    DDialog(dismiss, "Agents Anywhere", buttons = {
        DButton(stringResource(R.string.cancel), dismiss, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = !busy)
        DButton(stringResource(R.string.aa_authorize), {
            scope.launch {
                val target = connection.begin(address, allowTasks, existing?.id) ?: return@launch
                if (!Browser.openSignIn(context, target, colors.isDark, colors.bgBase.toArgb())) connection.cancel(Status.NoBrowser)
            }
        }, size = BtnSize.Sm, enabled = address.isNotBlank() && !busy && !waiting)
    }) {
        if (existing == null) {
            Text(stringResource(R.string.aa_control_address), style = DshType.s14)
            if (busy || waiting) Text(address, style = DshType.mono12)
            else DInput(address, { address = it.take(2048) }, placeholder = "https://api.example.com", keyboardType = KeyboardType.Uri)
        } else Text(address, style = DshType.mono12)
        SettingsRow(stringResource(R.string.aa_allow_tasks), stringResource(R.string.aa_allow_tasks_detail), divider = false,
            trailing = { DSwitch(allowTasks, { allowTasks = it }, enabled = !busy && !waiting) })
        val message = when (status) {
            Status.Preparing -> R.string.aa_checking
            Status.Waiting -> R.string.aa_waiting
            Status.Saving -> R.string.aa_saving
            Status.InvalidAddress -> R.string.aa_invalid_address
            Status.DiscoveryFailed -> R.string.aa_discovery_failed
            Status.Denied -> R.string.aa_denied
            Status.Expired -> R.string.aa_attempt_expired
            Status.GrantFailed -> R.string.aa_grant_failed
            Status.McpFailed -> R.string.aa_mcp_failed
            Status.NoBrowser -> R.string.aa_no_browser
            Status.Idle, Status.Connected -> null
        }
        if (message != null) Notice(stringResource(message), if (busy || waiting) Tone.Neutral else Tone.Warn, busy = busy)
    }
}

@Composable
internal fun AgentsAnywhereEditor(vm: ExtensionsViewModel, server: McpServer, status: McpServerStatus?, onDone: () -> Unit) {
    var authorize by rememberSaveable { mutableStateOf(false) }
    var remove by rememberSaveable { mutableStateOf(false) }
    val time = checkNotNull(server.agentsAnywhereExpiresAt)
    val expiry = if (time <= System.currentTimeMillis()) stringResource(R.string.aa_access_expired)
    else stringResource(R.string.aa_access_until, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time)))
    LaunchedEffect(server.id) { vm.loadMcpStatus() }

    Column(Modifier.padding(top = 12.dp)) {
        SettingsCard {
            SettingsRow(stringResource(R.string.aa_control_address), server.url, divider = false)
            SettingsRow(stringResource(R.string.ext_enable), mcpStateText(server, status), trailing = { McpSwitch(vm, server) })
            SettingsRow(stringResource(R.string.aa_reauthorize), expiry, onClick = { authorize = true })
            SettingsRow(stringResource(R.string.delete), null, onClick = { remove = true })
        }
    }
    if (authorize) AgentsAnywhereDialog(vm.agentsAnywhere, server) { authorize = false; vm.loadMcpStatus() }
    if (remove) DDialog({ remove = false }, stringResource(R.string.delete), buttons = {
        DButton(stringResource(R.string.cancel), { remove = false }, variant = BtnVariant.Outline, size = BtnSize.Sm)
        DButton(stringResource(R.string.delete), { remove = false; vm.removeMcp(server.id); onDone() }, variant = BtnVariant.Danger, size = BtnSize.Sm)
    }) { Text(stringResource(R.string.aa_remove_detail), style = DshType.s14) }
}
