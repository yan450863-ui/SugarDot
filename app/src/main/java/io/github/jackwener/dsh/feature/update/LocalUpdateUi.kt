package io.github.jackwener.dsh.feature.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.findActivity
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.update.ApkProblem
import io.github.jackwener.dsh.core.update.AppUpdater
import io.github.jackwener.dsh.core.update.LocalUpdateFailure
import io.github.jackwener.dsh.core.update.LocalUpdateState
import io.github.jackwener.dsh.core.update.UpdateFailure

@Composable
internal fun LocalUpdateSettingsRow(updater: AppUpdater) {
    val context = LocalContext.current
    val feedback = rememberFeedback()
    val state by updater.localState.collectAsStateWithLifecycle()
    val contract = remember {
        object : ActivityResultContracts.OpenDocument() {
            override fun createIntent(context: Context, input: Array<String>): Intent =
                super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }
    }
    val pick = rememberLauncherForActivityResult(contract) { uri: Uri? -> uri?.let(updater::selectLocalApk) }
    val current = state
    val description = when (current) {
        LocalUpdateState.Idle -> stringResource(R.string.upd_local_pick)
        LocalUpdateState.Reading -> stringResource(R.string.upd_verifying)
        is LocalUpdateState.Ready -> stringResource(R.string.upd_local_ready, current.versionName)
        is LocalUpdateState.AwaitingPermission -> stringResource(R.string.upd_awaiting)
        is LocalUpdateState.Installing -> stringResource(R.string.upd_installing)
        is LocalUpdateState.Failed -> localFailureText(context, current.failure)
    }
    val canPick = current == LocalUpdateState.Idle || current is LocalUpdateState.Failed
    SettingsRow(stringResource(R.string.upd_local_title), description,
        titleColor = if (current is LocalUpdateState.Failed) Dsh.colors.error else Dsh.colors.labelPrimary,
        onClick = {
            if (canPick) {
                runCatching { pick.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }
                    .onFailure { feedback.show(context.getString(R.string.upd_local_picker_unavailable), error = true) }
            } else updater.showLocalPrompt()
        }) {
        if (canPick) DIcon(R.drawable.dsw_folder_open_outline, size = 20.dp, tint = Dsh.colors.actionInk,
            contentDescription = if (current is LocalUpdateState.Failed) stringResource(R.string.upd_local_pick) else null)
        else DIcon(R.drawable.dsw_chevron_right_outline, tint = Dsh.colors.labelSecondary,
            contentDescription = stringResource(R.string.upd_view))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalUpdateHost(updater: AppUpdater) {
    val context = LocalContext.current
    val prompt by updater.localPrompt.collectAsStateWithLifecycle()
    val state by updater.localState.collectAsStateWithLifecycle()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        updater.onLocalPermissionReturn(context.findActivity())
    }
    val current = state
    if (!prompt || current == LocalUpdateState.Idle) return
    val title = when (current) {
        is LocalUpdateState.Ready -> stringResource(R.string.upd_local_ready, current.versionName)
        is LocalUpdateState.Failed -> stringResource(R.string.upd_failed_title)
        else -> stringResource(R.string.upd_local_title)
    }
    DDialog(updater::hideLocalPrompt, title, buttons = {
        if (current is LocalUpdateState.Ready) {
            val feedback = rememberFeedback()
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DButton(stringResource(R.string.cancel), updater::discardLocalApk, variant = BtnVariant.Outline)
                DButton(stringResource(R.string.upd_install), onClick = {
                    if (updater.agentBusy()) feedback.show(context.getString(R.string.upd_local_wait_task), error = true)
                    else context.findActivity()?.let { activity -> updater.installLocal(activity) { permission.launch(it) } }
                })
            }
        } else {
            val close = if (current is LocalUpdateState.Failed) updater::discardLocalApk else updater::hideLocalPrompt
            DButton(stringResource(R.string.close), close, variant = BtnVariant.Outline)
        }
    }) {
        val text = when (current) {
            LocalUpdateState.Idle -> ""
            LocalUpdateState.Reading -> stringResource(R.string.upd_verifying)
            is LocalUpdateState.AwaitingPermission -> stringResource(R.string.upd_awaiting)
            is LocalUpdateState.Installing -> stringResource(R.string.upd_installing)
            is LocalUpdateState.Ready -> stringResource(if (current.cancelled) R.string.upd_install_cancelled else R.string.upd_local_ready_body)
            is LocalUpdateState.Failed -> localFailureText(context, current.failure)
        }
        val colors = Dsh.colors
        Text(text, style = DshType.s14, color = if (current is LocalUpdateState.Failed) colors.error else colors.labelSecondary)
    }
}

internal fun localFailureText(context: Context, failure: LocalUpdateFailure): String = when (failure) {
    LocalUpdateFailure.Read -> context.getString(R.string.upd_local_read_failed)
    LocalUpdateFailure.NoSpace -> context.getString(R.string.upd_local_space)
    is LocalUpdateFailure.AndroidVersion -> context.getString(R.string.upd_local_android, failure.requiredApi)
    is LocalUpdateFailure.Architecture -> context.getString(R.string.upd_local_architecture, failure.expected)
    LocalUpdateFailure.UnknownSourcesDenied -> failureText(context, UpdateFailure.UnknownSourcesDenied)
    is LocalUpdateFailure.Install -> failureText(context, UpdateFailure.Install(failure.status, failure.message))
    is LocalUpdateFailure.Apk -> when (val problem = failure.problem) {
        ApkProblem.Unreadable -> context.getString(R.string.upd_local_invalid)
        is ApkProblem.OtherPackage -> context.getString(R.string.upd_local_package, problem.packageName)
        is ApkProblem.NotNewer -> context.getString(R.string.upd_local_not_newer, problem.versionCode, problem.installed)
        ApkProblem.OtherSigner -> context.getString(R.string.upd_local_signer)
        is ApkProblem.WrongVersion -> context.getString(R.string.upd_local_invalid)
    }
}
