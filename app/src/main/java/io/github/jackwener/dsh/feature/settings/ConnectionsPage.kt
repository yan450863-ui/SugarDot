package io.github.jackwener.dsh.feature.settings

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.browser.BrowserController
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.extensions.AgentsAnywhereConnection
import io.github.jackwener.dsh.core.extensions.ExtensionsRepository
import io.github.jackwener.dsh.core.feedback.GitHubFeedbackApi
import io.github.jackwener.dsh.core.feedback.RepositoryAccess
import io.github.jackwener.dsh.core.platform.Browser
import io.github.jackwener.dsh.feature.browser.BrowserSiteDataDialog
import javax.inject.Inject
import kotlinx.coroutines.*

@HiltViewModel
internal class ConnectionsModel @Inject constructor(
    val browser: BrowserController, val github: RepositoryAccess,
    val mcp: AgentsAnywhereConnection, val extensions: ExtensionsRepository,
) : ViewModel()

@Composable
internal fun ConnectionsPage(settings: SettingsViewModel, vm: ConnectionsModel = hiltViewModel(),
    returnToChat: (() -> Unit)? = null, open: (SettingsSection) -> Unit) {
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    DisposableEffect(vm, activity) {
        onDispose { if (activity?.isChangingConfigurations != true) vm.github.keychainClosed() }
    }
    val scope = rememberCoroutineScope()
    val shared by vm.browser.sharedData.collectAsStateWithLifecycle()
    val prefs by settings.settings.collectAsStateWithLifecycle()
    val servers = prefs.mcpServers
    val status by vm.mcp.status.collectAsStateWithLifecycle()
    val revision by vm.github.revision.collectAsStateWithLifecycle()
    val colors = Dsh.colors
    var manageSites by remember { mutableStateOf(false) }
    var report by remember { mutableIntStateOf(0) }
    var account by remember { mutableStateOf<Pair<RepositoryAccess.State, String?>>(RepositoryAccess.State.Unknown to null) }
    var deviceCode by remember { mutableStateOf<String?>(null) }
    var login by remember { mutableStateOf<Job?>(null) }
    var address by remember { mutableStateOf("") }
    var existing by remember { mutableStateOf<String?>(null) }
    var destination by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<String?>(null) }
    var phases by remember(servers) { mutableStateOf(emptyMap<String, String>()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(revision) { removing = null; account = vm.github.state() }
    val returnAction by rememberUpdatedState(returnToChat)
    LaunchedEffect(account, returnToChat != null, login) {
        if (login == null && returnToChat != null && account.first in setOf(RepositoryAccess.State.Saved,
                RepositoryAccess.State.Temporary, RepositoryAccess.State.Connected)) returnAction?.invoke()
    }
    LaunchedEffect(status) { if (status == AgentsAnywhereConnection.Status.Waiting) vm.mcp.expirePending() }
    LaunchedEffect(servers, status) {
        phases = vm.extensions.mcpStatus()?.servers.orEmpty().associate { it.server to it.state }
        while (true) { now = System.currentTimeMillis(); delay(30_000L) }
    }
    fun run(block: suspend () -> Unit): Job = scope.launch {
        report = 0
        try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { report = R.string.conn_error }
    }
    fun visit(url: String) = Browser.openSignIn(context, url, colors.isDark, colors.bgBase.toArgb())
    if (manageSites) BrowserSiteDataDialog(vm.browser, vm.browser.siteDataScope(null)) { manageSites = false }
    val activityWindow = androidx.activity.compose.LocalActivity.current?.window
    if (login != null || editing || status == AgentsAnywhereConnection.Status.Waiting) {
        DisposableEffect(Unit) {
            val flag = android.view.WindowManager.LayoutParams.FLAG_SECURE
            val added = activityWindow != null && (activityWindow.attributes.flags and flag) == 0
            if (added) activityWindow?.addFlags(flag)
            KeychainWindow.enter()
            onDispose {
                if (added) activityWindow?.clearFlags(flag)
                KeychainWindow.leave()
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (report != 0) Text(stringResource(report), color = colors.error)
        if (returnToChat == null) SettingsCard {
            SettingsRow(stringResource(R.string.conn_web), stringResource(if (shared) R.string.conn_shared else R.string.conn_isolated), divider = false,
                trailing = { DSwitch(shared, { next -> run { vm.browser.setSharedData(next) } }) })
            if (vm.browser.supportsSiteDataManagement()) SettingsRow(stringResource(R.string.conn_sites), onClick = { manageSites = true })
            SettingsRow(stringResource(R.string.conn_jian), stringResource(R.string.conn_space), onClick = { open(SettingsSection.MultiApp) })
        }
        SettingsCard {
            val label = when (account.first) {
                RepositoryAccess.State.Missing -> R.string.conn_missing
                RepositoryAccess.State.Expired -> R.string.conn_expired
                RepositoryAccess.State.Saved -> R.string.conn_saved
                RepositoryAccess.State.Connected -> R.string.conn_connected
                RepositoryAccess.State.Temporary -> R.string.conn_temporary
                RepositoryAccess.State.Unknown -> R.string.conn_unknown
                RepositoryAccess.State.Unconfigured -> R.string.conn_unconfigured
            }
            SettingsRow("GitHub · " + stringResource(R.string.conn_repo), listOfNotNull(account.second, stringResource(label)).joinToString(" · "), divider = false)
            val absent = account.first in setOf(RepositoryAccess.State.Missing, RepositoryAccess.State.Unconfigured)
            if (login == null && absent) {
                SettingsRow(stringResource(R.string.conn_choose), stringResource(R.string.conn_choose_hint), onClick = {
                    context.startActivity(Intent(context, KeychainActivity::class.java).putExtra("selectGithub", true))
                })
            }
            if (vm.github.configured || !absent) {
                if (login == null) {
                    if (vm.github.configured) SettingsRow(stringResource(R.string.conn_login), stringResource(R.string.conn_issue_scope), onClick = {
                        login = run {
                            try {
                                vm.github.connect { code -> withContext(Dispatchers.Main.immediate) { deviceCode = code } }
                            } finally { deviceCode = null; login = null }
                        }
                    })
                    if (!absent) {
                        SettingsRow(stringResource(R.string.conn_verify), onClick = { run {
                            val original = revision
                            val checked = vm.github.state(true)
                            if (vm.github.revision.value == original) account = checked
                        } })
                        SettingsRow(stringResource(R.string.conn_forget), stringResource(R.string.conn_local), onClick = {
                            if (removing == "github") run { vm.github.disconnect(); removing = null } else removing = "github"
                        }, trailing = { if (removing == "github") Text(stringResource(R.string.conn_confirm)) })
                    }
                } else {
                    deviceCode?.let { code ->
                        SettingsRow(code, stringResource(R.string.conn_device), onClick = {
                            if (!visit(GitHubFeedbackApi.DEVICE_PAGE)) report = R.string.conn_error
                        })
                    }
                    SettingsRow(stringResource(R.string.cancel), onClick = { login?.cancel() })
                }
            }
            if (returnToChat == null) SettingsRow(stringResource(R.string.conn_feedback), onClick = { open(SettingsSection.GitHubLogin) })
        }
        if (returnToChat != null) return@Column
        SettingsCard {
            SettingsRow("MCP", stringResource(R.string.conn_manage), onClick = { open(SettingsSection.Extensions) }, divider = false)
            servers.forEach { server ->
                val name = when {
                    !server.enabled -> R.string.conn_off
                    server.grantExpired(now) -> R.string.conn_expired
                    phases[server.id] == "connected" -> R.string.conn_connected
                    phases[server.id] == "failed" -> R.string.conn_error
                    else -> R.string.conn_unknown
                }
                SettingsRow(server.name, stringResource(name), onClick = {
                    if (server.agentsAnywhereExpiresAt != null) {
                        existing = server.id; address = server.url.orEmpty(); editing = true
                    } else open(SettingsSection.Extensions)
                })
            }
            val pending = status == AgentsAnywhereConnection.Status.Waiting
            val working = status == AgentsAnywhereConnection.Status.Preparing || status == AgentsAnywhereConnection.Status.Saving
            if (!pending && !working) SettingsRow("Agents Anywhere · OAuth", stringResource(R.string.conn_read), onClick = {
                editing = true; existing = null; address = ""
            })
            if (editing && !working && !pending) Column(Modifier.padding(12.dp)) {
                OutlinedTextField(address, { address = it.take(512) }, label = { Text("https://…/mcp") }, singleLine = true, readOnly = existing != null)
                DButton(stringResource(R.string.conn_login), { run {
                    val url = vm.mcp.begin(address.trim(), false, existing) ?: return@run
                    editing = false
                    destination = url
                } }, enabled = address.isNotBlank())
                DButton(stringResource(R.string.cancel), { editing = false }, variant = BtnVariant.Ghost)
            }
            if (status != AgentsAnywhereConnection.Status.Idle) SettingsRow(stringResource(when {
                status == AgentsAnywhereConnection.Status.Connected -> R.string.conn_saved
                status == AgentsAnywhereConnection.Status.Expired -> R.string.conn_expired
                pending || working -> R.string.conn_wait
                else -> R.string.conn_error
            }))
            if (pending) {
                destination?.let { url ->
                    SettingsRow(java.net.URI(url).rawAuthority, stringResource(R.string.conn_login), onClick = {
                        if (!visit(url)) vm.mcp.cancel(AgentsAnywhereConnection.Status.NoBrowser)
                        destination = null
                    })
                }
                SettingsRow(stringResource(R.string.cancel), onClick = { destination = null; vm.mcp.cancel() })
            }
        }
        SettingsCard {
            SettingsRow(stringResource(R.string.conn_manual), stringResource(R.string.conn_manual_note), divider = false,
                onClick = { context.startActivity(Intent(context, KeychainActivity::class.java)) })
        }
    }
}
