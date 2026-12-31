package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.designsystem.BoundedBottomSheet
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.ChoiceStrip
import io.github.jackwener.dsh.core.designsystem.DshType
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DRadioButton
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.core.workspace.SharedDirectoryState
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import io.github.jackwener.dsh.feature.sessiondetails.AgentExportModel
import io.github.jackwener.dsh.feature.sessiondetails.rememberConfigureAgentFolder
import kotlinx.coroutines.launch

@Composable
internal fun ChatFolderSettings(repository: WorkspaceRepository) {
    FolderOptions(repository, initiallyExternal = false)
}

@Composable
internal fun SettingsPill(left: Int, right: Int, second: Boolean, modifier: Modifier, select: (Boolean) -> Unit) {
    SettingsPill(listOf(left, right), if (second) 1 else 0, modifier) { select(it == 1) }
}

@Composable
internal fun SettingsPill(labels: List<Int>, selected: Int, modifier: Modifier, select: (Int) -> Unit) {
    ChoiceStrip(labels.map { stringResource(it) }, selected, modifier, tabs = false, onSelect = select)
}

@Composable
internal fun AgentFolderSheet(repository: WorkspaceRepository, initiallyExternal: Boolean = false, dismiss: () -> Unit) {
    BoundedBottomSheet(onDismissRequest = dismiss, containerColor = Dsh.colors.bgBase) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.chat_folders_title), style = DshType.l20, color = Dsh.colors.labelPrimary)
            FolderOptions(repository, initiallyExternal)
        }
    }
}

@Composable
private fun FolderOptions(repository: WorkspaceRepository, initiallyExternal: Boolean) {
    var external by rememberSaveable { mutableStateOf(initiallyExternal) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val index by repository.state.collectAsStateWithLifecycle()
    val projects = index.projects.filter { repository.isPrivateWorkspace(it.path) }
    val exportModel: AgentExportModel = hiltViewModel()
    val scope = rememberCoroutineScope()
    val status by repository.sharedDirectoryState.collectAsStateWithLifecycle()
    var externalFolder by remember(exportModel) { mutableStateOf(exportModel.export.destinationLabel()) }
    val refreshExternal = { externalFolder = exportModel.export.destinationLabel() }
    val configureExternal = rememberConfigureAgentFolder(onChanged = refreshExternal)
    LifecycleResumeEffect(repository, exportModel) {
        refreshExternal()
        scope.launch {
            repository.initializeSharedDirectory()
            exportModel.export.initializeDefault()
            refreshExternal()
        }
        onPauseOrDispose { }
    }

    val path = projects.find { it.id == index.selectedProjectId }?.path ?: repository.defaultChatsDirectory().path
    val root = repository.rootDirectory().path + "/"
    val internalFolder = if (path.startsWith(root)) "/${repository.rootDirectory().name}/" + path.removePrefix(root) else path
    val externalDescription = externalFolder?.let { stringResource(R.string.chat_folders_external_path, it) }
        ?: stringResource(R.string.agent_export_not_authorized)

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPill(R.string.agent_internal_tab, R.string.agent_external_tab, external, Modifier.fillMaxWidth()) { external = it }
        Text(if (external) externalDescription else internalFolder, style = DshType.base16, color = Dsh.colors.labelPrimary)
        Text(stringResource(if (external) R.string.agent_external_desc else R.string.agent_internal_desc),
            style = DshType.xs13, color = Dsh.colors.labelSecondary)
        if (external) {
            DButton(stringResource(R.string.drawer_configure_agent_folder), configureExternal, Modifier.fillMaxWidth())
        } else {
            if (status == SharedDirectoryState.Unavailable) {
                Text(stringResource(R.string.chat_folders_unavailable), style = DshType.xs13, color = Dsh.colors.error)
            }
            error?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
            val failed = stringResource(R.string.sugar_settings_save_failed)
            val feedback = rememberFeedback()
            SettingsCard(Modifier.selectableGroup()) {
                val choices = listOf(null to stringResource(R.string.agent_default_dir)) + projects.map { it.id to it.name }
                for ((id, label) in choices) {
                    val selected = id == index.selectedProjectId
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .selectable(selected, enabled = !saving, role = Role.RadioButton) {
                            if (selected || saving) return@selectable
                            saving = true
                            error = null
                            scope.launch {
                                try { repository.setSelectedProject(id) }
                                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                                catch (failure: Exception) {
                                    error = failure.localizedMessage ?: failed
                                    feedback.show(failed, error = true)
                                }
                                finally { saving = false }
                            }
                        }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, Modifier.weight(1f).padding(end = 12.dp), style = DshType.base16)
                        DRadioButton(selected, null, enabled = !saving)
                    }
                }
            }
        }
    }
}
