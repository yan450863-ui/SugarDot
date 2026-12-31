package io.github.jackwener.dsh.feature.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.EntryPointAccessors
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.NamedSwitch
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.StateDot
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.platform.adb.AdbPairingNotifier
import io.github.jackwener.dsh.core.platform.adb.LocalAdb
import io.github.jackwener.dsh.core.platform.adb.LocalAdbEntryPoint
import io.github.jackwener.dsh.core.platform.adb.LocalAdbState
import kotlinx.coroutines.launch

fun localAdbOf(context: Context): LocalAdb =
    EntryPointAccessors.fromApplication(context.applicationContext, LocalAdbEntryPoint::class.java).localAdb()

/** Short status for the card's tag and 自检. */
fun localAdbStateLabel(context: Context, s: LocalAdbState): String = when (s) {
    LocalAdbState.Unsupported -> context.getString(R.string.adb_state_unsupported)
    LocalAdbState.NotPaired -> context.getString(R.string.adb_state_not_paired)
    LocalAdbState.Off -> context.getString(R.string.adb_state_off)
    LocalAdbState.Connecting -> context.getString(R.string.adb_state_connecting)
    is LocalAdbState.Ready -> context.getString(R.string.adb_state_ready, s.uid.toString())
    is LocalAdbState.Unreachable -> context.getString(when (s.issue) {
        LocalAdbState.Issue.WirelessDebuggingOff -> R.string.adb_state_wd_off
        LocalAdbState.Issue.PairingRemoved -> R.string.adb_state_pairing_removed
        LocalAdbState.Issue.Failed -> R.string.adb_state_failed
    })
}

/** Developer options, scrolled to 无线调试 where the Settings app supports the highlight key. */
fun wirelessDebuggingIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
    .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/**
 * Wireless ADB setup for Settings and the conversation permission card: pair once with wireless debugging's
 * code (in DSH's notification while the system dialog stays open, or typed here with the port),
 * then "shell ready (uid 2000)" with 断开; a manual connect port when mDNS finds nothing.
 */
@Composable
fun LocalAdbCard(modifier: Modifier = Modifier) {
    SettingsCard(modifier) { LocalAdbControls() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalAdbControls() {
    val c = Dsh.colors
    val context = LocalContext.current
    val adb = remember { localAdbOf(context) }
    if (!adb.supported) return
    val s by adb.state.collectAsStateWithLifecycle()
    val pairing by adb.pairing.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var pairPort by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf(false) }
    var connectPort by remember { mutableStateOf("") }
    val feedback = rememberFeedback()
    val title = stringResource(R.string.adb_card_title)
    val invalidPort = manual && connectPort.isNotEmpty() && (connectPort.toIntOrNull() ?: 0) !in 1..65535
    var devUnavailable by remember { mutableStateOf(false) }
    var retrying by remember { mutableStateOf(false) }
    fun openDevOptions() {
        devUnavailable = runCatching { context.startActivity(wirelessDebuggingIntent()) }.isFailure
        if (devUnavailable) feedback.show(context.getString(R.string.settings_open_failed), error = true)
    }
    fun connectAdb() {
        val request = feedback.begin()
        val port = if (manual) connectPort.toIntOrNull() else null
        scope.launch {
            val connection = adb.connect(manualPort = port, userInitiated = true)
            if (connection != null && adb.state.value.ready) {
                manual = false
                connectPort = ""
                feedback.show(context.getString(R.string.conn_connected), request = request)
            } else feedback.show(context.getString(R.string.adb_state_failed), error = true, request = request)
        }
    }
    val needsPairing = s.needsPairing
    val failure by adb.serviceFailure.collectAsStateWithLifecycle()

    Column {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    s == LocalAdbState.Connecting || retrying -> Spinner(16.dp, c.actionInk)
                    s.ready && failure == null -> DIcon(R.drawable.dsw_check_outline, size = 18.dp,
                        tint = c.positiveInk, contentDescription = stringResource(R.string.conn_connected))
                    s is LocalAdbState.Unreachable || s.ready -> StateDot(DotKind.Warn)
                    else -> StateDot(DotKind.Idle)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(title, style = DshType.base16m, color = c.labelPrimary)
                    Text(localAdbStateLabel(context, s), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = DshType.xs13, color = when {
                            s.ready && failure == null -> c.positiveInk
                            s is LocalAdbState.Unreachable -> c.warnLabel
                            else -> c.labelSecondary
                        })
                }
                if (pairing == null && s != LocalAdbState.NotPaired && !(s == LocalAdbState.Off && manual)) {
                    NamedSwitch(title, s.pairedOn) { enable ->
                        if (enable) connectAdb() else adb.disconnect()
                    }
                }
            }
            val body = when (s) {
                is LocalAdbState.Ready -> R.string.adb_body_ready
                LocalAdbState.Off, LocalAdbState.Connecting -> null
                is LocalAdbState.Unreachable -> when ((s as LocalAdbState.Unreachable).issue) {
                    LocalAdbState.Issue.WirelessDebuggingOff -> R.string.adb_body_wd_off
                    LocalAdbState.Issue.PairingRemoved -> R.string.adb_body_pairing_removed
                    LocalAdbState.Issue.Failed -> R.string.adb_body_failed
                }
                else -> R.string.adb_body_intro
            }
            if (body != null) Text(stringResource(body), style = DshType.xs13, color = c.labelSecondary)
            if (devUnavailable && !s.ready) Text(stringResource(R.string.shz_dev_options) + " · " +
                stringResource(R.string.fr_state_unavailable), style = DshType.xs13, color = c.error)
            (s as? LocalAdbState.Unreachable)?.detail?.takeIf { (s as LocalAdbState.Unreachable).issue == LocalAdbState.Issue.Failed }
                ?.let { Text(it, style = DshType.xs13, color = c.error) }
            if (s.ready) failure?.let {
                Text(stringResource(R.string.adb_service_failed, it), style = DshType.xs13, color = c.error)
            }
            val p = pairing
            if (needsPairing || p != null) Steps()
            if (p != null) PairingForm(
                code = code, onCode = { code = it.filter(Char::isDigit).take(6) },
                port = pairPort.ifEmpty { p.port?.toString().orEmpty() }, onPort = { pairPort = it.filter(Char::isDigit).take(5) },
                found = p.port, busy = p.busy,
                error = p.error?.let { AdbPairingNotifier.failureText(context, it) },
            )
            if (manual && p == null && (s is LocalAdbState.Unreachable || s == LocalAdbState.Off)) {
                Text(stringResource(R.string.adb_connect_port_hint), style = DshType.xxs12, color = c.labelSecondary)
                val portLabel = stringResource(R.string.adb_port_label)
                DInput(connectPort, { connectPort = it.filter(Char::isDigit).take(5) }, Modifier.semantics { contentDescription = portLabel },
                    placeholder = portLabel, keyboardType = KeyboardType.Number, isError = invalidPort)
                if (invalidPort) Text(stringResource(R.string.remote_invalid_port), style = DshType.xs13, color = c.error)
            }
        }
        if (pairing != null || needsPairing || s == LocalAdbState.Off || s is LocalAdbState.Unreachable || s.ready && failure != null) {
            FlowRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val p = pairing
                when {
                    p != null -> {
                        DButton(stringResource(R.string.adb_pair_cancel), { adb.cancelPairing(); code = ""; pairPort = "" }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                        DButton(stringResource(R.string.shz_dev_options), ::openDevOptions, variant = BtnVariant.Outline, size = BtnSize.Sm)
                        val port = (pairPort.ifEmpty { p.port?.toString().orEmpty() }).toIntOrNull()
                        DButton(stringResource(R.string.adb_pair), { scope.launch { if (adb.pair(code, port)) { code = ""; pairPort = "" } } },
                            enabled = !p.busy && code.length == 6 && port != null && port in 1..65535, size = BtnSize.Sm)
                    }
                    s == LocalAdbState.NotPaired -> DButton(stringResource(R.string.adb_pair_start), { adb.startPairing(); openDevOptions() }, size = BtnSize.Sm)
                    s.ready && failure != null -> DButton(stringResource(R.string.adb_retry), {
                        retrying = true
                        scope.launch {
                            runCatching { adb.shellService() }.onFailure {
                                if (it !is kotlinx.coroutines.CancellationException) feedback.show(context.getString(R.string.settings_service_failed), error = true)
                            }
                            retrying = false
                        }
                    }, size = BtnSize.Sm, enabled = !retrying)
                    else -> { // Off / Unreachable
                        if (needsPairing)
                            DButton(stringResource(R.string.adb_repair), { adb.startPairing(); openDevOptions() }, size = BtnSize.Sm)
                        else {
                            if (!manual) DButton(stringResource(R.string.adb_manual_port), { manual = true }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                            DButton(stringResource(R.string.shz_dev_options), ::openDevOptions, variant = BtnVariant.Outline, size = BtnSize.Sm)
                            if (manual || s != LocalAdbState.Off) DButton(stringResource(R.string.adb_connect), ::connectAdb,
                                size = BtnSize.Sm, enabled = !invalidPort)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.Steps() {
    val c = Dsh.colors
    listOf(R.string.adb_step1, R.string.adb_step2, R.string.adb_step3).forEachIndexed { i, step ->
        Row(verticalAlignment = Alignment.Top) {
            Text("${i + 1}", Modifier.width(16.dp), style = DshType.xs13m, color = c.labelSecondary)
            Text(stringResource(step), style = DshType.xs13, color = c.labelSecondary)
        }
    }
}

@Composable
private fun ColumnScope.PairingForm(code: String, onCode: (String) -> Unit, port: String, onPort: (String) -> Unit, found: Int?, busy: Boolean, error: String?) {
    val c = Dsh.colors
    Text(if (found != null) stringResource(R.string.adb_pair_found, found) else stringResource(R.string.adb_pair_waiting),
        style = DshType.xxs12, color = c.labelSecondary)
    val codeLabel = stringResource(R.string.adb_pair_code_hint)
    val portLabel = stringResource(R.string.adb_port_label)
    val invalid = port.isNotEmpty() && (port.toIntOrNull() ?: 0) !in 1..65535
    val codeField: @Composable () -> Unit = {
        DInput(code, onCode, Modifier.semantics { contentDescription = codeLabel }, placeholder = codeLabel,
            keyboardType = KeyboardType.Number, enabled = !busy)
    }
    val portField: @Composable () -> Unit = {
        DInput(port, onPort, Modifier.semantics { contentDescription = portLabel }, placeholder = portLabel,
            keyboardType = KeyboardType.Number, enabled = !busy, isError = invalid)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < (260 * LocalDensity.current.fontScale).dp) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { codeField(); portField() }
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(.6f)) { codeField() }
            Box(Modifier.weight(.4f)) { portField() }
        }
    }
    if (invalid) Text(stringResource(R.string.remote_invalid_port), style = DshType.xs13, color = c.error)
    if (busy) Text(stringResource(R.string.adb_pair_busy), style = DshType.xs13, color = c.labelSecondary)
    error?.let { Text(stringResource(R.string.adb_pair_failed, it), style = DshType.xs13, color = c.error) }
}
