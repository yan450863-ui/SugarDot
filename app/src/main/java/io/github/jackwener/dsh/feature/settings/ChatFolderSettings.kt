package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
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
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.workspace.SharedDirectoryState
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import io.github.jackwener.dsh.feature.conversation.HomeViewModel
import io.github.jackwener.dsh.feature.sessiondetails.AgentExportModel
import io.github.jackwener.dsh.feature.sessiondetails.ProjectPicker
import io.github.jackwener.dsh.feature.sessiondetails.rememberConfigureAgentFolder
import kotlinx.coroutines.launch

@Composable
internal fun ChatFolderSettings(repository: WorkspaceRepository, home: HomeViewModel) {
    val exportModel: AgentExportModel = hiltViewModel()
    val scope = rememberCoroutineScope()
    val status by repository.sharedDirectoryState.collectAsStateWithLifecycle()
    val workspace by home.workspace.collectAsStateWithLifecycle()
    var externalFolder by remember(exportModel) { mutableStateOf(exportModel.export.destinationLabel()) }
    val refreshExternal = { externalFolder = exportModel.export.destinationLabel() }
    val configureExternal = rememberConfigureAgentFolder(onChanged = refreshExternal)
    LifecycleResumeEffect(repository, exportModel) {
        refreshExternal()
        scope.launch { repository.initializeSharedDirectory() }
        onPauseOrDispose { }
    }

    val internalFolder = repository.defaultChatsDirectory().path
    val internalDescription = if (status == SharedDirectoryState.Unavailable) {
        "$internalFolder\n${stringResource(R.string.chat_folders_unavailable)}"
    } else internalFolder
    val externalDescription = externalFolder?.let { stringResource(R.string.chat_folders_external_path, it) }
        ?: stringResource(R.string.agent_export_not_authorized)

    Spacer(Modifier.height(8.dp))
    SettingsCard {
        SettingsRow(stringResource(R.string.chat_folders_internal), internalDescription, divider = false)
        SettingsRow(stringResource(R.string.chat_folders_external), externalDescription, trailing = {
            DButton(stringResource(R.string.settings), configureExternal, variant = BtnVariant.Outline, size = BtnSize.Sm)
        })
    }
    if (workspace == null) {
        Spacer(Modifier.height(8.dp))
        ProjectPicker(home) { _, attachFolder, feedback ->
            SettingsCard {
                SettingsRow(stringResource(R.string.drawer_attach_project_folder), divider = false, onClick = attachFolder)
            }
            feedback()
        }
    }
}
