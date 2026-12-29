package io.github.jackwener.dsh.feature.settings

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.feedback.GitHubFeedbackApi
import io.github.jackwener.dsh.core.feedback.RepositoryAccess
import io.github.jackwener.dsh.core.platform.Browser
import javax.inject.Inject
import kotlinx.coroutines.*

@HiltViewModel
internal class ConnectionsModel @Inject constructor(val github: RepositoryAccess) : ViewModel()

@Composable
internal fun RepositoryAccessSettings(
    vm: ConnectionsModel = hiltViewModel(),
    returnToChat: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    DisposableEffect(vm, activity) {
        onDispose { if (activity?.isChangingConfigurations != true) vm.github.keychainClosed() }
    }
    val scope = rememberCoroutineScope()
    val revision by vm.github.revision.collectAsStateWithLifecycle()
    val colors = Dsh.colors
    var report by remember { mutableIntStateOf(0) }
    var account by remember { mutableStateOf<Pair<RepositoryAccess.State, String?>>(RepositoryAccess.State.Unknown to null) }
    var deviceCode by remember { mutableStateOf<String?>(null) }
    var login by remember { mutableStateOf<Job?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(revision) { removing = null; account = vm.github.state() }
    val returnAction by rememberUpdatedState(returnToChat)
    LaunchedEffect(account, returnToChat != null, login) {
        if (login == null && returnToChat != null && account.first in setOf(RepositoryAccess.State.Saved,
                RepositoryAccess.State.Temporary, RepositoryAccess.State.Connected)) returnAction?.invoke()
    }
    fun run(block: suspend () -> Unit): Job = scope.launch {
        report = 0
        try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { report = R.string.conn_error }
    }
    fun visit(url: String) = Browser.openSignIn(context, url, colors.isDark, colors.bgBase.toArgb())
    val activityWindow = androidx.activity.compose.LocalActivity.current?.window
    if (login != null) {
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
        }
    }
}
