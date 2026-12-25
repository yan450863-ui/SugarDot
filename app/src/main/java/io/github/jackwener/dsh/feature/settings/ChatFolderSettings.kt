package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.designsystem.BoundedBottomSheet
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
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
import io.github.jackwener.dsh.core.workspace.SharedDirectoryState
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import io.github.jackwener.dsh.feature.sessiondetails.AgentExportModel
import io.github.jackwener.dsh.feature.sessiondetails.rememberConfigureAgentFolder
import kotlinx.coroutines.launch

@Composable
internal fun ChatFolderSettings(repository: WorkspaceRepository) {
    var open by rememberSaveable { mutableStateOf(true) }
    if (open) AgentFolderSheet(repository) { open = false }
    else DButton(stringResource(R.string.chat_folders_title), { open = true })
}

@Composable
internal fun SettingsPill(left: Int, right: Int, second: Boolean, modifier: Modifier, select: (Boolean) -> Unit) {
    SettingsPill(listOf(left, right), if (second) 1 else 0, modifier) { select(it == 1) }
}

@Composable
internal fun SettingsPill(labels: List<Int>, selected: Int, modifier: Modifier, select: (Int) -> Unit) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(50)
    Row(modifier.clip(shape).background(c.selector).padding(3.dp).selectableGroup()) {
        labels.forEachIndexed { index, label ->
            val active = selected == index
            Box(Modifier.weight(1f).heightIn(min = 40.dp).clip(shape)
                .then(if (active) Modifier.background(c.selectionAccent) else Modifier)
                .selectable(active, role = Role.Tab) { if (!active) select(index) }, contentAlignment = Alignment.Center) {
                Text(stringResource(label), style = DshType.s14m, color = if (active) c.onSelectionAccent else c.labelSecondary)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AgentFolderSheet(repository: WorkspaceRepository, initiallyExternal: Boolean = false, dismiss: () -> Unit) {
    var external by rememberSaveable { mutableStateOf(initiallyExternal) }
    var choosing by rememberSaveable { mutableStateOf(false) }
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
    val internalDescription = if (status == SharedDirectoryState.Unavailable) {
        "$internalFolder\n${stringResource(R.string.chat_folders_unavailable)}"
    } else internalFolder
    val externalDescription = externalFolder?.let { stringResource(R.string.chat_folders_external_path, it) }
        ?: stringResource(R.string.agent_export_not_authorized)

    BoundedBottomSheet(onDismissRequest = dismiss,
        containerColor = Dsh.colors.bgBase) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.chat_folders_title), style = DshType.l20, color = Dsh.colors.labelPrimary)
            SettingsPill(R.string.agent_internal_tab, R.string.agent_external_tab, external, Modifier.fillMaxWidth()) { external = it }
            Text(stringResource(if (external) R.string.agent_external_desc else R.string.agent_internal_desc),
                style = DshType.s14, color = Dsh.colors.labelPrimary)
            Text(if (external) externalDescription else internalDescription, style = DshType.xs13, color = Dsh.colors.labelSecondary)
            DButton(stringResource(R.string.settings), { if (external) configureExternal() else choosing = true }, modifier = Modifier.fillMaxWidth())
        }
    }
    if (choosing) {
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(onDismissRequest = { choosing = false }, title = { Text(stringResource(R.string.agent_internal_tab)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    val choices = listOf(null to stringResource(R.string.agent_default_dir)) + projects.map { it.id to it.name }
                    for ((id, label) in choices) {
                        val selected = id == index.selectedProjectId
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton) {
                            scope.launch {
                                try { repository.setSelectedProject(id); choosing = false }
                                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                                catch (failure: Exception) { error = failure.localizedMessage }
                            }
                        }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected, null)
                            Text(label, Modifier.padding(start = 12.dp))
                        }
                    }
                    error?.let { Text(it, color = Dsh.colors.error) }
                }
            }, confirmButton = { TextButton({ choosing = false }) { Text(stringResource(R.string.cancel)) } })
    }
}
