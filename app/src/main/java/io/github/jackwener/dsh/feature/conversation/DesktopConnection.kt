package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.KeyValue
import io.github.jackwener.dsh.core.network.NetworkDiagnosis
import io.github.jackwener.dsh.core.remote.*
import io.github.jackwener.dsh.feature.settings.*

@Composable
internal fun DesktopConnection(host: RemoteHost, state: RemoteState, modifier: Modifier, action: @Composable () -> Unit) {
    val failure = (state as? RemoteState.Failed)?.error
    var last by remember(host.id) { mutableStateOf<RemoteException?>(null) }
    LaunchedEffect(state) {
        if (state !is RemoteState.Connecting) last = failure
    }
    val error = (failure ?: last.takeIf { state is RemoteState.Connecting })
        ?.takeIf { host.desktopBridge && it.kind.transientLinkError() }
    val title = if (error == null || state is RemoteState.Connecting) host.remoteSummary(state)
        else host.trustLabel() + " · " + stringResource(R.string.remote_state_failed)
    DesktopEmpty(title, modifier) {
        if (error != null) {
            val app = LocalContext.current.applicationContext
            var network by remember { mutableStateOf(NetworkDiagnosis.snapshot(app)) }
            LifecycleResumeEffect(error) {
                network = NetworkDiagnosis.snapshot(app)
                onPauseOrDispose {}
            }
            RemoteFailureCard(error, network.vpn, network.systemProxy, network.appProcessProxy)
        }
        action()
    }
}

@Composable
internal fun RemoteFailureCard(error: RemoteException, vpn: NetworkDiagnosis.Vpn, proxy: NetworkDiagnosis.ProxyConfig,
                               processProxy: NetworkDiagnosis.Presence) {
    val relayResponded = error.relayAddress != null && error.kind == RemoteException.Kind.Unreachable
    val reason = when (error.kind) {
        RemoteException.Kind.Offline -> R.string.remote_err_offline
        RemoteException.Kind.RelayNetwork -> R.string.remote_relay_unreachable
        RemoteException.Kind.Dns -> R.string.network_diagnosis_error_dns
        RemoteException.Kind.Timeout -> R.string.remote_link_timeout
        RemoteException.Kind.Refused -> R.string.net_refused
        RemoteException.Kind.Disconnected -> R.string.remote_state_lost
        else -> if (relayResponded) R.string.remote_relay_no_desktop else R.string.network_diagnosis_error_connect
    }
    val hasProxy = vpn == NetworkDiagnosis.Vpn.Active || proxy == NetworkDiagnosis.ProxyConfig.Manual ||
        proxy == NetworkDiagnosis.ProxyConfig.Pac || processProxy == NetworkDiagnosis.Presence.Present
    val hint = when {
        error.kind == RemoteException.Kind.Offline -> null
        error.kind == RemoteException.Kind.Refused || relayResponded -> R.string.remote_check_desktop
        hasProxy -> R.string.remote_global_proxy_hint
        error.kind == RemoteException.Kind.RelayNetwork -> R.string.remote_check_network
        else -> R.string.remote_dsh_check_address
    }
    CardSurface(modifier = Modifier.widthIn(max = 360.dp).animateContentSize().semantics { liveRegion = LiveRegionMode.Polite }) {
        KeyValue(stringResource(R.string.remote_last_failure), stringResource(reason))
        error.relayAddress?.let {
            KeyValue(stringResource(R.string.phone_screen_connections), stringResource(
                if (it == RelayAddress.Fallback) R.string.remote_route_fallback else R.string.remote_route_relay))
        }
        KeyValue(stringResource(R.string.remote_phone_network), stringResource(vpnLabel(vpn)))
        KeyValue(stringResource(R.string.remote_system_proxy), stringResource(systemProxyLabel(proxy)))
        if (processProxy == NetworkDiagnosis.Presence.Present) {
            KeyValue(stringResource(R.string.remote_app_proxy), stringResource(R.string.network_diagnosis_present))
        }
        if (hint != null) Text(stringResource(hint), style = DshType.s14m, color = Dsh.colors.labelPrimary)
    }
}
