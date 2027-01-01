package io.github.jackwener.dsh.feature.update

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshMarkdown
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.findActivity
import io.github.jackwener.dsh.core.update.AppUpdater
import io.github.jackwener.dsh.core.update.CheckResult
import io.github.jackwener.dsh.core.update.UpdateFailure
import io.github.jackwener.dsh.core.update.UpdateManifest
import io.github.jackwener.dsh.core.update.UpdateState
import io.github.jackwener.dsh.core.update.amount

private fun size(context: Context, bytes: Long) = Formatter.formatShortFileSize(context, bytes)

/**
 * The update prompt over whatever page is showing (MainActivity): a dialog, so Back / outside tap
 * hides it like 稍后 / 后台下载 (no back handler of its own). It follows [AppUpdater.state]:
 * offer → progress → 安装 → the system installer; failures say why and offer a retry.
 */
@Composable
fun UpdateHost(updater: AppUpdater) {
    LocalUpdateHost(updater)
    if (updater.localOnly) return
    val localPrompt by updater.localPrompt.collectAsStateWithLifecycle()
    val prompt by updater.prompt.collectAsStateWithLifecycle()
    val state by updater.state.collectAsStateWithLifecycle()
    if (!localPrompt && prompt && state != UpdateState.None) UpdateDialog(updater, state)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpdateDialog(updater: AppUpdater, state: UpdateState) {
    val context = LocalContext.current
    val c = Dsh.colors
    val m = state.manifest ?: return
    var confirmStop by remember { mutableStateOf(false) }
    val install: () -> Unit = { if (updater.agentBusy()) confirmStop = true else context.findActivity()?.let { updater.install(it, stopRuns = false) } }
    if (confirmStop) {
        DDialog({ confirmStop = false }, stringResource(R.string.upd_busy_title), buttons = {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DButton(stringResource(R.string.cancel), { confirmStop = false }, variant = BtnVariant.Outline)
                DButton(stringResource(R.string.upd_busy_confirm), { confirmStop = false; context.findActivity()?.let { updater.install(it, stopRuns = true) } }, variant = BtnVariant.Danger)
            }
        }) { Text(stringResource(R.string.upd_busy_body), style = DshType.s14, color = c.labelSecondary) }
        return
    }
    val title = when (state) {
        is UpdateState.Downloading -> stringResource(R.string.upd_downloading, m.versionName)
        is UpdateState.Verifying -> stringResource(R.string.upd_verifying)
        is UpdateState.Ready, is UpdateState.Installing, is UpdateState.AwaitingUnknownSources -> stringResource(R.string.upd_ready_title, m.versionName)
        is UpdateState.Failed -> stringResource(R.string.upd_failed_title)
        is UpdateState.Available, is UpdateState.History -> stringResource(R.string.upd_latest_title, m.versionName)
        else -> stringResource(
            if (io.github.jackwener.dsh.core.update.UpdatePolicy.isPatchRelease(BuildConfig.VERSION_NAME, m.versionName))
                R.string.upd_patch_title else R.string.upd_full_title, m.versionName,
        )
    }
    val dismiss: () -> Unit = if (state is UpdateState.Available) updater::later else updater::hidePrompt
    DDialog(dismiss, title, titleOverline = stringResource(R.string.upd_current_version, BuildConfig.VERSION_NAME), buttons = {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (state) {
                is UpdateState.Available -> {
                    DButton(stringResource(R.string.upd_skip), updater::skip, variant = BtnVariant.Ghost, size = BtnSize.Sm)
                    DButton(stringResource(R.string.upd_later), updater::later, variant = BtnVariant.Outline, size = BtnSize.Sm)
                    if (state.signerOk) DButton(stringResource(R.string.upd_update), updater::startDownload, size = BtnSize.Sm)
                }
                is UpdateState.History -> DButton(stringResource(R.string.close), updater::hidePrompt, variant = BtnVariant.Outline, size = BtnSize.Sm)
                is UpdateState.Downloading -> {
                    DButton(stringResource(R.string.upd_cancel), updater::cancelDownload, variant = BtnVariant.Outline, size = BtnSize.Sm)
                    DButton(stringResource(R.string.upd_background), updater::hidePrompt, size = BtnSize.Sm)
                }
                is UpdateState.Ready -> {
                    DButton(stringResource(R.string.upd_later), updater::hidePrompt, variant = BtnVariant.Outline, size = BtnSize.Sm)
                    DButton(stringResource(R.string.upd_install), install, size = BtnSize.Sm)
                }
                is UpdateState.Failed -> {
                    DButton(stringResource(R.string.close), updater::hidePrompt, variant = BtnVariant.Outline, size = BtnSize.Sm)
                    DButton(stringResource(R.string.retry), updater::startDownload, size = BtnSize.Sm)
                }
                else -> DButton(stringResource(R.string.close), updater::hidePrompt, variant = BtnVariant.Outline, size = BtnSize.Sm)
            }
        }
    }) {
        when (state) {
            is UpdateState.Available -> {
                Text(stringResource(R.string.upd_sizes, BuildConfig.VERSION_NAME, size(context, m.apk.size)),
                    style = DshType.xs13m, color = c.labelSecondary)
                if (!state.signerOk) Text(stringResource(R.string.upd_signer_mismatch), style = DshType.s14, color = c.error)
            }
            is UpdateState.History -> Text(stringResource(R.string.upd_latest_installed), style = DshType.xs13, color = c.labelSecondary)
            is UpdateState.Downloading -> UpdateProgress(state)
            is UpdateState.Verifying -> Busy(size(context, m.apk.size))
            is UpdateState.Ready -> Text(stringResource(if (state.cancelled) R.string.upd_install_cancelled else R.string.upd_ready_body), style = DshType.s14, color = c.labelSecondary)
            is UpdateState.AwaitingUnknownSources -> Text(stringResource(R.string.upd_awaiting), style = DshType.s14, color = c.labelSecondary)
            is UpdateState.Installing -> Busy(stringResource(R.string.upd_installing))
            is UpdateState.Failed -> Text(failureText(context, state.failure), style = DshType.s14, color = c.error)
            UpdateState.None -> {}
        }
        if (state is UpdateState.Available || state is UpdateState.History) {
            Notes(m)
        }
    }
}

@Composable
private fun Notes(m: UpdateManifest) {
    val language = LocalConfiguration.current.locales[0].language
    val releases = (m.earlierChanges + UpdateManifest.ReleaseChange(m.versionCode, m.versionName, m.notes))
        .sortedByDescending { it.versionCode }
        .distinctBy { it.versionCode }
    if (releases.isEmpty()) {
        Text(stringResource(R.string.upd_no_notes), style = DshType.xs13, color = Dsh.colors.labelSecondary)
        return
    }
    Column(Modifier.fillMaxWidth()) {
        releases.forEachIndexed { index, release ->
            if (index > 0) ReleaseBoundary(showOlderLabel = index == 1)
            val notes = release.notes[language] ?: release.notes["en"] ?: release.notes.values.firstOrNull()
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(release.versionName, style = DshType.base16m, color = Dsh.colors.labelPrimary)
                if (notes.isNullOrBlank()) Text(stringResource(R.string.upd_no_notes), style = DshType.xs13, color = Dsh.colors.labelSecondary)
                else DshMarkdown(notes, compact = true)
            }
        }
    }
}

@Composable
private fun ReleaseBoundary(showOlderLabel: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        HorizontalDivider(Modifier.weight(1f), color = Dsh.colors.borderL4)
        if (showOlderLabel) Text(stringResource(R.string.upd_older_versions), style = DshType.xxs12, color = Dsh.colors.labelTertiary)
        HorizontalDivider(Modifier.weight(1f), color = Dsh.colors.borderL4)
    }
}
@Composable
internal fun UpdateProgress(state: UpdateState.Downloading) {
    val context = LocalContext.current
    val c = Dsh.colors
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(state.amount(context), style = DshType.base16m, color = c.labelPrimary)
        val bar = Modifier.fillMaxWidth().height(6.dp)
        if (state.total > 0 && (state.source != null || state.done > 0)) {
            LinearProgressIndicator(progress = { (state.done.toFloat() / state.total).coerceIn(0f, 1f) },
                modifier = bar, color = c.brandPrimary, trackColor = c.bgModule, gapSize = 0.dp, drawStopIndicator = {})
        } else LinearProgressIndicator(modifier = bar, color = c.brandPrimary, trackColor = c.bgModule)
        Text(when {
            state.source == null -> stringResource(R.string.upd_preparing)
            state.retry -> stringResource(R.string.upd_reconnecting, state.source)
            else -> state.source
        }, style = DshType.xs13, color = c.labelSecondary)
    }
}

@Composable
private fun Busy(text: String) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Spinner(); Text(text, style = DshType.s14, color = Dsh.colors.labelSecondary)
}

fun failureText(context: Context, f: UpdateFailure): String = when (f) {
    is UpdateFailure.Network -> context.getString(R.string.upd_err_network, f.detail.take(200))
    is UpdateFailure.NoSpace -> context.getString(R.string.upd_err_space, size(context, f.needed))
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
