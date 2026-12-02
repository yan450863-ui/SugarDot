package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.network.NetworkDiagnosis
import kotlinx.coroutines.launch

@Composable
internal fun NetworkDiagnosisSection() {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var snapshot by remember(app) { mutableStateOf(NetworkDiagnosis.snapshot(app)) }
    var result by remember { mutableStateOf<NetworkDiagnosis.Result?>(null) }
    var checking by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(NetworkDiagnosis.Mode.Inherit) }
    var choosingMode by remember { mutableStateOf(false) }
    LifecycleResumeEffect(app) {
        snapshot = NetworkDiagnosis.snapshot(app)
        onPauseOrDispose {}
    }

    val status = result?.status
    val error = result?.error
    val resultLabel = when {
        checking -> stringResource(R.string.network_diagnosis_checking)
        status != null -> stringResource(R.string.network_diagnosis_status, status)
        error != null -> stringResource(errorLabel(error))
        else -> stringResource(R.string.network_diagnosis_not_tested)
    }
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.network_diagnosis_android), style = DshType.base16m, color = Dsh.colors.labelPrimary)
            Text(resultLabel, style = DshType.s14, color = if (error != null) Dsh.colors.error else Dsh.colors.labelSecondary)
        }
        Box {
            SettingsRow(stringResource(R.string.network_diagnosis_requested), stringResource(modeLabel(mode)),
                onClick = if (checking) null else ({ choosingMode = true }),
                trailing = { DIcon(R.drawable.dsw_chevrons_up_down_outline, size = 14.dp) })
            DMenu(choosingMode, { choosingMode = false }) {
                NetworkDiagnosis.Mode.entries.forEach { choice ->
                    MenuItem(stringResource(modeLabel(choice)), {
                        choosingMode = false
                        if (mode != choice) {
                            mode = choice
                            result = null
                        }
                    }, selected = mode == choice)
                }
            }
        }
        if (mode == NetworkDiagnosis.Mode.NoAppProxy) {
            SettingsRow(stringResource(R.string.network_diagnosis_system_route), stringResource(R.string.network_diagnosis_no_bypass))
        }
        result?.let { check ->
            SettingsRow(stringResource(R.string.network_diagnosis_observed), stringResource(when (check.route) {
                NetworkDiagnosis.Route.ExplicitProxy -> R.string.network_diagnosis_explicit
                NetworkDiagnosis.Route.NoExplicitProxy -> R.string.network_diagnosis_no_explicit
                NetworkDiagnosis.Route.Unknown -> R.string.network_diagnosis_unknown
            }), divider = false)
        }
        SettingsRow(stringResource(R.string.network_diagnosis_endpoint), NetworkDiagnosis.ENDPOINT, divider = false)
        Box(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
            DButton(stringResource(if (checking) R.string.network_diagnosis_checking else R.string.network_diagnosis_run), {
                checking = true
                result = null
                snapshot = NetworkDiagnosis.snapshot(app)
                val requested = mode
                scope.launch {
                    try { result = NetworkDiagnosis.checkAndroid(app, requested) } finally { checking = false }
                }
            }, Modifier.fillMaxWidth(), enabled = !checking, icon = R.drawable.dsw_refresh_outline)
        }
    }
    val vpn = stringResource(when (snapshot.vpn) {
        NetworkDiagnosis.Vpn.Active -> R.string.network_diagnosis_vpn_active
        NetworkDiagnosis.Vpn.NotDetected -> R.string.network_diagnosis_vpn_not_detected
        NetworkDiagnosis.Vpn.Unknown -> R.string.network_diagnosis_unknown
    })
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FunctionSettingsGroup(stringResource(R.string.network_diagnosis_configuration), vpn, R.drawable.dsw_settings_outline) {
            SettingsRow(stringResource(R.string.network_diagnosis_vpn), vpn, divider = false)
            SettingsRow(stringResource(R.string.network_diagnosis_system_proxy), stringResource(when (snapshot.systemProxy) {
                NetworkDiagnosis.ProxyConfig.Manual -> R.string.network_diagnosis_manual_proxy
                NetworkDiagnosis.ProxyConfig.Pac -> R.string.network_diagnosis_pac
                NetworkDiagnosis.ProxyConfig.Absent -> R.string.network_diagnosis_absent
                NetworkDiagnosis.ProxyConfig.Unknown -> R.string.network_diagnosis_unknown
            }))
            SettingsRow(stringResource(R.string.network_diagnosis_app_proxy), stringResource(presenceLabel(snapshot.appProcessProxy)))
        }
        FunctionSettingsGroup(stringResource(R.string.network_diagnosis_other_clients),
            stringResource(R.string.network_diagnosis_client_unchecked), R.drawable.dsw_info_outline) {
            SettingsRow(stringResource(R.string.network_diagnosis_webview), stringResource(R.string.network_diagnosis_client_unchecked), divider = false)
            SettingsRow(stringResource(R.string.network_diagnosis_linux), stringResource(R.string.network_diagnosis_client_unchecked))
            SettingsRow(stringResource(R.string.network_diagnosis_linux_proxy), stringResource(presenceLabel(snapshot.linuxProxy)))
        }
    }
}

private fun presenceLabel(presence: NetworkDiagnosis.Presence) = when (presence) {
    NetworkDiagnosis.Presence.Present -> R.string.network_diagnosis_present
    NetworkDiagnosis.Presence.Absent -> R.string.network_diagnosis_absent
    NetworkDiagnosis.Presence.Unknown -> R.string.network_diagnosis_unknown
}

private fun modeLabel(mode: NetworkDiagnosis.Mode) = when (mode) {
    NetworkDiagnosis.Mode.Inherit -> R.string.network_diagnosis_inherit
    NetworkDiagnosis.Mode.NoAppProxy -> R.string.network_diagnosis_no_app_proxy
    NetworkDiagnosis.Mode.RequireAppProxy -> R.string.network_diagnosis_require_proxy
}

private fun errorLabel(error: NetworkDiagnosis.Error) = when (error) {
    NetworkDiagnosis.Error.Timeout -> R.string.network_diagnosis_error_timeout
    NetworkDiagnosis.Error.Dns -> R.string.network_diagnosis_error_dns
    NetworkDiagnosis.Error.Tls -> R.string.network_diagnosis_error_tls
    NetworkDiagnosis.Error.Connection -> R.string.network_diagnosis_error_connect
    NetworkDiagnosis.Error.Unavailable -> R.string.network_diagnosis_error_unavailable
    NetworkDiagnosis.Error.ProxyUnavailable -> R.string.network_diagnosis_proxy_unavailable
    NetworkDiagnosis.Error.Other -> R.string.network_diagnosis_error_other
}
