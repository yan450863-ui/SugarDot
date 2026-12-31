package io.github.jackwener.dsh.feature.sessiondetails

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.tools.hasAllFilesAccess
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.feature.conversation.HomeViewModel
import io.github.jackwener.dsh.core.workspace.ProjectEntry
import io.github.jackwener.dsh.core.workspace.WorkspaceFileEntry
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import io.github.jackwener.dsh.core.workspace.WorkspaceText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun ProjectPicker(
    vm: HomeViewModel,
    content: @Composable (onCreate: () -> Unit, onAttach: () -> Unit, feedback: @Composable () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val error by vm.workspaceError.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var instructions by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var creationError by remember { mutableStateOf<String?>(null) }
    var pendingFolder by remember { mutableStateOf<String?>(null) }
    fun attachFolder(path: String) = scope.launch {
        try {
            val project = vm.workspaceRepository.attachFolder(path)
            pendingFolder = null
            vm.selectProject(project.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            pendingFolder = path.takeIf { !hasAllFilesAccess(context) }
            vm.workspaceError.value = failure.message ?: failure.javaClass.simpleName
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            pendingFolder = null
            runCatching { vm.workspaceRepository.folderPath(uri) }
                .onSuccess { attachFolder(it) }
                .onFailure { vm.workspaceError.value = it.message ?: it.javaClass.simpleName }
        }
    }
    content({
        name = ""
        instructions = ""
        creationError = null
        creating = true
    }, { picker.launch(null) }) {
        error?.let { problem ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                Text(problem, style = DshType.xs13, color = Dsh.colors.error)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!hasAllFilesAccess(context)) StoragePermissionButton(onGranted = {
                        vm.workspaceError.value = null
                        pendingFolder?.let { attachFolder(it) }
                    })
                    DButton("关闭提示", { pendingFolder = null; vm.workspaceError.value = null }, variant = BtnVariant.Ghost)
                }
            }
        }
    }
    if (creating) DDialog({ if (!busy) creating = false }, stringResource(R.string.drawer_create_project), buttons = {
        DButton("取消", { creating = false }, enabled = !busy, variant = BtnVariant.Ghost)
        DButton("创建", {
            busy = true
            creationError = null
            scope.launch {
                try {
                    val project = vm.workspaceRepository.createProject(name, instructions = instructions)
                    vm.selectProject(project.id)
                    creating = false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    creationError = failure.message ?: failure.javaClass.simpleName
                } finally {
                    busy = false
                }
            }
        }, enabled = !busy && name.isNotBlank())
    }) {
        DInput(name, { name = it }, placeholder = "项目名称")
        Text("${vm.workspaceRepository.rootDirectory().path}/${name.ifBlank { "项目名称" }}", style = DshType.xs13)
        DInput(instructions, { instructions = it }, placeholder = "项目目标与约定（可选，保存到 AGENTS.md）", singleLine = false)
        creationError?.let { problem ->
            Text(problem, style = DshType.xs13, color = Dsh.colors.error)
        }
    }
}

@Composable
internal fun ProjectSettingsDialog(project: ProjectEntry, repository: WorkspaceRepository, canChangeDirectory: () -> Boolean, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val unavailable = stringResource(R.string.sugar_drawer_directory_busy)
    var requestedPath by remember(project.id) { mutableStateOf(project.path) }
    var loadedPath by remember(project.id) { mutableStateOf<String?>(null) }
    var rule by remember(project.id) { mutableStateOf<WorkspaceText?>(null) }
    var text by remember(project.id) { mutableStateOf("") }
    var issue by remember(project.id) { mutableStateOf<String?>(null) }
    var saving by remember(project.id) { mutableStateOf(false) }
    var selecting by remember(project.id) { mutableStateOf(false) }
    var reload by remember(project.id) { mutableIntStateOf(0) }
    val external = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                val path = repository.folderPath(uri)
                selecting = false
                requestedPath = path
            } catch (failure: Exception) {
                issue = failure.localizedMessage ?: failure.javaClass.simpleName
            }
        }
    }
    LaunchedEffect(project.id, requestedPath, reload) {
        issue = null
        loadedPath = null
        rule = null
        try {
            val (path, source) = repository.inspectProjectDirectory(requestedPath)
            rule = source
            text = source.text
            loadedPath = path
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { issue = failure.localizedMessage ?: failure.javaClass.simpleName }
    }
    if (selecting) {
        PrivateProjectFolderDialog(repository, onDismiss = { selecting = false }, onExternal = { external.launch(null) }) {
            selecting = false
            requestedPath = it
        }
        return
    }
    DDialog({ if (!saving) onDismiss() }, stringResource(R.string.sugar_drawer_project_settings), buttons = {
        DButton(stringResource(R.string.cancel), onDismiss, enabled = !saving, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.save), {
            val source = rule ?: return@DButton
            val path = loadedPath ?: return@DButton
            if (path != project.path && !canChangeDirectory()) {
                issue = unavailable
                return@DButton
            }
            saving = true
            issue = null
            scope.launch {
                try {
                    repository.saveProjectSettings(project.id, project.path, path, text, source.revision)
                    onDismiss()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { issue = failure.localizedMessage ?: failure.javaClass.simpleName }
                finally { saving = false }
            }
        }, enabled = !saving && loadedPath != null && rule?.let { !it.truncated && (it.text != text || loadedPath != project.path) } == true)
    }) {
        Text(project.name, style = DshType.s14m, color = Dsh.colors.labelPrimary)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.sugar_drawer_project_folder), style = DshType.s14m, color = Dsh.colors.labelPrimary)
            Text(loadedPath ?: requestedPath, style = DshType.mono11)
            DButton(stringResource(R.string.sugar_drawer_choose_folder), {
                if (!canChangeDirectory()) issue = unavailable else selecting = true
            }, variant = BtnVariant.Outline, enabled = !saving)
            if (loadedPath != null && loadedPath != project.path) Text(stringResource(R.string.sugar_drawer_directory_note), style = DshType.xs13)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.project_rule_title) + " · AGENTS.md", style = DshType.s14m, color = Dsh.colors.labelPrimary)
            Text(stringResource(R.string.project_rule_scope), style = DshType.xs13)
            when {
                rule?.truncated == true -> Text(stringResource(R.string.sd_rule_too_large), style = DshType.xs13)
                rule != null -> DInput(text, { if (!saving) text = it }, singleLine = false, minHeight = 112.dp)
            }
        }
        issue?.let {
            Text(it, style = DshType.xs13, color = Dsh.colors.error)
            if (rule == null) {
                if (!hasAllFilesAccess(LocalContext.current)) StoragePermissionButton(onGranted = { reload++ })
                else DButton(stringResource(R.string.retry), { reload++ }, variant = BtnVariant.Ghost)
            }
        }
    }
}

@Composable
private fun PrivateProjectFolderDialog(repository: WorkspaceRepository, onDismiss: () -> Unit, onExternal: () -> Unit, onSelect: (String) -> Unit) {
    var path by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<WorkspaceFileEntry>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(path) {
        entries = null
        problem = null
        try { entries = repository.listPrivateProjectDirectories(path) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { problem = failure.localizedMessage ?: failure.javaClass.simpleName }
    }
    DDialog(onDismiss, stringResource(R.string.sugar_drawer_choose_folder), buttons = {
        DButton(stringResource(R.string.cancel), onDismiss, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.sugar_drawer_use_folder), { onSelect(File(repository.rootDirectory(), path).path) },
            enabled = path.isNotEmpty() && path != repository.defaultChatsDirectory().name && entries != null)
    }) {
        Text(if (path.isEmpty()) "/${repository.rootDirectory().name}" else "/${repository.rootDirectory().name}/$path", style = DshType.mono11)
        DButton(stringResource(R.string.sugar_drawer_shared_folder), onExternal, variant = BtnVariant.Ghost)
        DirectoryItems(path, entries, problem, onUp = { path = path.substringBeforeLast('/', "") }) { path = it.relativePath }
    }
}

@Composable
internal fun ProjectFilesDialog(project: ProjectEntry?, repository: WorkspaceRepository, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var path by remember(project?.id) { mutableStateOf("") }
    var entries by remember(project?.id) { mutableStateOf<List<WorkspaceFileEntry>?>(null) }
    var problem by remember(project?.id) { mutableStateOf<String?>(null) }
    var selected by remember(project?.id) { mutableStateOf<WorkspaceFileEntry?>(null) }
    var retry by remember(project?.id) { mutableIntStateOf(0) }
    LaunchedEffect(project?.id, path, retry) {
        entries = null
        problem = null
        try { entries = repository.listProjectFiles(project?.id, path) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { problem = failure.localizedMessage ?: failure.javaClass.simpleName }
    }
    val file = selected
    if (file != null) {
        ReadOnlyFilePreview(file.name, file.relativePath, { selected = null }, browserUri = {
            val target = repository.projectFileFor(project?.id, file.relativePath)
            check(target.isFile)
            io.github.jackwener.dsh.core.platform.Workspace.documentUri(context, target)
                ?: androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", target)
        }) {
            projectPreview(repository.projectFileFor(project?.id, file.relativePath))
        }
        return
    }
    DDialog(onDismiss, project?.name ?: stringResource(R.string.sugar_drawer_default_group), buttons = {
        DButton(stringResource(R.string.close), onDismiss, variant = BtnVariant.Outline)
    }) {
        Text(listOf(project?.path ?: repository.defaultChatsDirectory().path, path).filter(String::isNotEmpty).joinToString("/"), style = DshType.mono11)
        DirectoryItems(path, entries, problem, onUp = { path = path.substringBeforeLast('/', "") }) { entry ->
            if (entry.isDirectory) path = entry.relativePath else selected = entry
        }
        if (problem != null) {
            if (project != null && !hasAllFilesAccess(LocalContext.current)) StoragePermissionButton(onGranted = { retry++ })
            else DButton(stringResource(R.string.retry), { retry++ }, variant = BtnVariant.Ghost)
        }
    }
}

@Composable
private fun DirectoryItems(path: String, entries: List<WorkspaceFileEntry>?, error: String?, onUp: () -> Unit, onEntry: (WorkspaceFileEntry) -> Unit) {
    if (path.isNotEmpty()) DirectoryRow(stringResource(R.string.sd_parent), R.drawable.dsw_chevron_left_outline, onUp)
    when {
        error != null -> Text(error, style = DshType.xs13, color = Dsh.colors.error)
        entries == null -> Text(stringResource(R.string.loading), style = DshType.xs13)
        entries.isEmpty() -> Text(stringResource(R.string.sd_empty_folder), style = DshType.xs13)
        else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
            items(entries, key = { it.relativePath }) { entry ->
                val label = if (entry.isSymlink) entry.name + " · " + stringResource(R.string.sd_symbolic_link) else entry.name
                DirectoryRow(label, if (entry.isDirectory) R.drawable.dsw_folder_close else R.drawable.dsw_code_outline,
                    { onEntry(entry) }, interactive = !entry.isSymlink)
            }
        }
    }
}

@Composable
private fun DirectoryRow(label: String, icon: Int, onClick: () -> Unit, interactive: Boolean = true) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).pressable(onClick, Radius.md, enabled = interactive).padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        DIcon(icon, size = 18.dp, tint = Dsh.colors.labelSecondary)
        Text(label, Modifier.weight(1f), style = DshType.s14, color = Dsh.colors.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
