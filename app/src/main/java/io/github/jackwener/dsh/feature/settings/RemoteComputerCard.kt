package io.github.jackwener.dsh.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.SettingsRowIcon
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.remote.RemoteHost
import io.github.jackwener.dsh.core.remote.RemoteKind
import io.github.jackwener.dsh.core.remote.RemotePairing
import io.github.jackwener.dsh.core.remote.RemoteState

private fun Context.serviceName(kind: RemoteKind, work: Boolean, files: Boolean, coop: Boolean) = when {
    work -> getString(R.string.device_tools)
    files -> getString(R.string.device_files)
    coop -> "MCP"
    kind == RemoteKind.DshNext -> "DSH NEXT"
    else -> "Codex"
}

internal fun RemotePairing.serviceName(context: Context) = context.serviceName(kind, workspaceTools, filesOnly, coopOnly)

@Composable
internal fun RemoteComputerCard(
    vm: RemoteViewModel, services: List<RemoteHost>, workspace: String?, states: Map<String, RemoteState>,
    switch: (String) -> Unit, settings: (String) -> Unit, register: () -> Unit,
) {
    val context = LocalContext.current
    var showServices by rememberSaveable { mutableStateOf(false) }
    fun RemoteHost.label() = context.serviceName(displayKind, workspaceTools, filesOnly, coopOnly)
    val agents = services.filter { it.workspaceHost }
    val active = agents.filter { states[it.id] is RemoteState.Connected || states[it.id] is RemoteState.Connecting }
    val primary = active.firstOrNull { it.id == workspace } ?: active.firstOrNull()
        ?: agents.firstOrNull { it.id == workspace } ?: agents.firstOrNull { it.displayKind == RemoteKind.DshNext }
        ?: agents.firstOrNull() ?: services.first()
    val state = states[primary.id] ?: RemoteState.Idle
    val name = primary.displayName.takeUnless { it.endsWith(" · " + primary.host) } ?: primary.host
    val status = when {
        !primary.workspaceHost -> null
        state is RemoteState.Connected -> stringResource(if (state.relayed) R.string.device_relay else R.string.device_lan)
        state is RemoteState.Failed -> primary.remoteSummary(state)
        else -> remoteStateText(state)
    }
    val labels = services.joinToString(" · ") { it.label() }
    val toggle: (Boolean) -> Unit = { connect ->
        if (connect) switch(primary.id) else active.forEach { vm.disconnect(it.id) }
    }
    SettingsCard(Modifier.padding(top = 12.dp)) {
        SettingsRow(name, listOfNotNull(primary.label(), status).joinToString(" · "), divider = false,
            leading = { SettingsRowIcon(R.drawable.sugar_desktop) },
            onClick = { if (primary.workspaceHost) toggle(active.isEmpty()) else settings(primary.id) },
            trailing = {
                if (primary.workspaceHost) DSwitch(active.isNotEmpty(), toggle)
                else DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
            })
        SettingsRow(stringResource(R.string.remote_coop_trust)) { HostTrustSwitch(primary, vm) }
        RemoteRelayRows(vm, services, register)
        if (primary.workspaceHost || services.size > 1) {
            SettingsRow(stringResource(R.string.device_services), labels,
                onClick = { if (services.size == 1) settings(primary.id) else showServices = true },
                trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary) })
        }
    }
    if (showServices) SettingsPanel(name, { showServices = false }) {
        services.forEachIndexed { index, host ->
            val label = host.label()
            val edit = { showServices = false; settings(host.id) }
            val serviceState = states[host.id] ?: RemoteState.Idle
            val summary = if (host.workspaceHost) host.remoteSummary(serviceState) else stringResource(when {
                host.coopOnly -> R.string.remote_tool_coop
                host.workspaceTools -> R.string.remote_tool_work
                else -> R.string.remote_tool_files
            })
            SettingsRow(label, summary, divider = index > 0,
                onClick = { if (host.workspaceHost) { showServices = false; switch(host.id) } else edit() },
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (host.id == workspace) RemoteStateDot(serviceState)
                        IconBtn(R.drawable.dsw_settings_outline, edit, size = 48.dp, iconSize = 20.dp,
                            contentDescription = label + " · " + stringResource(R.string.remote_host_settings))
                    }
                })
        }
    }
}

@Composable
internal fun RemoteRelayRows(vm: RemoteViewModel, services: List<RemoteHost>, register: () -> Unit) {
    val context = LocalContext.current
    val feedback = rememberFeedback()
    val (registered, missing) = services.partition { vm.hasSecret(it, RemoteHost.Secret.Relay) }
    if (registered.isNotEmpty()) {
        SettingsRow(stringResource(R.string.device_use_remote), stringResource(R.string.device_registered)) {
            DSwitch(registered.any { it.relayEnabled }, { enabled ->
                vm.setRelayEnabled(registered.map { it.id }.toSet(), enabled) { ok ->
                    if (!ok) feedback.show(context.getString(R.string.sugar_settings_save_failed), error = true)
                }
            })
        }
    }
    if (missing.isNotEmpty()) {
        val hint = stringResource(R.string.remote_registration)
        SettingsRow(stringResource(R.string.device_register),
            if (registered.isEmpty()) hint else hint + " · " + missing.joinToString(" · ") {
                context.serviceName(it.displayKind, it.workspaceTools, it.filesOnly, it.coopOnly)
            }, onClick = register, trailing = { Chevron() })
    }
}
