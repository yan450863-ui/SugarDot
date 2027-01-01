package io.github.jackwener.dsh.feature.update

import android.content.Context
import android.text.format.Formatter
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.findActivity
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.update.AppUpdater
import io.github.jackwener.dsh.core.update.CheckResult
import io.github.jackwener.dsh.core.update.UpdateFailure
import io.github.jackwener.dsh.core.update.UpdateState
import io.github.jackwener.dsh.core.update.amount

/**
 * The update prompt over whatever page is showing (MainActivity): a dialog, so Back / outside tap
 * hides it like 稍后 / 后台下载 (no back handler of its own). It follows [AppUpdater.state]:
 * offer → progress → 安装 → the system installer; failures say why and offer a retry.
 */
@Composable
fun UpdateHost(updater: AppUpdater) {
    LocalUpdateHost(updater)
    val localPrompt by updater.localPrompt.collectAsStateWithLifecycle()
    val prompt by updater.prompt.collectAsStateWithLifecycle()
    val state by updater.state.collectAsStateWithLifecycle()
    if (!localPrompt && prompt && state != UpdateState.None) UpdateDialog(updater, state)
}

@Composable
private fun UpdateDialog(updater: AppUpdater, state: UpdateState) {
    val context = LocalContext.current
    if (state is UpdateState.History) {
        UpdatePanel(updater::hidePrompt, BuildConfig.VERSION_NAME, UpdateAction(stringResource(R.string.close), updater::hidePrompt),
            installed = true) { ReleaseNotes(state.m, it) }
        return
    }
    val m = state.manifest ?: return
    val feedback = rememberFeedback()
    var confirmStop by remember(state is UpdateState.Ready) { mutableStateOf(false) }
    val busy = confirmStop && state is UpdateState.Ready
    val offer = state is UpdateState.Available && state.signerOk
    val hide = updater::hidePrompt
    val close = UpdateAction(stringResource(R.string.close), hide)
    val later: () -> Unit = {
        updater.later()
        feedback.show(context.getString(R.string.upd_snoozed))
    }
    val install: () -> Unit = {
        if (!busy && updater.agentBusy()) confirmStop = true
        else context.findActivity()?.let { updater.install(it, stopRuns = busy) }
    }
    val primary = when {
        busy -> UpdateAction(stringResource(R.string.upd_busy_confirm), install)
        offer -> UpdateAction(stringResource(R.string.upd_update_now), updater::startDownload)
        state is UpdateState.Downloading -> UpdateAction(stringResource(R.string.upd_background)) {
            hide()
            feedback.show(context.getString(R.string.upd_in_background))
        }
        state is UpdateState.Ready -> UpdateAction(stringResource(R.string.upd_install), install)
        state is UpdateState.Failed -> UpdateAction(stringResource(R.string.retry), updater::startDownload)
        else -> close
    }
    val secondary = when {
        busy -> UpdateAction(stringResource(R.string.cancel)) { confirmStop = false }
        offer -> UpdateAction(stringResource(R.string.upd_later), later)
        state is UpdateState.Downloading -> UpdateAction(stringResource(R.string.upd_cancel)) {
            updater.cancelDownload()
            feedback.show(context.getString(R.string.upd_download_cancelled))
        }
        state is UpdateState.Ready -> UpdateAction(stringResource(R.string.upd_later), hide)
        state is UpdateState.Failed -> close
        else -> null
    }
    val dismiss: () -> Unit = when {
        busy -> { { confirmStop = false } }
        offer -> later
        else -> hide
    }
    val skip: (() -> Unit)? = if (offer) ({
        updater.skip()
        feedback.show(context.getString(R.string.upd_skipped_message, m.versionName))
    }) else null
    UpdatePanel(dismiss, m.versionName, primary, secondary, skip,
        danger = busy, quiet = state is UpdateState.Verifying || state is UpdateState.Available && !offer,
        bytes = m.apk.size, phase = state::class to busy) { c ->
        when {
            busy -> UpdateMessage(stringResource(R.string.upd_stop_message), c)
            offer -> ReleaseNotes(m, c)
            state is UpdateState.Available -> UpdateMessage(stringResource(R.string.upd_signature_message), c, error = true)
            state is UpdateState.Downloading -> UpdateProgress(state, c)
            state is UpdateState.Verifying -> UpdateMessage(stringResource(R.string.upd_verifying), c)
            state is UpdateState.Ready -> UpdateMessage(stringResource(
                if (state.cancelled) R.string.upd_install_cancelled else R.string.upd_verified_message), c)
            state is UpdateState.AwaitingUnknownSources -> UpdateMessage(stringResource(R.string.upd_awaiting), c)
            state is UpdateState.Installing -> UpdateMessage(stringResource(R.string.upd_installing), c)
            state is UpdateState.Failed -> UpdateMessage(if (state.failure is UpdateFailure.Network)
                stringResource(R.string.upd_disconnected) else failureText(context, state.failure), c, error = true)
        }
    }
}

@Composable
internal fun UpdateMessage(text: String, colors: UpdateColors, error: Boolean = false) {
    Text(text, Modifier.verticalScroll(rememberScrollState()).padding(bottom = 4.dp),
        fontSize = 15.sp, lineHeight = 23.25.sp, color = if (error) colors.warn else colors.ink)
}

@Composable
private fun UpdateProgress(state: UpdateState.Downloading, c: UpdateColors) {
    val context = LocalContext.current
    val progress = if (state.total > 0) (state.done.toFloat() / state.total).coerceIn(0f, 1f) else 0f
    val fill by animateFloatAsState(progress, tween(200, easing = LinearEasing), label = "progress")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
            Text("${(progress * 100).toInt()}%", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = c.ink)
            val amount = if (state.total > 0) String.format(java.util.Locale.ROOT, "%.1f / %d MB",
                state.done / 1_000_000.0, (state.total + 500_000) / 1_000_000) else state.amount(context)
            Text(amount, fontSize = 13.sp, color = c.muted)
        }
        val bar = Modifier.fillMaxWidth().height(7.dp)
        if (state.total > 0) LinearProgressIndicator(progress = { fill }, modifier = bar, color = c.blue,
            trackColor = c.tint, gapSize = 0.dp, drawStopIndicator = {})
        else LinearProgressIndicator(modifier = bar, color = c.blue, trackColor = c.tint)
    }
}

fun failureText(context: Context, f: UpdateFailure): String = when (f) {
    is UpdateFailure.Network -> context.getString(R.string.upd_err_network, f.detail.take(200))
    is UpdateFailure.NoSpace -> context.getString(R.string.upd_err_space, Formatter.formatShortFileSize(context, f.needed))
    UpdateFailure.UnknownSourcesDenied -> context.getString(R.string.upd_err_unknown_sources)
    is UpdateFailure.Install -> context.getString(R.string.upd_err_install, listOfNotNull("status ${f.status}", f.message).joinToString(": "))
    is UpdateFailure.InvalidPackage -> localFailureText(context, f.failure)
}

@Composable
fun UpdateSettingsRows(updater: AppUpdater, releaseReminder: Boolean, patchReminder: Boolean,
                       onReleaseReminder: (Boolean) -> Unit, onPatchReminder: (Boolean) -> Unit) {
    if (!updater.localOnly) OnlineUpdateRow(updater)
    LocalUpdateSettingsRow(updater)
    if (updater.localOnly) return
    SettingsRow(stringResource(R.string.upd_auto), trailing = { DSwitch(releaseReminder, onReleaseReminder) })
    SettingsRow(stringResource(R.string.upd_patch_reminder), trailing = { DSwitch(patchReminder, onPatchReminder) })
}

@Composable
private fun OnlineUpdateRow(updater: AppUpdater) {
    val context = LocalContext.current
    val c = Dsh.colors
    val state by updater.state.collectAsStateWithLifecycle()
    val checking by updater.checking.collectAsStateWithLifecycle()
    val last by updater.lastCheck.collectAsStateWithLifecycle()
    val detail = if (checking) stringResource(R.string.upd_checking) else when (val s = state) {
        is UpdateState.Downloading -> s.amount(context)
        is UpdateState.Verifying -> stringResource(R.string.upd_verifying)
        is UpdateState.Ready -> stringResource(R.string.upd_ready_title, s.m.versionName)
        is UpdateState.AwaitingUnknownSources -> stringResource(R.string.upd_awaiting)
        is UpdateState.Installing -> stringResource(R.string.upd_installing)
        is UpdateState.Failed -> failureText(context, s.failure)
        else -> {
            val l = last
            if (l == null) stringResource(R.string.upd_never)
            else stringResource(R.string.upd_last, Fmt.stamp(context, l.at), when (val r = l.result) {
                CheckResult.UpToDate -> stringResource(R.string.upd_res_uptodate)
                is CheckResult.Found -> stringResource(R.string.upd_res_found, r.versionName)
                is CheckResult.Unsupported -> stringResource(R.string.upd_res_unsupported, r.versionName, r.minSdk)
                is CheckResult.Skipped -> stringResource(R.string.upd_res_skipped, r.versionName)
                is CheckResult.Failed -> stringResource(R.string.upd_res_failed, r.detail.take(160))
            })
        }
    }
    val failed = !checking && (state is UpdateState.Failed || (state == UpdateState.None && last?.result is CheckResult.Failed))
    SettingsRow(stringResource(R.string.upd_check), detail, onClick = when {
        checking -> null
        state == UpdateState.None -> updater::checkNow
        else -> updater::showPrompt
    }, titleColor = if (failed) c.error else c.labelPrimary, trailing = {
        when {
            checking -> Spinner(18.dp, c.actionInk)
            state == UpdateState.None -> DIcon(R.drawable.dsw_refresh_outline, size = 20.dp, tint = c.actionInk)
            else -> DIcon(R.drawable.dsw_chevron_right_outline, tint = c.labelSecondary,
                contentDescription = stringResource(R.string.upd_view))
        }
    })
}
