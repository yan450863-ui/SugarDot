package io.github.jackwener.dsh.feature.runtime

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.engine.LinuxExtension
import io.github.jackwener.dsh.core.engine.LinuxExtension.Module
import io.github.jackwener.dsh.core.engine.LinuxToolsLifecycle
import io.github.jackwener.dsh.core.engine.ProgrammingKit
import io.github.jackwener.dsh.core.engine.ProgrammingKit.State as KitState
import io.github.jackwener.dsh.core.engine.ProgrammingKit.Version as KitVersion
import io.github.jackwener.dsh.feature.settings.BuiltinSearchCard
import io.github.jackwener.dsh.feature.settings.SettingsPage

internal class ProgrammingKitCardState(linuxReady: Boolean, versions: ProgrammingKit.Versions) {
    val active = versions.active.takeIf { linuxReady }
    val remove = versions.removable.takeIf { linuxReady }
    val damaged = linuxReady && (versions.v2 == KitState.Broken || versions.state == KitState.Broken)
    val action = if (remove == null) R.string.module_install else R.string.module_update
    val removalWarning = if (versions.v1 == KitState.Installed && remove == KitVersion.V2)
        R.string.module_keep_previous else R.string.module_keep_projects
}

@Composable
internal fun LinuxExtensionHost(viewModel: LinuxSetupViewModel = hiltViewModel()) {
    val request by LinuxExtension.request.collectAsStateWithLifecycle()
    val mode = request ?: return
    LaunchedEffect(mode) { viewModel.refresh() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val active by LinuxToolsLifecycle.active.collectAsStateWithLifecycle()
    val editable = state.checked && !state.busy && active == 0
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), viewModel::importPackage)
    val dismiss = { LinuxExtension.dismiss() }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false, dismissOnClickOutside = false)) {
        SettingsPage(stringResource(R.string.overview_install), dismiss, actions = {
            DButton(stringResource(R.string.module_import), { picker.launch(arrayOf("*/*")) },
                variant = BtnVariant.Ghost, size = BtnSize.Sm, icon = R.drawable.dsw_upload_outline, enabled = editable)
        }) {
            val feedback = rememberFeedback()
            var failure by rememberSaveable { mutableStateOf<String?>(null) }
            LaunchedEffect(state.notice, state.busy) {
                if (state.busy) failure = null
                state.notice?.let { notice ->
                    failure = notice.text.takeIf { notice.failure }
                    feedback.show(notice.text, error = notice.failure)
                    viewModel.consume(notice)
                }
            }
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BuiltinSearchCard(initiallyExpanded = false)
                failure?.let { message ->
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(message, style = DshType.s14, color = Dsh.colors.error)
                    }
                }
                if (state.status.isNotBlank()) ModuleProgress(state, viewModel::cancelDownload)
                else if (active > 0) Text(stringResource(R.string.module_busy), style = DshType.xs13, color = Dsh.colors.labelSecondary)
                if (!state.checked) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Dsh.colors.info)
                    return@Column
                }
                val linux = state.ready && state.linuxOn
                val card = ProgrammingKitCardState(state.ready, state.kit)
                ModuleCard("Linux v2", R.drawable.dsw_database_outline,
                    if (state.repair) stringResource(R.string.module_damaged) else "Python · Shell · Git",
                    checked = linux, canSwitch = editable && state.ready,
                    onChange = { viewModel.setEnabled(Module.Linux, it) },
                    action = if (state.ready || state.repair) R.string.module_update else R.string.module_install,
                    canInstall = editable && (state.canDownload || state.cached), onInstall = viewModel::linux,
                    removable = state.ready || state.repair || state.cached, canRemove = editable,
                    onRemove = { viewModel.requestRemoval(Module.Linux) })
                val version = when {
                    card.active == KitVersion.V1 -> "V1 · Java"
                    card.active == KitVersion.V2 && state.kit.revision > 2 -> "V2." + (state.kit.revision - 2)
                    card.active == KitVersion.V2 -> "V2"
                    else -> null
                }
                ModuleCard(stringResource(R.string.module_android), R.drawable.dsw_code_outline,
                    when {
                        card.damaged -> listOfNotNull(version, stringResource(R.string.module_damaged)).joinToString(" · ")
                        !linux -> stringResource(R.string.module_need_linux)
                        card.active == KitVersion.V1 -> "V1 · Java"
                        else -> listOfNotNull(version, stringResource(R.string.module_kit_short)).joinToString(" · ")
                    },
                    checked = linux && card.active != null && state.androidOn,
                    canSwitch = editable && linux && card.active != null,
                    onChange = { viewModel.setEnabled(Module.Android, it) },
                    action = card.action, canInstall = editable && linux, onInstall = viewModel::android,
                    removable = card.remove != null, canRemove = editable,
                    onRemove = { viewModel.requestRemoval(Module.Android) }, signing = true)
            }
            state.confirm?.takeUnless { state.busy }?.let { action ->
                ModuleConfirmation(action, state, { viewModel.accept(action) }, viewModel::dismissConfirmation)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModuleCard(title: String, icon: Int, detail: String, checked: Boolean, canSwitch: Boolean,
    onChange: (Boolean) -> Unit, action: Int, canInstall: Boolean, onInstall: () -> Unit,
    removable: Boolean, canRemove: Boolean, onRemove: () -> Unit, signing: Boolean = false) {
    SettingsCard {
        SettingsRow(title, detail, divider = false, leading = { ModuleIcon(icon) }) {
            NamedSwitch(title, checked, canSwitch, onChange)
        }
        FlowRow(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (signing) ReleaseSigningEntry()
            if (removable) DButton(stringResource(R.string.module_uninstall), onRemove,
                variant = BtnVariant.Ghost, size = BtnSize.Sm, enabled = canRemove)
            DButton(stringResource(action), onInstall, size = BtnSize.Sm, enabled = canInstall)
        }
    }
}

@Composable
internal fun ModuleIcon(icon: Int) {
    val c = Dsh.colors
    SettingsRowIcon(icon, when (icon) {
        R.drawable.dsw_code_outline -> c.selectedInk
        R.drawable.dsw_globe_outline -> c.actionInk
        else -> c.positiveInk
    })
}

@Composable
private fun ModuleProgress(state: LinuxSetupState, cancel: () -> Unit) {
    SettingsCard {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(listOfNotNull(state.status, state.percent?.let { "$it%" }).joinToString("  "), Modifier.weight(1f),
                style = DshType.s14m, color = Dsh.colors.labelPrimary)
            if (state.transferring) DButton(stringResource(R.string.cancel), cancel, variant = BtnVariant.Ghost)
        }
        val bar = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
        if (state.percent == null) LinearProgressIndicator(bar, color = Dsh.colors.info)
        else LinearProgressIndicator(progress = { state.percent / 100f }, modifier = bar, color = Dsh.colors.info)
    }
}

@Composable
private fun ModuleConfirmation(action: ModuleAction, state: LinuxSetupState, accept: () -> Unit, dismiss: () -> Unit) {
    val cancel = stringResource(R.string.cancel)
    when (action) {
        ModuleAction.RemoveLinux, is ModuleAction.LoadLinux -> RiskConfirmDialog(
            stringResource(if (action == ModuleAction.RemoveLinux) R.string.module_remove_linux else R.string.module_replace_linux),
            stringResource(R.string.module_linux_warning), stringResource(R.string.module_saved),
            stringResource(R.string.module_confirm), cancel, accept, dismiss)
        is ModuleAction.RemoveKit -> DDialog(dismiss, stringResource(R.string.module_remove_kit, action.version), buttons = {
            DButton(cancel, dismiss, variant = BtnVariant.Ghost)
            DButton(stringResource(R.string.module_uninstall), accept, variant = BtnVariant.Danger)
        }) { Text(stringResource(ProgrammingKitCardState(state.ready, state.kit).removalWarning), style = DshType.s14) }
        is ModuleAction.LoadKit -> {
            val context = LocalContext.current
            val uri = LocalUriHandler.current
            val trouble = remember { mutableStateOf(false) }
            val terms = "https://developer.android.com/studio/terms"
            DDialog(dismiss, stringResource(R.string.module_android) + " " + action.plan.displayVersion, buttons = {
                DButton(cancel, dismiss, variant = BtnVariant.Ghost)
                DButton(stringResource(R.string.module_accept), accept)
            }) {
                Text(stringResource(R.string.module_kit_size, Formatter.formatShortFileSize(context, action.plan.size)), style = DshType.s14)
                Text(stringResource(R.string.module_sdk_terms), Modifier.pressable({
                    runCatching { uri.openUri(terms) }.onFailure { trouble.value = true }
                }).padding(vertical = 10.dp), color = Dsh.colors.actionInk, style = DshType.s14m)
                if (trouble.value) androidx.compose.foundation.text.selection.SelectionContainer { Text(terms, style = DshType.xs13) }
            }
        }
    }
}
