package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.remote.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

@Composable
internal fun PcTerminal(target: SshTarget, close: () -> Unit, trust: ((String, String) -> Unit)? = null) {
    var attempt by remember { mutableIntStateOf(1) }
    var transcript by remember { mutableStateOf("") }
    var line by remember { mutableStateOf("") }
    val scroll = rememberScrollState()
    val context = LocalContext.current
    val paired = trust == null
    val hint = stringResource(R.string.pc_ps_paired)
    val address = "${target.user}@${target.host}:${target.port}"
    key(target, attempt) {
        var ready by remember { mutableStateOf(false) }
        var finished by remember { mutableStateOf(attempt == 0) }
        var unknown by remember { mutableStateOf<RemoteException?>(null) }
        val input = remember { Channel<String>(1) }
        fun append(s: String) { transcript = (transcript + s).takeLast(60000) }
        LaunchedEffect(Unit) {
            if (finished) return@LaunchedEffect
            try {
                withContext(Dispatchers.IO) {
                    SshConnection.powerShell(target, paired).use { ssh ->
                        ensureActive()
                        val reader = launch {
                            val stream = ssh.stdout.reader(Charsets.UTF_8)
                            val buf = CharArray(4096)
                            try {
                                while (isActive) {
                                    val n = stream.read(buf)
                                    if (n < 0) break
                                    val chunk = String(buf, 0, n)
                                    withContext(Dispatchers.Main) { append(chunk) }
                                }
                            } finally { input.close() }
                        }
                        try {
                            withContext(Dispatchers.Main) { ready = true }
                            for (cmd in input) {
                                ssh.sendPowerShell(cmd)
                            }
                        } finally { reader.cancel() }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: RemoteException) {
                if (e.kind == RemoteException.Kind.HostKeyUnknown && trust != null) unknown = e
                else if (paired && e.kind == RemoteException.Kind.Other) append(hint)
                else append("\n" + RemoteErrors.message(context, e))
            } catch (e: Exception) { append("\n" + e.message.orEmpty()) }
            finally { ready = false; finished = true }
        }
        LaunchedEffect(transcript) { scroll.scrollTo(scroll.maxValue) }
        Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
            Column(Modifier.fillMaxSize().background(Dsh.colors.bgBase).safeDrawingPadding().imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("PowerShell", style = DshType.base16m, color = Dsh.colors.labelPrimary)
                        Text(address, style = DshType.xs13, color = Dsh.colors.labelSecondary)
                    }
                    if (ready) DIcon(R.drawable.dsw_check_outline, size = 18.dp, tint = Dsh.colors.positiveInk,
                        contentDescription = stringResource(R.string.remote_state_connected))
                    else if (!finished) {
                        val connecting = stringResource(R.string.remote_state_connecting)
                        Box(Modifier.semantics { contentDescription = connecting }) { Spinner(18.dp) }
                    }
                    IconBtn(R.drawable.dsw_close_outline, close, size = 48.dp, contentDescription = stringResource(R.string.close))
                }
                if (finished && paired && transcript.isEmpty() && attempt != 0) {
                    Text(hint, style = DshType.s14, color = Dsh.colors.labelSecondary)
                }
                SelectionContainer(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
                    Text(transcript, style = DshType.mono11, color = Dsh.colors.labelPrimary)
                }
                DInput(line, { line = it }, Modifier.semantics { contentDescription = "PowerShell" }, placeholder = "PS >")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DButton(stringResource(if (finished) R.string.pc_reconnect else R.string.pc_stop), {
                        attempt = if (finished) attempt + 1 else 0
                        if (attempt > 0) transcript = ""
                    }, Modifier.weight(1f), variant = BtnVariant.Outline)
                    DButton(stringResource(R.string.pc_run), {
                        if (input.trySend(line).isSuccess) { append("\nPS > " + line + "\n"); line = "" }
                    }, Modifier.weight(1f), enabled = ready && line.isNotBlank())
                }
            }
        }
        if (trust != null) unknown?.let { e ->
            DDialog(close, stringResource(R.string.remote_trust_title), buttons = {
                DButton(stringResource(R.string.cancel), close, variant = BtnVariant.Outline)
                DButton(stringResource(R.string.remote_trust), { trust(e.presentedKey!!, e.presentedFingerprint!!) })
            }) {
                Text(stringResource(R.string.remote_trust_body, address))
                Text(e.presentedFingerprint.orEmpty(), style = DshType.mono11)
                Text(stringResource(R.string.remote_trust_check))
            }
        }
    }
}
