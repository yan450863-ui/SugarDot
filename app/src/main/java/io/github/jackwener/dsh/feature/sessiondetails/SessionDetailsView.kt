package io.github.jackwener.dsh.feature.sessiondetails

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.tools.hasAllFilesAccess
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.CodeCard
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.feature.settings.PermissionCatalog
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.KeyValue
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.LoggedEvent
import io.github.jackwener.dsh.core.session.ResolvedModel
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.core.session.TurnCommandResult
import io.github.jackwener.dsh.core.session.TurnCommandState
import io.github.jackwener.dsh.core.session.commandResults
import io.github.jackwener.dsh.core.session.textOf
import io.github.jackwener.dsh.core.workspace.WorkspaceBinding
import io.github.jackwener.dsh.core.workspace.WorkspaceChange
import io.github.jackwener.dsh.core.workspace.WorkspaceChangeSet
import io.github.jackwener.dsh.core.workspace.WorkspaceChanges
import io.github.jackwener.dsh.core.workspace.WorkspaceFileEntry
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import io.github.jackwener.dsh.core.workspace.ConversationInstructions
import io.github.jackwener.dsh.feature.conversation.HomeViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

@HiltViewModel
internal class SessionDetailsStateModel @Inject constructor(val changes: WorkspaceChanges) : ViewModel() {
    private val drafts = mutableMapOf<String, RuleDraft>()
    fun draft(sessionId: String): RuleDraft = drafts.getOrPut(sessionId) { RuleDraft() }
}

internal class RuleDraft {
    var text by mutableStateOf("")
    var dirty by mutableStateOf(false)
}

@Composable
fun SessionDetailsView(vm: HomeViewModel, repository: WorkspaceRepository, onBack: () -> Unit) {
    val currentId by vm.currentId.collectAsStateWithLifecycle()
    val preparingSessions by vm.preparingWorkspaces.collectAsStateWithLifecycle()
    val workspaceError by vm.workspaceError.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val binding by vm.currentWorkspace.collectAsStateWithLifecycle()
    val workspaceIndex by repository.state.collectAsStateWithLifecycle()
    val statuses by vm.rowStatus.collectAsStateWithLifecycle()
    val rawDetails by vm.workspaceDetails.collectAsStateWithLifecycle()
    val tab by vm.detailsTab.collectAsStateWithLifecycle()
    val turnReview by vm.turnReview.collectAsStateWithLifecycle()
    val projection by vm.conversationBySession.collectAsStateWithLifecycle()
    val conversation = projection?.takeIf { it.first == live.sessionId }?.second ?: Conversation()
    val focusedTurnKey = turnReview?.takeIf { tab == 1 && it.sessionId == live.sessionId }?.turnKey
    val model by vm.model.collectAsStateWithLifecycle()
    val state: SessionDetailsStateModel = hiltViewModel()
    val details = remember(rawDetails) { SessionDetailsData.from(rawDetails) }
    val displayedSessionId = live.sessionId
    val pages = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    var refresh by remember(live.sessionId) { mutableIntStateOf(0) }
    var promote by remember(live.sessionId) { mutableStateOf(false) }
    var promoteBusy by remember(live.sessionId) { mutableStateOf(false) }
    var promoteError by remember(live.sessionId) { mutableStateOf<String?>(null) }
    var snapshotChoice by remember(live.sessionId) { mutableStateOf<String?>(null) }
    var changePreview by remember(live.sessionId, binding?.rootPath) { mutableStateOf<String?>(null) }
    val title = when (tab) {
        1 -> R.string.sd_changes
        2 -> R.string.header_internal
        3 -> R.string.sd_instructions
        4 -> R.string.sd_context
        else -> R.string.developer_tools_title
    }
    val remote = live.hostId != null
    val needsWorkspace = tab != 4
    val preparing = currentId != live.sessionId || (needsWorkspace && currentId in preparingSessions)
    val workspaceRunning = live.running || binding?.rootPath?.let { root ->
        workspaceIndex.bindings.values.any { candidate -> candidate.rootPath == root &&
            statuses[candidate.sessionId]?.let { it != RowStatus.Idle } == true }
    } == true
    LaunchedEffect(currentId, live.running, tab, refresh, preparing, snapshotChoice) {
        if (needsWorkspace && !preparing) {
            try { vm.awaitWorkspace(currentId); vm.refreshWorkspaceDetails(snapshotChoice) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        }
    }
    Column(Modifier.fillMaxSize().background(Dsh.colors.bgBase).statusBarsPadding().navigationBarsPadding().imePadding()
        .padding(horizontal = 10.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(R.drawable.dsw_chevron_left_outline, onBack, contentDescription = stringResource(R.string.sd_back))
            Text(stringResource(title), Modifier.weight(1f).padding(horizontal = 4.dp),
                style = DshType.base16m, color = Dsh.colors.labelPrimary)
            if (tab == 2 && !remote && binding?.projectId == null) DButton(stringResource(R.string.sd_make_project), { promote = true },
                size = BtnSize.Sm, variant = BtnVariant.Ghost, enabled = !workspaceRunning && !preparing)
            if (needsWorkspace) IconBtn(R.drawable.dsw_refresh_outline, { refresh++ }, contentDescription = stringResource(R.string.sd_refresh))
        }
        Column(Modifier.weight(1f).fillMaxWidth().clip(Radius.lg).background(Dsh.colors.floating)) {
            if (preparing) {
                Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(R.string.sd_preparing_workspace), style = DshType.xs13)
                }
            } else {
                if (needsWorkspace) workspaceError?.let { ErrorMessage(it) }
                Box(Modifier.weight(1f)) {
                    val pageKey = "${live.sessionId}/$tab"
                    pages.SaveableStateProvider(focusedTurnKey?.let { "$pageKey/review/$it" } ?: pageKey) {
                        when (tab) {
                            1 -> if (remote) EmptyMessage(R.string.sd_remote_files) else
                                ChangesTab(live.sessionId, state.changes, refresh, conversation, focusedTurnKey, binding?.rootPath, workspaceRunning) { changePreview = it }
                            2 -> if (remote) EmptyMessage(R.string.sd_remote_files) else FilesTab(live.sessionId, binding, repository, workspaceRunning, refresh,
                                ensureReady = { vm.ensureWorkspace(displayedSessionId) })
                            3 -> if (remote) EmptyMessage(R.string.sd_remote_instructions) else InstructionsTab(live.sessionId, vm.conversationInstructions, details, refresh,
                                state.draft(live.sessionId), live.running, onRefresh = { snapshotChoice = null; refresh++ },
                                onSnapshot = { snapshotChoice = it })
                            5 -> DeveloperTab(vm, live.sessionId, live.events, !remote, live.running, binding?.rootPath) { changePreview = it }
                            else -> ContextTab(conversation, model, live.events)
                        }
                    }
                }
            }
        }
    }
    val currentRoot = binding?.rootPath
    if (!remote && currentRoot != null) changePreview?.let { path ->
        WorkspaceFilePreview(repository, displayedSessionId, currentRoot, path,
            ensureReady = { vm.ensureWorkspace(displayedSessionId) }, onDismiss = { changePreview = null })
    }
    if (promote) {
        var name by remember { mutableStateOf(live.title) }
        DDialog({ if (!promoteBusy) promote = false }, stringResource(R.string.sd_make_project), buttons = {
            DButton(stringResource(R.string.sd_cancel), { promote = false }, variant = BtnVariant.Outline, enabled = !promoteBusy)
            DButton(stringResource(R.string.sd_save), {
                promoteBusy = true
                promoteError = null
                scope.launch {
                    try {
                        vm.ensureWorkspace(displayedSessionId)
                        repository.promote(displayedSessionId, name.trim())
                        promote = false
                        refresh++
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { promoteError = failure.message ?: failure.javaClass.simpleName }
                    finally { promoteBusy = false }
                }
            }, enabled = !promoteBusy && !preparing && !workspaceRunning && name.isNotBlank())
        }) {
            DInput(name, { name = it }, placeholder = stringResource(R.string.sd_project_name))
            Text(stringResource(R.string.sd_make_project_note), style = DshType.xs13)
            promoteError?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
        }
    }
}

private enum class FileAction { File, Rename, Delete }

private enum class NewFileType(val extension: String? = null) {
    Default, Txt("txt"), Markdown("md"), Json("json"), Html("html"), Svg("svg"), Folder;

    fun fileName(rawName: String): String {
        val name = WorkspaceFiles.validName(rawName)
        if (this == Folder) return name
        val dot = name.lastIndexOf('.')
        if (this == Default) return if (dot >= 0 && dot < name.lastIndex) name else "${name.trimEnd('.')}.txt"
        val stem = if (dot > 0) name.substring(0, dot) else name
        return "$stem.$extension"
    }
}

@Composable
internal fun rememberExternalBrowser(onChanged: () -> Unit = {}, onError: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val export = hiltViewModel<AgentExportModel>().export
    val configure = rememberConfigureAgentFolder(onChanged)
    val browse = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    val message = stringResource(R.string.sd_external_folder_unavailable)
    return launch@{
        val folder = export.destination() ?: return@launch configure()
        val uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(folder.tree), folder.documentId)
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: ActivityNotFoundException) {
            try {
                browse.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(DocumentsContract.EXTRA_INITIAL_URI, uri))
            } catch (_: ActivityNotFoundException) { onError(message) }
            catch (_: SecurityException) { onError(message) }
        } catch (_: SecurityException) { onError(message) }
    }
}

@Composable
private fun FilesTab(sessionId: String, binding: WorkspaceBinding?, repository: WorkspaceRepository, running: Boolean, externalRefresh: Int,
    ensureReady: suspend () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val agentExport: AgentExportModel = hiltViewModel()
    var directory by rememberSaveable(sessionId) { mutableStateOf("") }
    var recent by rememberSaveable(sessionId) { mutableStateOf(false) }
    var searchOpen by rememberSaveable(sessionId) { mutableStateOf(false) }
    var query by rememberSaveable(sessionId) { mutableStateOf("") }
    var entries by remember(sessionId) { mutableStateOf<List<WorkspaceFileEntry>>(emptyList()) }
    var refresh by remember(sessionId) { mutableIntStateOf(0) }
    var busy by remember(sessionId) { mutableStateOf(false) }
    var error by remember(sessionId) { mutableStateOf<String?>(null) }
    var listError by remember(sessionId) { mutableStateOf<String?>(null) }
    var previewPath by rememberSaveable(sessionId, binding?.rootPath) { mutableStateOf<String?>(null) }
    var action by remember(sessionId) { mutableStateOf<FileAction?>(null) }
    var selected by remember(sessionId) { mutableStateOf<WorkspaceFileEntry?>(null) }
    var menuEntry by remember(sessionId) { mutableStateOf<WorkspaceFileEntry?>(null) }
    var exportPath by rememberSaveable(sessionId) { mutableStateOf<String?>(null) }
    var importDirectory by rememberSaveable(sessionId) { mutableStateOf("") }
    val missingFile = stringResource(R.string.sd_file_unavailable)
    val openExternal = rememberExternalBrowser { error = it }
    fun externalUri(): Uri? = agentExport.export.destination()?.let {
        DocumentsContract.buildDocumentUriUsingTree(Uri.parse(it.tree), it.documentId)
    }
    fun closeSearch() { searchOpen = false; query = "" }
    BackHandler(searchOpen && previewPath == null && action == null && menuEntry == null) { closeSearch() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    fun runOperation(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { ensureReady(); block(); refresh++ }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message ?: failure.javaClass.simpleName }
            finally { busy = false }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) runOperation {
            for (uri in uris) repository.importUri(sessionId, uri, importDirectory)
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val path = exportPath
        exportPath = null
        val uri = result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK }
        if (uri != null && path != null) runOperation { repository.export(sessionId, path, uri) }
    }
    fun exportFile(path: String, name: String, mimeType: String) {
        exportPath = path
        try {
            exporter.launch(workspaceExportIntent(name, mimeType).apply {
                if (mimeType == "application/zip") externalUri()?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, it) }
            })
        } catch (failure: android.content.ActivityNotFoundException) {
            exportPath = null
            error = failure.localizedMessage ?: missingFile
        }
    }
    LaunchedEffect(sessionId, binding?.rootPath, directory, refresh, externalRefresh) {
        if (binding == null) { entries = emptyList(); return@LaunchedEffect }
        try { ensureReady(); entries = repository.listFiles(sessionId, directory, showHidden = true); listError = null }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { entries = emptyList(); listError = failure.message ?: failure.javaClass.simpleName }
    }
    val filtered = remember(entries, query, recent) {
        val matching = entries.filter { it.name.contains(query, ignoreCase = true) }
        if (recent) matching.sortedByDescending { it.modifiedAt }
        else matching.sortedWith(compareByDescending<WorkspaceFileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!searchOpen) {
                if (directory.isNotEmpty()) IconBtn(R.drawable.dsw_chevron_left_outline,
                    { directory = directory.substringBeforeLast('/', "") }, contentDescription = stringResource(R.string.sd_parent))
                Text(directory.ifEmpty { stringResource(R.string.sd_project_root) }, Modifier.weight(1f).padding(4.dp),
                    style = DshType.xs13, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Segmented(listOf(stringResource(R.string.sd_filter_all), stringResource(R.string.sd_filter_recent)),
                if (recent) 1 else 0, { recent = it == 1 }, compact = true)
            FileSearchField(searchOpen, query, { query = it }, if (searchOpen) Modifier.weight(1f) else Modifier.width(0.dp))
            IconBtn(if (searchOpen) R.drawable.dsw_close_outline else R.drawable.dsw_search_outline,
                { if (searchOpen) closeSearch() else searchOpen = true },
                contentDescription = stringResource(if (searchOpen) R.string.sd_close_search else R.string.sd_search))
        }
        val currentRoot = binding?.rootPath
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(Radius.panel).background(Dsh.colors.bgLayer2).border(Hairline, Dsh.colors.borderL3, Radius.panel)
            .padding(horizontal = 12.dp, vertical = 4.dp)) {
            Text(stringResource(R.string.sugar_internal_folder_explained), Modifier.padding(top = 6.dp),
                style = DshType.xxs12, color = Dsh.colors.labelSecondary)
            FileActionRow(R.drawable.dsw_folder_open_outline) {
                DButton(stringResource(R.string.sd_import), {
                    importDirectory = directory.ifEmpty { "attachments" }
                    importer.launch(arrayOf("*/*"))
                }, size = BtnSize.Sm, variant = BtnVariant.Outline, enabled = !busy && !running)
                DButton(stringResource(R.string.sd_new_file), { selected = null; action = FileAction.File },
                    size = BtnSize.Sm, variant = BtnVariant.Outline, enabled = !busy && !running)
                if (directory.isEmpty() && entries.any { it.name == ".sugardot-progress.json" }) {
                    DButton(stringResource(R.string.project_progress_title), { previewPath = ".sugardot-progress.json" },
                        size = BtnSize.Sm, variant = BtnVariant.Outline, enabled = !busy)
                }
            }
            androidx.compose.material3.HorizontalDivider(color = Dsh.colors.borderL1)
            Text(stringResource(R.string.sugar_external_folder_explained), Modifier.padding(top = 6.dp),
                style = DshType.xxs12, color = Dsh.colors.labelSecondary)
            FileActionRow(R.drawable.dsw_download_outline) {
                DButton(stringResource(R.string.sd_export_folder), {
                    currentRoot?.let {
                        exportFile(directory, (directory.substringAfterLast('/').ifEmpty { File(it).name }) + ".zip", "application/zip")
                    }
                }, size = BtnSize.Sm, variant = BtnVariant.Outline, enabled = currentRoot != null && !busy && !running)
                DButton(stringResource(R.string.sd_open_external_folder), { error = null; openExternal() },
                    size = BtnSize.Sm, variant = BtnVariant.Outline, enabled = !busy)
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        (error ?: listError)?.let { ErrorMessage(it) }
        if ((error != null || listError != null || binding == null) && !hasAllFilesAccess(context)) StoragePermissionButton()
        if (running) Text(stringResource(R.string.sd_running_files), Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            style = DshType.xxs12, color = Dsh.colors.labelTertiary)
        if (filtered.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth()) {
            EmptyMessage(if (binding == null) R.string.sd_no_workspace else R.string.sd_empty_folder)
        }
        else LazyColumn(Modifier.weight(1f).padding(top = 8.dp)) {
            items(filtered, key = { it.relativePath }) { entry ->
                Row(Modifier.fillMaxWidth().pressable({
                    if (entry.isDirectory && !entry.isSymlink) directory = entry.relativePath
                    else previewPath = entry.relativePath
                }, enabled = !busy, onClickLabel = stringResource(if (entry.isDirectory) R.string.sd_open_folder else R.string.sd_open))
                    .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    DIcon(if (entry.isDirectory) R.drawable.dsw_folder_open_outline else R.drawable.dsw_inspect_outline,
                        size = 20.dp, tint = Dsh.colors.labelSecondary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(entry.name, style = DshType.s14, color = Dsh.colors.labelPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        Text(listOfNotNull(if (entry.isDirectory) null else sizeText(entry.size), timeText(entry.modifiedAt),
                            if (entry.isSymlink) stringResource(R.string.sd_symbolic_link) else null).joinToString(" · "),
                            style = DshType.xxs12, color = Dsh.colors.labelTertiary)
                    }
                    if (entry.isDirectory) Box {
                        IconBtn(R.drawable.dsw_ellipsis_outline, { menuEntry = entry }, enabled = !busy,
                            contentDescription = stringResource(R.string.sd_file_actions))
                        DMenu(menuEntry?.relativePath == entry.relativePath, { menuEntry = null }) {
                            MenuItem(stringResource(R.string.sd_export), {
                                menuEntry = null
                                exportFile(entry.relativePath, entry.name + ".zip", "application/zip")
                            })
                            if (!running) {
                                MenuItem(stringResource(R.string.sd_rename), { selected = entry; action = FileAction.Rename; menuEntry = null })
                                MenuItem(stringResource(R.string.sd_delete), { selected = entry; action = FileAction.Delete; menuEntry = null })
                            }
                        }
                    }
                }
            }
        }
    }
    if (binding != null) previewPath?.let { path ->
        WorkspaceFilePreview(repository, sessionId, binding.rootPath, path, ensureReady,
            onDismiss = { previewPath = null },
            onRename = if (running || busy) null else { entry -> selected = entry; action = FileAction.Rename; previewPath = null },
            onDelete = if (running || busy) null else { entry -> selected = entry; action = FileAction.Delete; previewPath = null })
    }
    action?.let { current ->
        var name by remember(current, selected?.relativePath) { mutableStateOf(selected?.name.orEmpty()) }
        var type by remember(current) { mutableStateOf(NewFileType.Default) }
        val title = when (current) {
            FileAction.File -> R.string.sd_new_file
            FileAction.Rename -> R.string.sd_rename
            FileAction.Delete -> R.string.sd_delete
        }
        DDialog({ if (!busy) action = null }, stringResource(title), buttons = {
            DButton(stringResource(R.string.sd_cancel), { action = null }, variant = BtnVariant.Outline, enabled = !busy)
            DButton(stringResource(if (current == FileAction.Delete) R.string.sd_delete else R.string.sd_save), {
                runOperation {
                    when (current) {
                        FileAction.File -> if (type == NewFileType.Folder) repository.createFolder(sessionId, directory, type.fileName(name))
                            else repository.createFile(sessionId, directory, type.fileName(name))
                        FileAction.Rename -> repository.rename(sessionId, selected!!.relativePath, name.trim())
                        FileAction.Delete -> repository.delete(sessionId, selected!!.relativePath)
                    }
                    action = null
                }
            }, enabled = !busy && !running && (current == FileAction.Delete || name.isNotBlank()),
                variant = if (current == FileAction.Delete) BtnVariant.Danger else BtnVariant.Primary)
        }) {
            if (current == FileAction.Delete) Text(stringResource(R.string.sd_delete_confirm, selected?.name.orEmpty()), style = DshType.s14)
            else if (current == FileAction.File) {
                var typesOpen by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DInput(name, { name = it }, Modifier.weight(1f), placeholder = stringResource(R.string.sd_file_name))
                    Box {
                        DButton(type.label(), { typesOpen = true }, size = BtnSize.Sm, variant = BtnVariant.Outline,
                            enabled = !busy, icon = R.drawable.dsw_chevron_down_outline)
                        DMenu(typesOpen, { typesOpen = false }) {
                            NewFileType.entries.forEach { option -> MenuItem(option.label(), { type = option; typesOpen = false }, selected = option == type) }
                        }
                    }
                }
            } else DInput(name, { name = it }, placeholder = stringResource(R.string.sd_name))
            error?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
        }
    }
}

@Composable
private fun FileSearchField(open: Boolean, query: String, onChange: (String) -> Unit, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.CenterEnd) {
        AnimatedVisibility(open,
            enter = expandHorizontally(expandFrom = Alignment.End),
            exit = shrinkHorizontally(shrinkTowards = Alignment.End)) {
            val focus = remember { FocusRequester() }
            val keyboard = LocalSoftwareKeyboardController.current
            DInput(query, onChange, Modifier.focusRequester(focus), placeholder = stringResource(R.string.sd_search), minHeight = 36.dp)
            LaunchedEffect(open) {
                if (open) {
                    focus.requestFocus()
                    withFrameNanos { }
                    keyboard?.show()
                }
            }
        }
    }
}

@Composable
private fun FileActionRow(icon: Int, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DIcon(icon, size = 20.dp, tint = Dsh.colors.link)
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun NewFileType.label(): String = when (this) {
    NewFileType.Default -> stringResource(R.string.sd_file_type_default)
    NewFileType.Folder -> stringResource(R.string.sd_file_type_folder)
    else -> extension.orEmpty().uppercase(java.util.Locale.ROOT)
}

@Composable
private fun InstructionsTab(sessionId: String, instructions: ConversationInstructions,
    details: SessionDetailsData, refresh: Int, draft: RuleDraft, running: Boolean,
    onRefresh: () -> Unit, onSnapshot: (String?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loaded by remember(sessionId) { mutableStateOf(draft.dirty) }
    var busy by remember(sessionId) { mutableStateOf(false) }
    var error by remember(sessionId) { mutableStateOf<String?>(null) }
    var saved by remember(sessionId) { mutableStateOf(false) }
    var reload by remember(sessionId) { mutableIntStateOf(0) }
    var discard by remember(sessionId) { mutableStateOf(false) }
    var historyOpen by remember(sessionId) { mutableStateOf(false) }
    LaunchedEffect(sessionId, refresh, reload) {
        if (draft.dirty) return@LaunchedEffect
        try {
            draft.text = instructions.read(sessionId)
            loaded = true
            error = null
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: failure.javaClass.simpleName }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.chat_rule_scope), style = DshType.xs13, color = Dsh.colors.labelSecondary)
        if (loaded) DInput(draft.text, { if (!busy) { draft.text = it; draft.dirty = true; saved = false } },
            placeholder = stringResource(R.string.chat_rule_hint), singleLine = false, minHeight = 160.dp)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DButton(stringResource(R.string.sd_save), {
                if (!busy) {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            instructions.write(sessionId, draft.text)
                            draft.dirty = false
                            saved = true
                            onRefresh()
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { error = failure.message ?: failure.javaClass.simpleName }
                        finally { busy = false }
                    }
                }
            }, enabled = loaded && !busy && !running && draft.dirty)
            DButton(stringResource(R.string.sd_reload), { if (draft.dirty) discard = true else reload++ },
                enabled = !busy, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.sd_copy), { copyText(context, draft.text) }, variant = BtnVariant.Ghost)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (saved) Text(stringResource(R.string.saved), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
        if (running) Text(stringResource(R.string.chat_rule_running), style = DshType.xxs12, color = Dsh.colors.labelTertiary)
        error?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
        Text(stringResource(R.string.sd_builtin_prompts), style = DshType.s14m, color = Dsh.colors.labelPrimary)
        if (details.historyLimited) Text(stringResource(R.string.sd_history_limited), style = DshType.xxs12, color = Dsh.colors.labelTertiary)
        if (details.history.isNotEmpty()) Box {
            DButton(stringResource(R.string.sd_instruction_history), { historyOpen = true }, variant = BtnVariant.Outline, size = BtnSize.Sm)
            DMenu(historyOpen, { historyOpen = false }) {
                MenuItem(stringResource(R.string.sd_latest_snapshot), { historyOpen = false; onSnapshot(null) })
                details.history.take(20).forEach { snapshot ->
                    MenuItem(snapshot.capturedAt?.let(::timeText) ?: snapshot.stepId, {
                        historyOpen = false
                        onSnapshot(snapshot.stepId)
                    }, description = snapshot.stepId)
                }
            }
        }
        details.capturedAt?.let { Text(stringResource(R.string.sd_last_loaded, timeText(it)), style = DshType.xxs12, color = Dsh.colors.labelTertiary) }
        details.snapshotState?.let { state ->
            val label = when (state) {
                "prepared" -> R.string.sd_snapshot_prepared
                "interrupted" -> R.string.sd_snapshot_interrupted
                else -> R.string.sd_snapshot_completed
            }
            Text(stringResource(label), style = DshType.xxs12, color = Dsh.colors.labelTertiary)
        }
        Text(stringResource(R.string.sd_prompt_local), style = DshType.xxs12, color = Dsh.colors.labelTertiary)
        if (details.promptSections.isEmpty()) Text(stringResource(R.string.sd_prompt_not_recorded), style = DshType.xs13)
        details.promptSections.forEach { section -> PromptCard(section.name, section.text) }
        if (details.instructions.isNotEmpty()) Text(stringResource(R.string.sd_loaded_sources), style = DshType.s14m)
        details.instructions.forEach { instruction -> PromptCard(instruction.path, instruction.text) }
        details.error?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
    }
    if (discard) DDialog({ discard = false }, stringResource(R.string.sd_reload), buttons = {
        DButton(stringResource(R.string.sd_cancel), { discard = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.sd_reload), { discard = false; draft.dirty = false; reload++ })
    }) { Text(stringResource(R.string.sd_discard_edits), style = DshType.s14) }
}

@Composable
private fun PromptCard(title: String, content: String) {
    val context = LocalContext.current
    var open by rememberSaveable(title) { mutableStateOf(false) }
    SettingsCard {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = DshType.xs13m, maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconBtn(R.drawable.dsw_copy_outline, { copyText(context, content) }, contentDescription = stringResource(R.string.sd_copy))
            DIcon(if (open) R.drawable.dsw_chevron_up_outline else R.drawable.dsw_chevron_down_outline, size = 14.dp)
        }
        if (open) SelectionContainer { CodeCard(content.ifEmpty { stringResource(R.string.sd_not_recorded) }, Modifier.padding(12.dp), maxHeight = 320.dp) }
    }
}

@Composable
private fun ChangesTab(sessionId: String, repository: WorkspaceChanges, refresh: Int, conversation: Conversation,
    focusedTurnKey: String?, rootPath: String?, running: Boolean, openFile: (String) -> Unit) {
    val revision by repository.revision.collectAsStateWithLifecycle()
    var history by remember(sessionId) { mutableStateOf<List<WorkspaceChangeSet>?>(null) }
    var error by remember(sessionId) { mutableStateOf<String?>(null) }
    var expanded by remember(sessionId) { mutableStateOf<WorkspaceChange?>(null) }
    var selectedSet by remember(sessionId) { mutableStateOf<WorkspaceChangeSet?>(null) }
    var restoring by remember(sessionId) { mutableStateOf(false) }
    var restoreConfirm by remember { mutableStateOf(false) }
    var verification by remember(sessionId) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var all by rememberSaveable(sessionId) { mutableStateOf(false) }
    LaunchedEffect(sessionId, refresh, revision) {
        try { history = repository.history(sessionId); error = null }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failure.message ?: failure.javaClass.simpleName }
    }
    val selectedTurn = focusedTurnKey?.let { key -> conversation.turns.firstOrNull { it.key == key } }
    val changeSets = if (focusedTurnKey != null) {
        selectedTurn?.endTime?.let { time -> history.orEmpty().filter { it.turnEndedAt == time } }.orEmpty()
    } else if (all) history.orEmpty() else history.orEmpty().take(1)
    val reviewTurns = if (focusedTurnKey != null) listOfNotNull(selectedTurn)
        else conversation.turns.asReversed().take(if (all) 20 else 1)
    Column(Modifier.fillMaxSize()) {
        if (focusedTurnKey == null) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DButton(stringResource(R.string.sd_latest_turn), { all = false }, size = BtnSize.Sm,
                    variant = if (!all) BtnVariant.Primary else BtnVariant.Ghost)
                DButton(stringResource(R.string.sd_recorded_turns), { all = true }, size = BtnSize.Sm,
                    variant = if (all) BtnVariant.Primary else BtnVariant.Ghost)
            }
        } else {
            Text(stringResource(R.string.turn_review_open), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = DshType.s14m, color = Dsh.colors.labelPrimary)
        }
        error?.let { ErrorMessage(it) }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            if (focusedTurnKey != null && selectedTurn == null) {
                item { EmptyMessage(R.string.turn_review_unavailable) }
            } else if (changeSets.isEmpty() && history != null && error == null) {
                item { EmptyMessage(if (focusedTurnKey == null) R.string.sd_changes_not_recorded else R.string.turn_review_changes_unrecorded) }
            }
            changeSets.forEach { set ->
                item(key = "header-${set.id}") {
                    Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(timeText(set.startedAt), style = DshType.s14m)
                        Text(stringResource(R.string.sd_change_counts,
                            set.changes.count { it.kind == "added" }, set.changes.count { it.kind == "modified" }, set.changes.count { it.kind == "deleted" }),
                            style = DshType.xs13, color = Dsh.colors.labelSecondary)
                        if (set.scopeNote.isNotBlank()) Text(set.scopeNote, style = DshType.xxs12, color = Dsh.colors.labelTertiary)
                        if (set.partial) Text(stringResource(R.string.sd_partial_changes), style = DshType.xxs12, color = Dsh.colors.error)
                    }
                }
                items(set.changes, key = { "${set.id}/${it.relativePath}" }) { change ->
                    Row(Modifier.fillMaxWidth().clickable { expanded = change; selectedSet = set; verification = null }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(change.relativePath, style = DshType.s14, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                            Text(listOfNotNull(change.beforeSize?.let(::sizeText), change.afterSize?.let(::sizeText)).joinToString(" → "),
                                style = DshType.xxs12, color = Dsh.colors.labelTertiary)
                        }
                        Text(stringResource(changeLabel(change.kind)), style = DshType.xxs12m, color = Dsh.colors.labelSecondary)
                    }
                }
            }
            reviewTurns.forEach { turn ->
                item(key = "checks/${turn.key}") {
                    val commands = turn.commandResults()
                    Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.sd_command_results, timeText(turn.startTime)), style = DshType.s14m)
                        if (commands.isEmpty()) Text(stringResource(R.string.sd_commands_not_recorded), style = DshType.xs13)
                        commands.forEach { CommandResult(it) }
                    }
                }
            }
        }
    }
    expanded?.let { change ->
        val selected = selectedSet ?: return@let
        val files = remember(selected) { selected.changes.map { DiffFile(it.relativePath, "本轮记录", deleted = it.kind == "deleted") } }
        val sameRoot = selected.rootPath == rootPath
        ChangeViewer(files, selected.changes.indexOf(change), onSelect = {
            expanded = selected.changes[it]; verification = null
        }, onClose = { expanded = null }, onOpen = if (sameRoot) openFile else null, change = change, busy = restoring) {
            val status = when {
                !sameRoot -> "工作目录已切换，当前仅可查看历史记录"
                running -> stringResource(R.string.change_restore_busy)
                else -> verification
            }
            if (status != null) Text(status, Modifier.padding(horizontal = 14.dp, vertical = 6.dp), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            DButton(stringResource(R.string.change_verify), {
                scope.launch {
                    val statusText = try {
                        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            io.github.jackwener.dsh.core.workspace.WorkspaceRestore.verify(File(requireNotNull(rootPath)), change)
                        }
                        context.getString(when (result) {
                            io.github.jackwener.dsh.core.workspace.FileVerification.Matches -> R.string.change_verify_match
                            io.github.jackwener.dsh.core.workspace.FileVerification.Changed -> R.string.change_verify_changed
                            io.github.jackwener.dsh.core.workspace.FileVerification.Unrecorded -> R.string.change_metadata_no_restore
                        })
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { failure.message }
                    if (expanded == change && selectedSet == selected) verification = statusText
                }
            }, variant = BtnVariant.Outline, enabled = sameRoot && !restoring)
            DButton(stringResource(R.string.change_restore), { restoreConfirm = true }, enabled = !running && !restoring && sameRoot,
                variant = BtnVariant.Outline)
            }
        }
    }
    if (restoreConfirm) DDialog({ restoreConfirm = false }, stringResource(R.string.change_restore), buttons = {
        DButton(stringResource(R.string.cancel), { restoreConfirm = false }, variant = BtnVariant.Outline, enabled = !restoring)
        DButton(stringResource(R.string.change_restore), {
            val change = expanded ?: return@DButton
            val set = selectedSet ?: return@DButton
            val root = rootPath ?: return@DButton
            restoring = true
            scope.launch {
                try {
                    check(!running) { context.getString(R.string.change_restore_busy) }
                    repository.restore(sessionId, set.id, root, change.relativePath)
                    verification = context.getString(R.string.change_restore_done)
                    restoreConfirm = false
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { verification = failure.message; restoreConfirm = false }
                finally { restoring = false }
            }
        }, enabled = !running && !restoring)
    }) { Text(stringResource(R.string.change_restore_confirm), style = DshType.s14) }
}

@Composable
private fun CommandResult(result: TurnCommandResult) {
    val status = when (result.state) {
        TurnCommandState.BLOCKED -> R.string.sd_command_blocked
        TurnCommandState.STOPPED -> R.string.tool_stopped
        TurnCommandState.TIMED_OUT -> R.string.sd_command_timeout
        TurnCommandState.FAILED -> R.string.sd_failed
        TurnCommandState.RUNNING -> R.string.sd_command_waiting
        TurnCommandState.BACKGROUND -> R.string.sd_command_background
        TurnCommandState.PASSED -> R.string.sd_command_passed
        TurnCommandState.UNKNOWN -> R.string.sd_command_exit_missing
    }
    val caption = listOfNotNull(stringResource(status), result.exitCode?.let { stringResource(R.string.sd_command_exit, it) }).joinToString(" · ")
    val directory = result.workingDirectory ?: stringResource(R.string.sd_not_recorded)
    val directoryLine = stringResource(R.string.workdir_changed_notice, directory)
    CodeCard(listOf(directoryLine, result.command, result.output).filter(String::isNotBlank).joinToString("\n\n"), label = caption, maxHeight = 160.dp)
}

@Composable
private fun ContextTab(conversation: Conversation, model: ResolvedModel, events: List<LoggedEvent>) {
    val usage = conversation.usage
    val choice = model.choice
    val lastUsage = events.lastOrNull { it.type == "assistant/message" && it.data.objectValue("usage") != null }
    val compactions = events.filter { it.type == "compaction/summary" || it.type == "compaction/end" }
    val usageModel = lastUsage?.data?.objectValue("message")?.textValue("model") ?: lastUsage?.data?.textValue("model")
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                KeyValue(stringResource(R.string.sd_current_model), choice.model)
                KeyValue(stringResource(R.string.sd_model_window), Fmt.tokens(choice.contextWindow))
                choice.contextSource?.let { KeyValue(stringResource(R.string.sd_value_source), stringResource(when (it) {
                    io.github.jackwener.dsh.core.provider.LimitSource.DETECTED -> R.string.sd_source_detected
                    io.github.jackwener.dsh.core.provider.LimitSource.MANUAL -> R.string.sd_source_manual
                    io.github.jackwener.dsh.core.provider.LimitSource.DEFAULT -> R.string.sd_source_default
                })) }
                KeyValue(stringResource(R.string.sd_last_input), io.github.jackwener.dsh.core.session.Usage.of(lastUsage?.data?.objectValue("usage"))?.input?.let { Fmt.tokens(it) } ?: stringResource(R.string.sd_not_returned))
                if (conversation.contextEstimated) KeyValue(stringResource(R.string.sd_context), "≈" + Fmt.tokens(conversation.contextTokens))
                lastUsage?.let { KeyValue(stringResource(R.string.sd_last_request), timeText(it.time)) }
                usageModel?.let { KeyValue(stringResource(R.string.sd_last_model), it) }
                Text(stringResource(R.string.sd_context_note), style = DshType.xxs12, color = Dsh.colors.labelTertiary)
            }
        }
        SettingsCard {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                KeyValue(stringResource(R.string.sd_total_input), if (lastUsage == null) stringResource(R.string.sd_not_returned) else Fmt.tokens(usage.input))
                KeyValue(stringResource(R.string.sd_total_output), if (lastUsage == null) stringResource(R.string.sd_not_returned) else Fmt.tokens(usage.output))
                KeyValue(stringResource(R.string.sd_cache_hit), usage.cacheHitRate?.let {
                    if (usage.cachePartial) "≈${Fmt.percent(it)}" else "${Fmt.percent(it)} (${usage.cacheRead} / ${usage.cacheReportedInput})"
                } ?: "—")
                choice.limits?.let { limits -> KeyValue(stringResource(R.string.sd_compaction_threshold), Fmt.tokens(limits.compactionThresholdTokens)) }
            }
        }
        Text(stringResource(R.string.sd_compaction_records), style = DshType.s14m)
        if (compactions.isEmpty()) Text(stringResource(R.string.sd_no_compaction), style = DshType.xs13, color = Dsh.colors.labelTertiary)
        compactions.asReversed().take(30).forEach { event ->
            val block = if (event.type == "compaction/end") conversation.turns.asSequence().flatMap { it.blocks.asSequence() }
                .filterIsInstance<io.github.jackwener.dsh.core.session.Block.Compaction>()
                .firstOrNull { it.key == "m" + event.data.textValue("compactionId") } else null
            val before = block?.beforeTokens
            val after = block?.afterTokens
            val summary = when {
                block?.failed == true -> event.data.textValue("error") ?: stringResource(R.string.sd_failed)
                before != null && after != null -> stringResource(R.string.compact_meter, Fmt.tokens(before), Fmt.tokens(after),
                    Fmt.tokens((before - after).coerceAtLeast(0L)))
                else -> textOf(event.data["summary"])
            }
            PromptCard(timeText(event.time) + " · " + stringResource(if (event.type == "compaction/summary") R.string.sd_compaction_summary else R.string.sd_compaction_end),
                summary.ifBlank { event.data.textValue("error") ?: contextCompactionLabel(event.data.booleanValue("success")) })
        }
    }
}

@Composable
private fun contextCompactionLabel(success: Boolean?): String = stringResource(if (success == false) R.string.sd_failed else R.string.sd_compaction_finished)

@Composable
private fun EmptyMessage(label: Int) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(stringResource(label), style = DshType.xs13, color = Dsh.colors.labelTertiary)
    }
}

@Composable
private fun ErrorMessage(text: String) = Text(text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    style = DshType.xs13, color = Dsh.colors.error)

@Composable
internal fun StoragePermissionButton(onGranted: () -> Unit = {}) {
    val context = LocalContext.current
    val permission = remember { checkNotNull(PermissionCatalog.byId("files")) }
    val deniedMessage = stringResource(R.string.sd_storage_permission_required)
    val blockedMessage = stringResource(R.string.perm_denied_forever)
    val unavailableMessage = stringResource(R.string.sd_storage_permission_unavailable)
    var error by remember { mutableStateOf<String?>(null) }
    var blocked by remember { mutableStateOf(false) }
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (permission.check(context)) {
            error = null
            onGranted()
        } else {
            val remaining = result.filterValues { !it }.keys
            blocked = PermissionCatalog.permanentlyDenied(context, remaining)
            error = if (blocked) blockedMessage else deniedMessage
        }
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (permission.check(context)) {
            error = null
            onGranted()
        } else error = if (blocked) blockedMessage else deniedMessage
    }
    Column {
        DButton(stringResource(if (blocked) R.string.open_system_settings else R.string.sd_storage_permission), {
            val permissions = permission.runtime
            error = null
            if (permission.check(context)) {
                onGranted()
            } else if (permissions != null && !blocked) {
                runCatching { runtime.launch(permissions.toTypedArray()) }.onFailure { error = unavailableMessage }
            } else {
                val allFilesScreen = if (permissions == null) Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION) else null
                val screens = listOfNotNull(permission.intent(context), allFilesScreen, PermissionCatalog.appDetails(context))
                val opened = screens.any { screen -> runCatching { settings.launch(screen) }.isSuccess }
                if (!opened) error = unavailableMessage
            }
        }, variant = BtnVariant.Outline, size = BtnSize.Sm)
        error?.let { Text(it, Modifier.padding(top = 4.dp), style = DshType.xs13, color = Dsh.colors.error) }
    }
}

private fun changeLabel(kind: String): Int = when (kind) {
    "added" -> R.string.sd_added
    "deleted" -> R.string.sd_deleted
    else -> R.string.sd_modified
}

private fun timeText(milliseconds: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(milliseconds))
private fun sizeText(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(java.util.Locale.getDefault(), "%.1f GB", bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> String.format(java.util.Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024))
    bytes >= 1024L -> String.format(java.util.Locale.getDefault(), "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

