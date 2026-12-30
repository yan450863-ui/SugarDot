package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.remote.DesktopPermissions

// Do not map an unknown desktop policy to the phone's default permission.
internal fun DesktopPermissions.presets(): List<PermissionPreset> = PermissionPreset.entries.filter { it.id in options }

@Composable
internal fun DesktopPolicyNote(policy: DesktopPermissions) {
    val applied = PermissionPreset.entries.firstOrNull { it.id == policy.applied }
    val note = when {
        !policy.persistent && policy.current == PermissionPreset.Full.id -> stringResource(R.string.desktop_full_once)
        applied == null -> stringResource(R.string.desktop_phone_policy)
        policy.current != applied.id -> stringResource(R.string.desktop_next_policy,
            stringResource(if (applied == PermissionPreset.Ask) R.string.desktop_project_write else sugarPermissionLabel(applied)))
        else -> return
    }
    Text(note, Modifier.padding(10.dp), style = DshType.xs13, color = workMuted)
}

@Composable
internal fun DesktopControls(session: DesktopSummary, change: ((PermissionPreset) -> Unit)?) {
    val policy = session.permissions
    val preset = PermissionPreset.entries.firstOrNull { it.id == policy?.current }
    val meter = session.desktopMeter()?.takeIf { it.window > 0 }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (policy != null && preset != null) key(policy, session.running) {
            var page by remember { mutableStateOf<HeaderPage?>(null) }
            val canChange = (policy.writable || policy.requestAccess) && !session.running && change != null
            Box {
                HeaderStatus(stringResource(if (policy.codex) R.string.desktop_phone_access_label else R.string.sugar_current_permission,
                    stringResource(if (policy.codex && preset == PermissionPreset.Ask) R.string.desktop_project_write else sugarPermissionLabel(preset))),
                    { page = HeaderPage.Permission }) { SugarShield(preset) }
                DMenu(page != null, { page = null }, Modifier.width(296.dp)) {
                    SessionControlCard(page ?: HeaderPage.Permission, preset, { if (canChange) change(it) },
                        false, null, meter ?: ContextMeter(0, 0), "", { page = it }, { page = null },
                        choices = if (policy.codex || canChange) policy.presets() else listOf(preset), writable = canChange, desktop = true, codex = policy.codex, directPolicy = policy.persistent, requestAccess = policy.requestAccess)
                    if (policy.codex && page == HeaderPage.Permission) DesktopPolicyNote(policy)
                    else if (!policy.writable || session.running) Text(stringResource(if (session.running) R.string.desktop_busy
                        else R.string.desktop_control_locked), Modifier.padding(10.dp), style = DshType.xs13, color = workMuted)
                }
            }
        }
        if (meter != null) {
            var open by remember { mutableStateOf(false) }
            val model = session.selected
            val label = model?.let { it.providerName.ifBlank { it.provider } + " · " + it.name.ifBlank { it.model } }
                ?: stringResource(R.string.sd_context)
            Box {
                HeaderStatus(stringResource(R.string.sugar_context_percent, meter.percent), { open = true }) {
                    SugarContextRing(meter.fraction, meter.percent, 21.dp)
                }
                DMenu(open, { open = false }, Modifier.width(296.dp)) {
                    SessionControlCard(HeaderPage.Context, null, {}, false, null, meter, label, {}, { open = false },
                        approximate = session.metrics?.estimated == true)
                    Text(stringResource(R.string.header_remaining, Fmt.tokens((meter.window - meter.tokens).coerceAtLeast(0L))),
                        Modifier.padding(horizontal = 10.dp), style = DshType.xs13, color = workMuted)
                }
            }
        }
    }
}
