package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.designsystem.switchChange
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DCheckbox
import io.github.jackwener.dsh.core.designsystem.NamedSwitch
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.RiskConfirmDialog
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.SettingsRowIcon
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.StateDot
import io.github.jackwener.dsh.core.provider.DEFAULT_DEEPSEEK_MODEL
import io.github.jackwener.dsh.core.remote.RemoteAddress
import io.github.jackwener.dsh.core.remote.RelayAddress
import io.github.jackwener.dsh.core.remote.RemoteAuth
import io.github.jackwener.dsh.core.remote.RemoteEngines
import io.github.jackwener.dsh.core.remote.RemoteEnv
import io.github.jackwener.dsh.core.remote.RemoteErrors
import io.github.jackwener.dsh.core.remote.RemoteException
import io.github.jackwener.dsh.core.remote.RemoteHost
import io.github.jackwener.dsh.core.remote.RemoteHostStore
import io.github.jackwener.dsh.core.remote.DshWeb
import io.github.jackwener.dsh.core.remote.WebInvite
import io.github.jackwener.dsh.core.remote.RemoteKind
import io.github.jackwener.dsh.core.remote.RemotePairing
import com.journeyapps.barcodescanner.ScanContract
import kotlinx.coroutines.CancellationException
import io.github.jackwener.dsh.core.remote.RemoteSecrets
import io.github.jackwener.dsh.core.remote.RemoteState
import io.github.jackwener.dsh.core.remote.SshTarget
import io.github.jackwener.dsh.core.session.SessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** 测试连接 in the host editor. */
sealed interface RemoteTest {
    data object Running : RemoteTest
    data class Ok(val cwd: String) : RemoteTest
    data class Failed(val message: String, val kind: RemoteException.Kind) : RemoteTest
    /** The server presented a host key the entry does not trust yet ([previous] null) or a different one. */
    data class Trust(val keyLine: String, val fingerprint: String, val previous: String?) : RemoteTest
}

/** The editor's fields; secrets left empty keep the stored ones. */
data class RemoteDraft(
    val name: String, val host: String, val port: String, val user: String, val auth: RemoteAuth,
    val password: String, val privateKey: String, val passphrase: String,
    val workdir: String, val command: String, val provider: String, val model: String, val shareApiKey: Boolean, val env: String,
    val hostKey: String?, val hostKeyFingerprint: String?,
    val coopTrusted: Boolean,
)

@HiltViewModel
class RemoteViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: RemoteHostStore,
    private val remotes: RemoteEngines,
    private val sessions: SessionStore,
) : ViewModel() {
    val hosts: StateFlow<List<RemoteHost>> = store.hosts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val workspace: StateFlow<String?> = store.workspace.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val states: StateFlow<Map<String, RemoteState>> = remotes.states

    fun newId() = store.newId()
    internal suspend fun knownComputer(codes: List<RemotePairing>) =
        store.all().filter { h -> codes.any { it.matches(h) } }.minByOrNull { it.coopTrusted }
    internal suspend fun pair(code: RemotePairing, trustNew: Boolean, known: RemoteHost?): String {
        val existing = store.all().firstOrNull(code::matches)
        val (paired, secrets) = code.exchange(existing?.id ?: newId(), existing, existing?.let { store.secret(it, RemoteHost.Secret.Password) })
        val prior = if (paired.deviceGroup.isNotBlank()) known ?: existing else existing
        val host = paired.copy(coopTrusted = prior?.coopTrusted ?: trustNew, coopIdentity = prior?.peerIdentity.orEmpty(),
            relayEnabled = existing?.relayEnabled ?: prior?.relayEnabled ?: paired.relayEnabled)
        if (host == existing && secrets.password == null && secrets.relay == null) return host.id
        if (existing != null) {
            if (existing.filesOnly) remotes.lanFiles.forgetHost(existing.id) else sessions.stopRemote(existing.id)
        }
        store.save(host, if (secrets.password == null) secrets else secrets.copy(env = "", privateKey = "", passphrase = ""))
        return host.id
    }
    internal fun setRelayEnabled(ids: Set<String>, enabled: Boolean, done: (Boolean) -> Unit) = updateHost(done) {
        store.setRelayEnabled(ids, enabled)
        if (!enabled) ids.forEach { id ->
            val state = states.value[id]
            if (state is RemoteState.Connecting || state is RemoteState.Connected && state.relayed) disconnect(id)
        }
    }
    internal suspend fun pairWeb(invite: WebInvite, trustNew: Boolean): String {
        val address = invite.root.toString()
        val web = DshWeb.pair(invite)
        try {
            val existing = store.all().firstOrNull { it.webHost && it.webRoot == address }
            val host = existing ?: RemoteHost(newId(), "DSH Web · " + address.substringAfter("://").removeSuffix("/"),
                invite.root.host, invite.root.port, user = "", shareApiKey = false, kind = RemoteKind.DshWeb, webRoot = address, coopTrusted = trustNew)
            if (existing != null) remotes.reset(existing.id)
            store.saveWeb(host, web)
            return host.id
        } finally { web.close() }
    }
    fun reconnectWeb(id: String) { remotes.engine(id).connect() }
    fun disconnect(id: String) { remotes.disconnect(id) }
    fun trust(host: RemoteHost, enabled: Boolean) = viewModelScope.launch { store.setCoopTrusted(host.id, enabled) }
    fun keepAlive(host: RemoteHost, enabled: Boolean) = viewModelScope.launch {
        store.setKeepAlive(host.id, enabled)
        remotes.existing(host.id)?.backgroundMode(enabled)
    }
    fun pairedTarget(host: RemoteHost) = store.target(host)
    fun storedEnv(host: RemoteHost): String = store.secret(host, RemoteHost.Secret.Env).orEmpty()
    fun hasSecret(host: RemoteHost, kind: RemoteHost.Secret) = store.secret(host, kind) != null

    /** Why [d] cannot be saved or tested (a string resource), or null. */
    fun invalid(d: RemoteDraft, existing: RemoteHost?): Int? = when {
        !RemoteAddress.valid(d.host) -> R.string.remote_invalid_host
        d.port.toIntOrNull()?.takeIf { it in 1..65535 } == null -> R.string.remote_invalid_port
        d.user.isBlank() || d.user.any { it.isWhitespace() } -> R.string.remote_invalid_user
        d.auth == RemoteAuth.Password && d.password.isEmpty() && existing?.let { hasSecret(it, RemoteHost.Secret.Password) } != true -> R.string.remote_need_password
        d.auth == RemoteAuth.Key && d.privateKey.isBlank() && existing?.let { hasSecret(it, RemoteHost.Secret.Key) } != true -> R.string.remote_need_key
        RemoteEnv.parse(d.env).isFailure -> R.string.remote_invalid_env
        else -> null
    }

    private fun host(id: String, d: RemoteDraft) = RemoteHost(
        id = id, name = d.name.trim().ifBlank { RemoteAddress.normalize(d.host) }, host = d.host.trim(), port = d.port.toInt(), user = d.user.trim(),
        auth = d.auth, workdir = d.workdir.trim(), dshCommand = d.command.trim().ifBlank { RemoteHost.DEFAULT_COMMAND },
        provider = d.provider.trim().ifBlank { RemoteHost.DEFAULT_PROVIDER }, model = d.model.trim().ifBlank { DEFAULT_DEEPSEEK_MODEL },
        shareApiKey = d.shareApiKey, hostKey = d.hostKey, hostKeyFingerprint = d.hostKeyFingerprint,
        coopTrusted = d.coopTrusted,
    )

    fun sshTarget(id: String, d: RemoteDraft, existing: RemoteHost?): SshTarget {
        val h = host(id, d)
        val stored = existing?.takeIf { it.host == h.host && it.port == h.port && it.user == h.user }
        fun pick(v: String, kind: RemoteHost.Secret) = v.ifEmpty { stored?.let { store.secret(it, kind) } }
        return SshTarget(h.host, h.port, h.user,
            password = if (h.auth == RemoteAuth.Password) pick(d.password, RemoteHost.Secret.Password) else null,
            privateKey = if (h.auth == RemoteAuth.Key) pick(d.privateKey, RemoteHost.Secret.Key) else null,
            passphrase = if (h.auth == RemoteAuth.Key) pick(d.passphrase, RemoteHost.Secret.Passphrase) else null,
            trustedHostKey = h.hostKey)
    }

    /** Connect, start dsh and `initialize` with the draft (stored secrets fill empty fields); nothing is saved. */
    suspend fun test(id: String, d: RemoteDraft, existing: RemoteHost?): RemoteTest {
        val h = host(id, d)
        val target = sshTarget(id, d, existing)
        val launch = store.launch(h, draftEnv = d.env)
        return try {
            RemoteTest.Ok(remotes.test(target, launch))
        } catch (e: RemoteException) {
            when (e.kind) {
                RemoteException.Kind.HostKeyUnknown, RemoteException.Kind.HostKeyChanged ->
                    RemoteTest.Trust(e.presentedKey!!, e.presentedFingerprint!!, if (e.kind == RemoteException.Kind.HostKeyChanged) h.hostKeyFingerprint else null)
                else -> RemoteTest.Failed(RemoteErrors.message(context, e), e.kind)
            }
        }
    }

    private fun updateHost(done: (Boolean) -> Unit, write: suspend () -> Unit) = viewModelScope.launch {
        try {
            write()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { done(false); return@launch }
        done(true)
    }

    fun save(id: String, d: RemoteDraft, existing: RemoteHost?, done: (Boolean) -> Unit) = updateHost(done) {
        val draftHost = host(id, d)
        val sameTarget = existing != null && existing.host == draftHost.host && existing.port == draftHost.port && existing.user == draftHost.user
        val h = if (sameTarget && existing != null) draftHost.copy(kind = existing.displayKind, keepAlive = existing.keepAlive,
            deviceGroup = existing.deviceGroup, relayEnabled = existing.relayEnabled, coopIdentity = existing.coopIdentity,
            lastProject = existing.lastProject.takeIf { existing.workdir == draftHost.workdir }.orEmpty()) else draftHost
        store.save(h, RemoteSecrets(
            password = if (d.auth == RemoteAuth.Password) d.password.ifEmpty { null } else "",
            privateKey = if (d.auth == RemoteAuth.Key) d.privateKey.ifBlank { null } else "",
            passphrase = if (d.auth == RemoteAuth.Key) d.passphrase.ifEmpty { if (d.privateKey.isNotBlank()) "" else null } else "",
            env = d.env.trim(),
        ))
        // A live link runs on the old values: the next message connects with the new ones.
        if (existing != null && (existing.copy(name = h.name, kind = h.kind) != h || d.password.isNotEmpty() ||
            d.privateKey.isNotBlank() || d.passphrase.isNotEmpty())) sessions.stopRemote(id)
    }

    /** Removes the entry, its secrets and its conversations on this phone (the computer keeps its dsh sessions). */
    fun delete(id: String, done: (Boolean) -> Unit) = updateHost(done) {
        if (store.get(id)?.filesOnly == true) remotes.lanFiles.forgetHost(id) else {
            sessions.stopRemote(id)
            sessions.deleteHostConversations(id)
        }
        store.delete(id)
    }

    /** A private key file picked with the system picker (≤ 64 KB of text). */
    suspend fun readKey(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.openInputStream(uri)?.use { String(it.readNBytes(65536)) } }.getOrNull()
    }
}

/** 设置 → 远程主机: the workspace, the hosts, adding one. */
@Composable
fun RemoteSection(vm: RemoteViewModel, onSwitchWorkspace: (String?) -> Unit, onHost: (String?) -> Unit) {
    val c = Dsh.colors
    val hosts by vm.hosts.collectAsStateWithLifecycle()
    val workspace by vm.workspace.collectAsStateWithLifecycle()
    val states by vm.states.collectAsStateWithLifecycle()
    workspace?.let { id -> ConnectionFeedback(id, states[id] ?: RemoteState.Idle, hosts.any { it.id == id && it.desktopBridge }) }
    SettingsGroupTitle(stringResource(R.string.remote_workspace))
    SettingsCard {
        SettingsRow(stringResource(R.string.remote_this_phone), divider = false,
            onClick = { onSwitchWorkspace(null) }, leading = { SettingsRowIcon(R.drawable.sugar_tetrahedron) },
            trailing = { if (workspace == null) DIcon(R.drawable.dsw_check_outline,
                Modifier.semantics { selected = true }, size = 17.dp, tint = c.positiveInk) })
        hosts.filter { it.webHost || it.displayKind == RemoteKind.Ssh }.forEach { h ->
            val state = states[h.id] ?: RemoteState.Idle
            val toggle = h.primaryAction(state, workspace)
            SettingsRow(h.displayName, h.remoteSummary(state), onClick = {
                if (toggle != null) vm.disconnect(h.id) else onSwitchWorkspace(h.id)
            },
                leading = { SettingsRowIcon(h.remoteIcon) }, trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (workspace == h.id) RemoteStateDot(state)
                        if (toggle != null) Text(stringResource(toggle), Modifier.widthIn(max = 80.dp),
                            style = DshType.xs13, color = c.actionInk)
                        IconBtn(R.drawable.dsw_settings_outline, { onHost(h.id) }, size = 48.dp, iconSize = 20.dp,
                            contentDescription = h.displayName + " · " + stringResource(R.string.remote_host_settings))
                    }
                })
        }
    }
    var registering by rememberSaveable { mutableStateOf(false) }
    val computers = hosts.filter { it.desktopBridge || it.filesOnly }
        .groupBy { it.computerKey }
    computers.forEach { (key, services) ->
        androidx.compose.runtime.key(key) {
            RemoteComputerCard(vm, services, workspace, states, onSwitchWorkspace, onHost) { registering = true }
        }
    }
    SettingsCard(Modifier.padding(top = 12.dp)) {
        ConnectComputer(vm, { onHost(null) }, registering, { registering = false }, onSwitchWorkspace)
    }
}

internal fun RemoteHost.primaryAction(state: RemoteState, selected: String?): Int? = when {
    state is RemoteState.Connecting -> R.string.remote_cancel_connect
    state is RemoteState.Connected && selected == id -> R.string.remote_disconnect
    else -> null
}

@Composable
internal fun ConnectComputer(
    vm: RemoteViewModel, ssh: () -> Unit, registering: Boolean = false, onClose: () -> Unit = {},
    onSwitch: (String) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val close = { open = false; onClose() }
    SettingsRow(stringResource(R.string.remote_connect_computer), stringResource(R.string.remote_intro),
        divider = false, onClick = { open = true }, leading = { SettingsRowIcon(R.drawable.dsw_plus_outline) })
    if (open || registering) ConnectComputerDialog(vm, registering, close, ssh, onSwitch)
}

@Composable
private fun ConnectComputerDialog(vm: RemoteViewModel, registering: Boolean, close: () -> Unit,
    ssh: () -> Unit = {}, onSwitch: (String) -> Unit = {}) {
    val feedback = rememberFeedback()
    DDialog(close, stringResource(if (registering) R.string.device_register else R.string.remote_connect_computer), buttons = {
        DButton(stringResource(R.string.close), close, variant = BtnVariant.Ghost)
    }) {
        if (registering) Text(stringResource(R.string.device_register_hint), style = DshType.xs13)
        SettingsCard {
            PairDesktopRow(vm, false, registering = registering, report = { message, failed -> feedback.show(message, error = failed) }) { id ->
                close()
                onSwitch(id)
            }
            if (!registering) SettingsRow(stringResource(R.string.remote_add), stringResource(R.string.remote_ssh_hint),
                onClick = { close(); ssh() }, dividerInset = 62.dp, leading = { SettingsRowIcon(R.drawable.dsw_plus_outline) })
        }
    }
}

@Composable
private fun PairDesktopRow(
    vm: RemoteViewModel, divider: Boolean, webHost: RemoteHost? = null, registering: Boolean = false,
    report: (String, Boolean) -> Unit = { _, _ -> }, onSwitch: (String) -> Unit,
) {
    var trustNew by rememberSaveable { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    val feedback = rememberFeedback()
    val context = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }
    var pairing by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var pending by remember { mutableStateOf<WebInvite?>(null) }
    fun pair(codes: List<RemotePairing>) {
        val previous = vm.workspace.value
        pairing = scope.launch {
            val paired = mutableListOf<Pair<RemotePairing, String>>()
            val failed = mutableListOf<Pair<String, String>>()
            try {
                val known = vm.knownComputer(codes)
                for (code in codes) {
                    try {
                        paired += code to vm.pair(code, trustNew, known)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        val reason = when {
                            failure !is RemoteException -> context.getString(R.string.remote_scan_failed)
                            failure.kind == RemoteException.Kind.Auth -> context.getString(R.string.remote_scan_expired)
                            else -> RemoteErrors.message(context, failure)
                        }
                        failed += code.serviceName(context) to reason
                    }
                }
                error = failed.takeIf { it.isNotEmpty() }?.joinToString("\n") { (name, reason) -> "$name · $reason" }
                if (paired.isEmpty()) return@launch
                val agents = paired.filterNot { (code, _) -> code.coopOnly || code.filesOnly }
                val target = agents.firstOrNull { it.second == previous }
                    ?: agents.firstOrNull { it.first.kind == RemoteKind.DshNext } ?: agents.firstOrNull()
                val names = paired.joinToString(" · ") { it.first.serviceName(context) }
                val message = if (failed.isEmpty()) context.getString(R.string.device_paired, names)
                    else context.getString(R.string.device_partial, names, failed.joinToString(" · ") { it.first })
                if (target != null) {
                    report(message, failed.isNotEmpty())
                    onSwitch(target.second)
                } else {
                    feedback.show(message, error = failed.isNotEmpty())
                }
            } finally {
                pairing = null
            }
        }
    }
    fun connect(text: String) {
        if (pairing != null || pending != null) return
        error = null
        val invite = WebInvite.parse(text)
        if (!registering && invite != null && (webHost == null || webHost.webRoot == invite.root.toString())) {
            pending = invite
            return
        }
        if (webHost != null || text.trimStart().startsWith("http", true)) {
            error = context.getString(R.string.remote_web_invalid)
            return
        }
        val codes = runCatching { RemotePairing.parseScan(text) }.getOrNull()
        if (codes == null) {
            error = context.getString(R.string.remote_scan_prompt)
            return
        }
        pair(codes)
    }
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { connect(it) }
        if (result.originalIntent?.getBooleanExtra("MISSING_CAMERA_PERMISSION", false) == true)
            error = context.getString(R.string.remote_scan_camera)
    }
    val image = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null || uri.scheme != "content" || pairing != null) return@rememberLauncherForActivityResult
        pairing = scope.launch {
            val text = try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val bytes = input.readNBytes(8 * 1024 * 1024 + 1)
                        if (bytes.size > 8 * 1024 * 1024) null else readPairingImage(bytes)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            finally { pairing = null }
            if (text == null) error = context.getString(R.string.remote_scan_prompt) else connect(text)
        }
    }
    SettingsRow(stringResource(if (pairing != null) R.string.remote_state_connecting else R.string.remote_scan), error, divider = divider, dividerInset = 62.dp,
        leading = { SettingsRowIcon(R.drawable.sugar_camera) }, trailing = {
            if (pairing != null) DButton(stringResource(R.string.remote_cancel_connect), { pairing?.cancel() }, size = BtnSize.Sm, variant = BtnVariant.Outline)
            else androidx.compose.material3.IconButton({ error = null; image.launch("image/*") }) {
                androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.sugar_gallery),
                    stringResource(R.string.remote_scan_picture),Modifier.height(22.dp),
                    colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Dsh.colors.labelSecondary))
            }
        }, onClick = if (pairing != null) null else ({
            error = null
            scan.launch(qrScanOptions(context.getString(if (registering) R.string.device_register else R.string.remote_scan_prompt)))
        }))
    if (!registering) SettingsRow(stringResource(R.string.remote_web_paste), stringResource(R.string.remote_web_link_hint),
        dividerInset = 62.dp, leading = { SettingsRowIcon(R.drawable.sugar_desktop) },
        onClick = if (pairing != null) null else ({
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val text = runCatching { clipboard.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull().orEmpty()
            connect(text)
        }))
    if (webHost == null && !registering) HostTrustCheck(trustNew, pairing == null, newHost = true) { trustNew = it }
    pending?.let { invite ->
        DDialog({ pending = null }, stringResource(R.string.remote_web_connect), buttons = {
            DButton(stringResource(R.string.cancel), { pending = null }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.remote_web_continue), {
                if (pending === invite && pairing == null) {
                    pending = null
                    pairing = scope.launch {
                        try { onSwitch(vm.pairWeb(invite, trustNew)) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            error = context.getString(when {
                                e is io.github.jackwener.dsh.core.remote.DesktopFailure && e.reason == "locked" -> R.string.remote_web_pair_again
                                e is javax.net.ssl.SSLException -> R.string.remote_web_tls
                                else -> R.string.remote_web_pair_failed
                            })
                        } finally { pairing = null }
                    }
                }
            })
        }) {
            Text(invite.root.toString(), style = DshType.s14m, color = Dsh.colors.labelPrimary)
            if (!invite.root.isHttps) Text(stringResource(R.string.remote_web_http_body), style = DshType.s14, color = Dsh.colors.error)
            Text(stringResource(R.string.remote_web_secret), style = DshType.xs13)
        }
    }
}

@Composable
internal fun HostTrustCheck(checked: Boolean, enabled: Boolean = true, newHost: Boolean = false, change: (Boolean) -> Unit) {
    val label = stringResource(if (newHost) R.string.remote_trust_new else R.string.remote_coop_trust)
    val toggle = switchChange(checked, change, label)
    SettingsRow(label, onClick = if (enabled) ({ toggle(!checked) }) else null, divider = newHost,
        trailing = { DCheckbox(checked, null, enabled = enabled) })
}

@Composable
internal fun RemoteHost.trustLabel() = stringResource(if (coopTrusted) R.string.remote_trusted else R.string.remote_untrusted)

@Composable
internal fun HostTrustSwitch(host: RemoteHost, vm: RemoteViewModel) {
    val label = stringResource(R.string.remote_coop_trust) + " · " + host.displayName
    NamedSwitch(label, host.coopTrusted) { vm.trust(host, it) }
}

internal fun readPairingImage(bytes: ByteArray): String? {
    val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
    if (opts.outWidth !in 32..16384 || opts.outHeight !in 32..16384) return null
    opts.inJustDecodeBounds = false
    while (maxOf(opts.outWidth,opts.outHeight) / opts.inSampleSize.coerceAtLeast(1) > 2048)
        opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
    val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts) ?: return null
    try {
        val data = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(data,0,bitmap.width,0,0,bitmap.width,bitmap.height)
        val source = com.google.zxing.RGBLuminanceSource(bitmap.width,bitmap.height,data)
        val qr = com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(source))
        return com.google.zxing.qrcode.QRCodeReader().decode(qr).text
    } catch (_: com.google.zxing.ReaderException) { return null }
    finally { bitmap.recycle() }
}

@Composable
internal fun ConnectionFeedback(id: String, state: RemoteState, desktop: Boolean = false) {
    val feedback = rememberFeedback()
    val label = if (desktop && state is RemoteState.Connected) stringResource(state.connectionNotice()) else remoteStateText(state)
    var request by remember(id) { mutableStateOf<Long?>(null) }
    var previous by remember(id) { mutableStateOf(state) }
    LaunchedEffect(id, state) {
        val last = previous
        if (desktop && state is RemoteState.Connected && last is RemoteState.Connected && last.relayAddress != state.relayAddress) {
            feedback.show(label)
        } else if (state is RemoteState.Connected || state is RemoteState.Failed && !desktop) {
            request?.let { feedback.show(label, error = state is RemoteState.Failed, request = it) }
        }
        request = if (state is RemoteState.Connecting) feedback.begin() else null
        previous = state
    }
}

internal fun RemoteState.Connected.connectionNotice() = when (relayAddress) {
    null -> R.string.remote_connected_direct
    RelayAddress.Default -> R.string.remote_connected_relay
    RelayAddress.Fallback -> R.string.remote_connected_fallback
}

@Composable
fun RemoteStateDot(st: RemoteState) = when (st) {
    is RemoteState.Connecting -> Spinner(10.dp)
    is RemoteState.Connected -> DIcon(R.drawable.dsw_check_outline, size = 17.dp, tint = Dsh.colors.positiveInk,
        contentDescription = stringResource(R.string.remote_state_connected))
    is RemoteState.Failed -> StateDot(DotKind.Error)
    RemoteState.Idle -> StateDot(DotKind.Idle)
}

@Composable
fun remoteStateText(st: RemoteState): String = when (st) {
    is RemoteState.Connected -> stringResource(R.string.remote_state_connected)
    is RemoteState.Connecting -> stringResource(R.string.remote_state_connecting)
    is RemoteState.Failed -> stringResource(when (st.error.kind) {
        RemoteException.Kind.RelayNetwork -> R.string.remote_relay_network
        RemoteException.Kind.Offline, RemoteException.Kind.Unreachable, RemoteException.Kind.Refused,
        RemoteException.Kind.Timeout, RemoteException.Kind.Dns, RemoteException.Kind.Disconnected -> R.string.remote_state_offline
        else -> R.string.remote_state_failed
    })
    RemoteState.Idle -> stringResource(R.string.remote_state_idle)
}

internal val RemoteHost.remoteIcon: Int get() = when (displayKind) {
    RemoteKind.DshNext -> R.drawable.sugar_desktop
    RemoteKind.CodexBridge, RemoteKind.Ssh, RemoteKind.Codex -> R.drawable.dsw_workspace_tree_outline
    RemoteKind.DshWeb -> R.drawable.sugar_desktop
}

@Composable
internal fun RemoteHost.remoteSummary(state: RemoteState): String {
    return trustLabel() + " · " + connectionSummary(state)
}

@Composable
private fun RemoteHost.connectionSummary(state: RemoteState): String {
    if (desktopBridge && state is RemoteState.Connected) return stringResource(state.connectionNotice())
    if (webHost) return when {
        state is RemoteState.Failed && state.error.kind == RemoteException.Kind.Auth -> stringResource(R.string.remote_web_pair_again)
        state is RemoteState.Failed && state.error.kind == RemoteException.Kind.Initialize -> stringResource(R.string.remote_web_pair_failed)
        else -> listOf(remoteStateText(state), webRoot.substringBefore(":").uppercase()).joinToString(" · ")
    }
    val project = if (desktopBridge) "" else if (state is RemoteState.Connected) state.cwd.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\') else lastProject
    val hint = when (state) {
        RemoteState.Idle -> stringResource(R.string.remote_tap_connect)
        is RemoteState.Failed -> when (state.error.kind) {
            RemoteException.Kind.RelayNetwork -> ""
            RemoteException.Kind.Auth -> if (desktopBridge) stringResource(R.string.remote_dsh_pair_again)
                else RemoteErrors.message(LocalContext.current, state.error)
            RemoteException.Kind.HostKeyChanged, RemoteException.Kind.HostKeyUnknown -> RemoteErrors.message(LocalContext.current, state.error)
            RemoteException.Kind.Refused, RemoteException.Kind.Unreachable, RemoteException.Kind.Timeout ->
                stringResource(if (desktopBridge) R.string.remote_dsh_check_address else R.string.remote_tap_retry)
            else -> stringResource(R.string.remote_tap_retry)
        }
        else -> ""
    }
    return listOf(remoteStateText(state), project, hint, endpoint.takeUnless { desktopBridge || displayName.contains(host) }.orEmpty())
        .filter(String::isNotBlank).joinToString(" · ")
}

/** Add ([hostId] null) or edit one host; 测试连接 confirms the host key (TOFU) before anything runs there. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteHostPage(vm: RemoteViewModel, hostId: String?, onDone: () -> Unit, inWorkspace: Boolean = false) {
    val c = Dsh.colors
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val hosts by vm.hosts.collectAsStateWithLifecycle()
    val existing = hostId?.let { id -> hosts.firstOrNull { it.id == id } }
    if (hostId != null && existing == null) {
        // Not loaded yet, or deleted: wait for the list; a deleted host closes the page.
        LaunchedEffect(hosts) { if (hosts.isNotEmpty()) onDone() }
        return
    }
    val feedback = rememberFeedback()
    var writeError by remember { mutableStateOf<String?>(null) }
    fun result(success: Int, failure: Int): (Boolean) -> Unit = { ok ->
        val message = context.getString(if (ok) success else failure)
        writeError = if (ok) null else message
        feedback.show(message, error = !ok)
        if (ok) onDone()
    }
    writeError?.let { Text(it, color = c.error, style = DshType.xs13) }
    val deleted = result(R.string.settings_host_deleted, R.string.settings_delete_failed)
    if (existing?.webHost == true) {
        val states by vm.states.collectAsStateWithLifecycle()
        val state = states[existing.id] ?: RemoteState.Idle
        ConnectionFeedback(existing.id, state)
        val active = state is RemoteState.Connected || state is RemoteState.Connecting
        var deleting by remember { mutableStateOf(false) }
        SettingsGroupTitle(existing.displayName)
        SettingsCard {
            SettingsRow(existing.endpoint, existing.remoteSummary(state), divider = false, trailing = { RemoteStateDot(state) })
            SettingsRow(stringResource(R.string.remote_coop_trust)) { HostTrustSwitch(existing, vm) }
            SettingsRow(stringResource(when (state) {
                RemoteState.Connecting -> R.string.remote_cancel_connect
                is RemoteState.Connected -> R.string.remote_disconnect
                else -> R.string.remote_reconnect
            }), onClick = { if (active) vm.disconnect(existing.id) else vm.reconnectWeb(existing.id) })
        }
        if (existing.webRoot.startsWith("http:")) Text(stringResource(R.string.remote_web_http_body), style = DshType.xs13, color = c.error)
        SettingsGroupTitle(stringResource(R.string.remote_web_refresh))
        SettingsCard { PairDesktopRow(vm, false, existing) { vm.reconnectWeb(it); onDone() } }
        DButton(stringResource(R.string.delete), { deleting = true }, variant = BtnVariant.Danger)
        if (deleting) DDialog({ deleting = false }, stringResource(R.string.remote_delete_title), buttons = {
            DButton(stringResource(R.string.cancel), { deleting = false }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.delete), { deleting = false; vm.delete(existing.id, deleted) }, variant = BtnVariant.Danger)
        }) { Text(stringResource(R.string.remote_web_delete)) }
        return
    }
    if (existing != null && (existing.filesOnly || existing.coopOnly)) {
        var ask by remember { mutableStateOf(false) }
        SettingsGroupTitle(existing.displayName)
        SettingsCard {
            SettingsRow(when {
                existing.coopOnly -> "跨设备协作"
                existing.workspaceTools -> "电脑工具"
                else -> "局域网文件"
            }, existing.endpoint, divider = false)
            SettingsRow(stringResource(R.string.remote_coop_trust)) { HostTrustSwitch(existing, vm) }
        }
        Text(if (existing.coopOnly) "在本机对话右侧栏打开「子代理 → 跨设备协作」，选择这台电脑。"
            else "在本机对话右侧栏选择这台电脑。换网后地址变化，可重新扫码。", style = DshType.s14, color = c.labelSecondary)
        DButton("移除设备", { ask = true }, variant = BtnVariant.Danger)
        if (ask) DDialog({ ask = false }, "移除这台电脑？", buttons = {
            DButton(stringResource(R.string.cancel), { ask = false }, variant = BtnVariant.Outline)
            DButton("移除", { ask = false; vm.delete(existing.id, result(R.string.settings_pc_removed, R.string.settings_remove_failed)) }, variant = BtnVariant.Danger)
        }) { Text("断开本机对话中的连接，保留两端已传输的文件。") }
        return
    }
    if (existing?.desktopBridge == true && !existing.coopOnly) {
        var terminal by remember(existing) { mutableStateOf(false) }
        var registering by rememberSaveable { mutableStateOf(false) }
        SettingsGroupTitle(existing.displayName)
        SettingsCard {
            val states by vm.states.collectAsStateWithLifecycle()
            val state = states[existing.id] ?: RemoteState.Idle
            SettingsRow(existing.endpoint, remoteStateText(state), divider = false)
            RemoteRelayRows(vm, listOf(existing)) { registering = true }
            SettingsRow(stringResource(R.string.remote_keep_alive), stringResource(R.string.remote_keep_detail),
                trailing = { DSwitch(existing.keepAlive, { vm.keepAlive(existing, it) }) })
            SettingsRow(stringResource(R.string.remote_coop_trust)) { HostTrustSwitch(existing, vm) }
            SettingsRow("PowerShell", stringResource(R.string.pc_ps_saved),
                onClick = { terminal = true }, trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
        }
        if (terminal) PcTerminal(remember(existing) { vm.pairedTarget(existing) }, { terminal = false })
        if (registering) ConnectComputerDialog(vm, true, { registering = false })
        if (inWorkspace) {
            DeleteRemoteHost(vm, existing.id, deleted)
            return
        }
    }
    val id = rememberSaveable { hostId ?: vm.newId() }
    var name by rememberSaveable { mutableStateOf(existing?.displayName.orEmpty()) }
    var host by rememberSaveable { mutableStateOf(existing?.host.orEmpty()) }
    var port by rememberSaveable { mutableStateOf((existing?.port ?: 22).toString()) }
    var user by rememberSaveable { mutableStateOf(existing?.user.orEmpty()) }
    var auth by rememberSaveable { mutableStateOf(existing?.auth ?: RemoteAuth.Password) }
    var password by rememberSaveable { mutableStateOf("") }
    var privateKey by rememberSaveable { mutableStateOf("") }
    var passphrase by rememberSaveable { mutableStateOf("") }
    var workdir by rememberSaveable { mutableStateOf(existing?.workdir.orEmpty()) }
    var command by rememberSaveable { mutableStateOf(existing?.dshCommand ?: RemoteHost.DEFAULT_COMMAND) }
    var provider by rememberSaveable { mutableStateOf(existing?.provider ?: RemoteHost.DEFAULT_PROVIDER) }
    var model by rememberSaveable { mutableStateOf(existing?.model ?: DEFAULT_DEEPSEEK_MODEL) }
    var share by rememberSaveable { mutableStateOf(existing?.shareApiKey ?: false) }
    var env by rememberSaveable { mutableStateOf(existing?.let(vm::storedEnv).orEmpty()) }
    var hostKey by rememberSaveable { mutableStateOf(existing?.hostKey) }
    var fingerprint by rememberSaveable { mutableStateOf(existing?.hostKeyFingerprint) }
    var test by remember { mutableStateOf<RemoteTest?>(null) }
    // A different address is a different server: its key starts untrusted (no false "changed" alarm).
    val resetKey = { h: String, p: String ->
        val same = existing != null && RemoteAddress.normalize(h) == RemoteAddress.normalize(existing.host) && p == existing.port.toString()
        hostKey = existing?.hostKey?.takeIf { same }; fingerprint = existing?.hostKeyFingerprint?.takeIf { same }
    }
    var trustNew by rememberSaveable { mutableStateOf(true) }
    val draft = { RemoteDraft(name, host, port, user, auth, password, privateKey, passphrase, workdir, command, provider, model, share, env, hostKey, fingerprint, existing?.coopTrusted ?: trustNew) }
    val problem = vm.invalid(draft(), existing)
    val runTest = {
        val submitted = draft()
        test = RemoteTest.Running
        scope.launch {
            val result = vm.test(id, submitted, existing)
            if (submitted.copy(name = name) == draft()) test = result
        }
    }
    var keyReadFailed by remember { mutableStateOf(false) }
    val pickKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val key = vm.readKey(uri)
            keyReadFailed = key.isNullOrBlank()
            if (!key.isNullOrBlank()) { privateKey = key; test = null }
        }
    }
    val storedNote = stringResource(R.string.remote_secret_stored)

    SettingsCard(Modifier.padding(top = 8.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsField(name, { name = it.take(40) }, stringResource(R.string.remote_name),
                placeholder = stringResource(R.string.remote_name_hint))
            SettingsField(host, { host = it.trim(); resetKey(host, port); test = null }, stringResource(R.string.remote_host),
                keyboardType = KeyboardType.Uri, placeholder = "dsh.example.com",
                isError = host.isNotEmpty() && problem == R.string.remote_invalid_host)
            if (problem == R.string.remote_invalid_host && host.isNotEmpty()) {
                Text(stringResource(R.string.remote_host_desc), style = DshType.xs13, color = c.error)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SettingsField(user, { user = it.trim(); test = null }, stringResource(R.string.remote_user),
                    Modifier.weight(1f), placeholder = "me")
                SettingsField(port, { port = it.filter(Char::isDigit).take(5); resetKey(host, port); test = null },
                    stringResource(R.string.remote_port), Modifier.widthIn(max = 100.dp), keyboardType = KeyboardType.Number,
                    isError = problem == R.string.remote_invalid_port)
            }
        }
    }
    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsRow(stringResource(R.string.remote_auth), divider = false, stacked = true) {
            Segmented(listOf(stringResource(R.string.remote_auth_password), stringResource(R.string.remote_auth_key)),
                auth.ordinal, { auth = RemoteAuth.entries[it]; test = null })
        }
        if (auth == RemoteAuth.Password) {
            SettingsRow(stringResource(R.string.remote_password), null, stacked = true) {
                DInput(password, { password = it; test = null }, secret = true, keyboardType = KeyboardType.Password,
                    placeholder = if (existing != null && vm.hasSecret(existing, RemoteHost.Secret.Password)) storedNote else "")
            }
        } else {
            SettingsRow(stringResource(R.string.remote_key), stringResource(R.string.remote_key_desc), stacked = true) {
                DInput(privateKey, { privateKey = it; keyReadFailed = false; test = null }, singleLine = false,
                    minLines = 3, maxLines = 5, secret = true, keyboardType = KeyboardType.Password, isError = keyReadFailed,
                    placeholder = if (existing != null && vm.hasSecret(existing, RemoteHost.Secret.Key)) storedNote else "-----BEGIN OPENSSH PRIVATE KEY-----")
                if (keyReadFailed) Text(stringResource(R.string.file_import_failed), style = DshType.xs13, color = c.error)
                DButton(stringResource(R.string.remote_key_file), { pickKey.launch(arrayOf("*/*")) }, size = BtnSize.Sm, variant = BtnVariant.Outline)
            }
            SettingsRow(stringResource(R.string.remote_passphrase), stringResource(R.string.remote_passphrase_desc), stacked = true) {
                DInput(passphrase, { passphrase = it; test = null }, secret = true, keyboardType = KeyboardType.Password,
                    placeholder = if (existing != null && vm.hasSecret(existing, RemoteHost.Secret.Passphrase)) storedNote else "")
            }
        }
    }
    if (existing?.desktopBridge != true) {
        var terminal by remember { mutableStateOf<SshTarget?>(null) }
        val sameLogin = existing != null && existing.host == host.trim() && existing.port == port.toIntOrNull() && existing.user == user.trim()
        val canOpen = vm.invalid(draft(), existing.takeIf { sameLogin }) == null
        SettingsCard(Modifier.padding(top = 8.dp)) {
            SettingsRow("PowerShell", if (canOpen) null else stringResource(R.string.pc_ps_hint), divider = false,
                onClick = if (canOpen) ({ terminal = vm.sshTarget(id, draft(), existing) }) else null,
                titleColor = if (canOpen) c.labelPrimary else c.labelSecondary,
                trailing = { if (canOpen) DIcon(R.drawable.dsw_chevron_right_outline, tint = c.labelSecondary) })
        }
        terminal?.let { target ->
            PcTerminal(target, { terminal = null }) { keyLine, print ->
                hostKey = keyLine
                fingerprint = print
                terminal = target.copy(trustedHostKey = keyLine)
            }
        }
    }
    SettingsGroupTitle(stringResource(R.string.remote_dsh_group))
    SettingsCard {
        SettingsRow(stringResource(R.string.remote_workdir), stringResource(R.string.remote_workdir_desc), divider = false, stacked = true) {
            DInput(workdir, { workdir = it; test = null }, placeholder = "~/projects")
        }
        SettingsRow(stringResource(R.string.remote_command), stringResource(R.string.remote_command_desc), stacked = true) {
            DInput(command, { command = it; test = null }, placeholder = RemoteHost.DEFAULT_COMMAND)
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsField(provider, { provider = it.trim(); test = null }, stringResource(R.string.prov_title),
                placeholder = RemoteHost.DEFAULT_PROVIDER)
            SettingsField(model, { model = it.trim(); test = null }, stringResource(R.string.remote_model),
                placeholder = DEFAULT_DEEPSEEK_MODEL)
        }
        SettingsRow(stringResource(R.string.remote_share_key), stringResource(R.string.remote_share_key_desc), trailing = { DSwitch(share, { share = it; test = null }) })
        SettingsRow(stringResource(R.string.remote_env), stringResource(R.string.remote_env_desc), stacked = true) {
            DInput(env, { env = it; test = null }, singleLine = false, minHeight = 72.dp, placeholder = "HTTPS_PROXY=http://127.0.0.1:7890")
        }
    }
    SettingsGroupTitle(stringResource(R.string.remote_hostkey))
    SettingsCard {
        SettingsRow(fingerprint ?: stringResource(R.string.remote_hostkey_none), stringResource(if (fingerprint != null) R.string.remote_hostkey_desc else R.string.remote_hostkey_none_desc), divider = false)
    }
    if (existing?.desktopBridge != true) SettingsCard(Modifier.padding(top = 8.dp)) {
        if (existing == null) HostTrustCheck(trustNew) { trustNew = it }
        else SettingsRow(stringResource(R.string.remote_coop_trust), divider = false) { HostTrustSwitch(existing, vm) }
    }
    problem?.let { Text(stringResource(it), Modifier.padding(start = 4.dp, top = 8.dp), style = DshType.xs13, color = c.labelSecondary) }
    FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DButton(stringResource(R.string.remote_test), { runTest() }, variant = BtnVariant.Outline,
            enabled = problem == null && test != RemoteTest.Running)
        DButton(stringResource(R.string.save), { vm.save(id, draft(), existing, result(R.string.settings_host_saved, R.string.sugar_settings_save_failed)) }, enabled = problem == null)
    }
    val resultModifier = Modifier.padding(start = 4.dp, top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }
    when (val t = test) {
        RemoteTest.Running -> Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Spinner(14.dp); Text(stringResource(R.string.remote_testing), style = DshType.xs13, color = c.labelSecondary)
        }
        is RemoteTest.Ok -> Text(stringResource(R.string.remote_test_ok, t.cwd), resultModifier, style = DshType.xs13, color = c.positiveInk)
        is RemoteTest.Failed -> Text(t.message, resultModifier, style = DshType.xs13, color = c.error)
        is RemoteTest.Trust -> {
            val address = "${user.ifBlank { "?" }}@${RemoteAddress.display(host)}" + if (port != "22") ":$port" else ""
            val trust = { hostKey = t.keyLine; fingerprint = t.fingerprint; runTest() }
            if (t.previous == null) DDialog({ test = null }, stringResource(R.string.remote_trust_title), buttons = {
                DButton(stringResource(R.string.cancel), { test = null }, variant = BtnVariant.Outline)
                DButton(stringResource(R.string.remote_trust), { trust() })
            }) {
                Text(stringResource(R.string.remote_trust_body, address), style = DshType.s14, color = c.labelSecondary)
                Text(t.fingerprint, style = DshType.mono11, color = c.labelPrimary)
                Text(stringResource(R.string.remote_trust_check), style = DshType.xs13, color = c.labelTertiary)
            } else RiskConfirmDialog(
                title = stringResource(R.string.remote_changed_title),
                body = stringResource(R.string.remote_changed_body, address, t.previous, t.fingerprint),
                check = stringResource(R.string.remote_changed_check),
                confirm = stringResource(R.string.remote_changed_trust),
                cancel = stringResource(R.string.cancel),
                onConfirm = { trust() }, onDismiss = { test = null })
        }
        null -> {}
    }
    if (existing != null) DeleteRemoteHost(vm, id, deleted)
}

@Composable
private fun DeleteRemoteHost(vm: RemoteViewModel, id: String, deleted: (Boolean) -> Unit) {
    val c = Dsh.colors
    var confirmDelete by remember { mutableStateOf(false) }
    DButton(stringResource(R.string.delete), { confirmDelete = true },
        Modifier.fillMaxWidth().padding(top = 16.dp), variant = BtnVariant.Danger)
    if (confirmDelete) DDialog({ confirmDelete = false }, stringResource(R.string.remote_delete_title), buttons = {
        DButton(stringResource(R.string.cancel), { confirmDelete = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.delete), { confirmDelete = false; vm.delete(id, deleted) }, variant = BtnVariant.Danger)
    }) { Text(stringResource(R.string.remote_delete_body), style = DshType.s14, color = c.labelSecondary) }
}
