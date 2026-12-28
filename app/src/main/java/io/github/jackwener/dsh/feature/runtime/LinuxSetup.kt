package io.github.jackwener.dsh.feature.runtime

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
            val title = stringResource(R.string.module_import)
            Row(Modifier.heightIn(min = 48.dp).pressable({ picker.launch(arrayOf("*/*")) }, Radius.lg,
                enabled = editable).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val color = if (editable) Dsh.colors.info else Dsh.colors.labelCaption
                DIcon(R.drawable.dsw_upload_outline, size = 17.dp, tint = color)
                Text(title, style = DshType.s14m, color = color)
            }
        }) {
            val feedback = LocalFeedback.current
            LaunchedEffect(state.notice) {
                state.notice?.let { feedback?.show(it.text, it.failure); viewModel.consume(it) }
            }
            Column(Modifier.fillMaxWidth().navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BuiltinSearchCard()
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
                if (state.status.isNotBlank()) ModuleProgress(state, viewModel::cancelDownload)
                else if (active > 0) Text(stringResource(R.string.module_busy), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            }
            state.confirm?.takeUnless { state.busy }?.let { action ->
                ModuleConfirmation(action, state, { viewModel.accept(action) }, viewModel::dismissConfirmation)
            }
        }
    }
}

@Composable
private fun ModuleCard(title: String, icon: Int, detail: String, checked: Boolean, canSwitch: Boolean,
    onChange: (Boolean) -> Unit, action: Int, canInstall: Boolean, onInstall: () -> Unit,
    removable: Boolean, canRemove: Boolean, onRemove: () -> Unit, signing: Boolean = false) {
    var expanded by remember { mutableStateOf(false) }
    SettingsCard {
        SettingsRow(title, detail, onClick = if (signing) ({ expanded = !expanded }) else null,
            divider = false, leading = { ModuleIcon(icon) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
            if (signing) DIcon(if (expanded) R.drawable.dsw_chevron_up_outline else R.drawable.dsw_chevron_down_outline,
                Modifier.padding(end = 6.dp), size = 15.dp, tint = Dsh.colors.labelSecondary)
            Box(Modifier.semantics(mergeDescendants = true) { contentDescription = title }) {
                DSwitch(checked, onChange, canSwitch)
            }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            if (removable) ModuleActionButton(stringResource(R.string.module_uninstall), canRemove, false, onRemove)
            ModuleActionButton(stringResource(action), canInstall, true, onInstall)
        }
        if (signing && expanded) Box(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) { ReleaseSigningEntry() }
    }
}

@Composable
internal fun ModuleIcon(icon: Int) {
    val c = Dsh.colors
    val tone = when (icon) {
        R.drawable.dsw_code_outline -> c.kindTools
        R.drawable.dsw_globe_outline -> c.info
        else -> c.success
    }
    Box(Modifier.size(38.dp).background(tone.copy(alpha = .12f), RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
        DIcon(icon, size = 21.dp, tint = tone)
    }
}

@Composable
private fun ModuleActionButton(title: String, enabled: Boolean, primary: Boolean, click: () -> Unit) {
    val c = Dsh.colors
    Box(Modifier.heightIn(min = 48.dp).pressable(click, Radius.lg, enabled), contentAlignment = Alignment.Center) {
        Text(title, Modifier.background(if (primary) c.info.copy(alpha = if (enabled) .12f else .055f) else c.bgLayer1,
            RoundedCornerShape(14.dp)).padding(horizontal = 18.dp, vertical = 7.dp), style = DshType.s14m,
            color = if (!enabled) c.labelCaption else if (primary) c.info else c.labelSecondary)
    }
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
                }).padding(vertical = 10.dp), color = Dsh.colors.info, style = DshType.s14m)
                if (trouble.value) androidx.compose.foundation.text.selection.SelectionContainer { Text(terms, style = DshType.xs13) }
            }
        }
    }
}
