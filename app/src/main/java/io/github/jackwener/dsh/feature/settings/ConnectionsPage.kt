package io.github.jackwener.dsh.feature.settings

import android.content.Intent
import io.github.jackwener.dsh.core.feedback.RepositoryAccess.BrowserState
import io.github.jackwener.dsh.feature.account.AccountAvatar
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
    val feedback = rememberFeedback()
    var report by remember { mutableIntStateOf(0) }
    var account by remember { mutableStateOf<Pair<RepositoryAccess.State, String?>>(RepositoryAccess.State.Unknown to null) }
    var deviceCode by remember { mutableStateOf<String?>(null) }
    var login by remember { mutableStateOf<Job?>(null) }
    var removing by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    LaunchedEffect(revision) { removing = false; report = 0; account = vm.github.state() }
    val returnAction by rememberUpdatedState(returnToChat)
    LaunchedEffect(account, returnToChat != null, login) {
        if (login == null && returnToChat != null && account.first in setOf(RepositoryAccess.State.Saved,
                RepositoryAccess.State.Temporary, RepositoryAccess.State.Connected)) returnAction?.invoke()
    }
    fun connectionFailed() {
        report = R.string.conn_error
        feedback.show(context.getString(R.string.conn_error), error = true)
    }
    fun run(block: suspend () -> Unit): Job = scope.launch {
        report = 0
        removing = false
        try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { connectionFailed() }
    }
    fun visit(url: String) = Browser.openSignIn(context, url, colors.isDark, colors.bgBase.toArgb())
    val browser by vm.github.browserState.collectAsStateWithLifecycle()
    val signingIn = browser == BrowserState.Waiting || browser == BrowserState.Exchanging
    var alternatives by remember(revision) { mutableStateOf(false) }
    LaunchedEffect(browser) {
        when (browser) {
            BrowserState.Failed -> connectionFailed()
            BrowserState.Cancelled -> feedback.show(context.getString(R.string.conn_cancelled))
            BrowserState.Connected -> feedback.show(context.getString(R.string.conn_connected))
            else -> return@LaunchedEffect
        }
        vm.github.cancelWeb()
    }
    val activityWindow = activity?.window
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
    val label = when (account.first) {
        RepositoryAccess.State.Missing -> R.string.conn_missing
        RepositoryAccess.State.Expired -> R.string.conn_expired
        RepositoryAccess.State.Saved -> R.string.conn_saved
        RepositoryAccess.State.Connected -> R.string.conn_connected
        RepositoryAccess.State.Temporary -> R.string.conn_temporary
        RepositoryAccess.State.Unknown -> R.string.conn_unknown
        RepositoryAccess.State.Unconfigured -> R.string.conn_unconfigured
    }
    val connected = account.first in setOf(RepositoryAccess.State.Connected, RepositoryAccess.State.Saved, RepositoryAccess.State.Temporary)
    val avatar by produceState<android.graphics.Bitmap?>(null, account.second, connected) {
        value = null
        if (connected) account.second?.let { value = vm.github.avatar(it) }
    }
    val absent = account.first == RepositoryAccess.State.Missing || account.first == RepositoryAccess.State.Unconfigured
    SettingsCard {
        val busy = login != null || checking || signingIn
        val status = stringResource(if (busy) R.string.conn_wait else label)
        SettingsRow(stringResource(R.string.conn_repo), listOfNotNull(account.second?.let { "@$it" }, status).joinToString(" · "),
            divider = false, leading = { AccountAvatar(avatar, 36.dp) }) {
            if (busy) Spinner()
            else if (connected) DIcon(R.drawable.dsw_check_outline, size = 18.dp, tint = colors.positiveInk)
        }
        if (report != 0) Text(stringResource(report), Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }, style = DshType.xs13, color = colors.error)
        if (signingIn) {
            SettingsRow(stringResource(R.string.cancel), onClick = { vm.github.cancelWeb(BrowserState.Cancelled) })
        } else if (login != null) {
            deviceCode?.let { code ->
                SettingsRow(code, stringResource(R.string.conn_device), onClick = {
                    if (visit(GitHubFeedbackApi.DEVICE_PAGE)) report = 0 else connectionFailed()
                }, titleColor = colors.actionInk)
            }
            SettingsRow(stringResource(R.string.cancel), onClick = { login?.cancel(); report = 0 })
        } else {
            if (vm.github.configured) {
                SettingsRow(stringResource(if (connected) R.string.conn_switch else R.string.conn_login),
                    titleColor = colors.actionInk, onClick = if (checking) null else ({
                        report = 0
                        removing = false
                        if (!visit(vm.github.beginWeb())) vm.github.cancelWeb(BrowserState.Failed)
                    }))
                if (connected && account.first != RepositoryAccess.State.Temporary) SettingsRow(stringResource(R.string.conn_repos), onClick = {
                    if (!visit("https://jian.sugardot.top/auth/github/install")) connectionFailed()
                })
                SettingsRow(stringResource(R.string.conn_other), onClick = { alternatives = !alternatives }, trailing = {
                    DIcon(if (alternatives) R.drawable.dsw_chevron_down_outline else R.drawable.dsw_chevron_right_outline,
                        tint = colors.labelSecondary)
                })
            }
            androidx.compose.animation.AnimatedVisibility(visible = alternatives || !vm.github.configured) {
                androidx.compose.foundation.layout.Column {
                    if (vm.github.configured) SettingsRow(stringResource(R.string.conn_code),
                        onClick = if (checking) null else ({
                            login = run {
                                try {
                                    vm.github.connect { code -> withContext(Dispatchers.Main.immediate) { deviceCode = code } }
                                    if (returnToChat == null) feedback.show(context.getString(R.string.conn_connected))
                                } finally { deviceCode = null; login = null }
                            }
                        }))
                    if (absent) SettingsRow(stringResource(R.string.conn_choose), onClick = {
                        context.startActivity(Intent(context, KeychainActivity::class.java).putExtra("selectGithub", true))
                    }, trailing = { DIcon(R.drawable.dsw_chevron_right_outline, tint = colors.labelSecondary) })
                }
            }
            if (!absent) {
                SettingsRow(stringResource(R.string.conn_verify), onClick = if (checking) null else ({
                    checking = true
                    run {
                        try {
                            val original = revision
                            val checked = vm.github.state(true)
                            if (vm.github.revision.value == original) {
                                account = checked
                                when (checked.first) {
                                    RepositoryAccess.State.Connected, RepositoryAccess.State.Temporary ->
                                        feedback.show(context.getString(R.string.conn_connected))
                                    RepositoryAccess.State.Unknown -> connectionFailed()
                                    else -> Unit
                                }
                            }
                        } finally { checking = false }
                    }
                }))
                SettingsRow(stringResource(R.string.conn_forget), stringResource(R.string.conn_local),
                    titleColor = colors.error, onClick = if (checking) null else ({
                        if (removing) run {
                            vm.github.disconnect()
                            feedback.show(context.getString(R.string.conn_disconnected))
                        } else removing = true
                    }), trailing = {
                        if (removing) Text(stringResource(R.string.conn_confirm), Modifier.widthIn(max = 112.dp),
                            style = DshType.xs13, color = colors.error)
                    })
            }
        }
    }
    if (returnToChat == null && !signingIn && login == null) SettingsCard {
        SettingsRow(stringResource(R.string.kc_title), divider = false, onClick = {
            context.startActivity(Intent(context, KeychainActivity::class.java))
        }, trailing = { DIcon(R.drawable.dsw_chevron_right_outline, tint = colors.labelSecondary) })
    }
}
