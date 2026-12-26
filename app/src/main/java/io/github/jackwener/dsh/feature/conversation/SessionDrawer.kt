package io.github.jackwener.dsh.feature.conversation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.EmptyNote
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.MenuDivider
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.MenuSectionTitle
import io.github.jackwener.dsh.core.designsystem.pressMotion
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.remote.RemoteHost
import io.github.jackwener.dsh.core.remote.RemoteState
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.core.workspace.ProjectEntry
import io.github.jackwener.dsh.core.workspace.WorkspaceIndex
import io.github.jackwener.dsh.core.workspace.WorkspaceRepository
import io.github.jackwener.dsh.feature.sessiondetails.ProjectFilesDialog
import io.github.jackwener.dsh.feature.sessiondetails.ProjectSettingsDialog
import io.github.jackwener.dsh.feature.settings.remoteStateText
import io.github.jackwener.dsh.feature.settings.remoteIcon
import io.github.jackwener.dsh.feature.settings.remoteSummary
import io.github.jackwener.dsh.feature.settings.RemoteStateDot
import io.github.jackwener.dsh.feature.settings.SettingsSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class ArchiveFilter { Hide, All, Only }

@Composable
fun SessionDrawer(
    sessions: List<SessionEntity>,
    status: Map<String, RowStatus>,
    currentId: String,
    onNew: () -> Unit,
    onOpen: (String) -> Unit,
    /** Opens Settings, optionally at a section (SettingsSection name). */
    onSettings: (String?) -> Unit,
    onClose: () -> Unit,
    onRename: (String, String) -> Unit,
    onPin: (String, Boolean) -> Unit,
    /** 免打扰 on / off (#43). */
    onMute: (String, Boolean) -> Unit,
    onArchive: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onTemporary: (() -> Unit)? = null,
    projectIndex: WorkspaceIndex? = null,
    onNewInProject: (String?) -> Unit = {},
    projectRepository: WorkspaceRepository? = null,
    onCreateProject: (() -> Unit)? = null,
    projectFeedback: @Composable () -> Unit = {},
    workspaceId: String? = null,
    hosts: List<RemoteHost> = emptyList(),
    remoteStates: Map<String, RemoteState> = emptyMap(),
    onSwitchWorkspace: (String?) -> Unit = {},
    onDisconnectHost: (String) -> Unit = {},
    drawerOpen: Boolean = true,
) {
    val c = Dsh.colors
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(ArchiveFilter.Hide) }
    val searchFocus = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var searchFocused by remember { mutableStateOf(false) }
    fun clearSearch() {
        if (searching) {
            if (searchFocused) {
                focus.clearFocus()
                keyboard?.hide()
            }
            searching = false
            query = ""
        }
    }
    LaunchedEffect(drawerOpen, searching) {
        if (!drawerOpen) clearSearch()
        else if (searching) {
            searchFocus.requestFocus()
            keyboard?.show()
        }
    }
    BackHandler(drawerOpen && searching, onBack = ::clearSearch)
    var filterOpen by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var expanded by remember(currentId, projectIndex?.selectedProjectId) { mutableStateOf(setOf(null, projectIndex?.selectedProjectId)) }
    var browsing by remember { mutableStateOf(false) }
    var browsingProject by remember { mutableStateOf<ProjectEntry?>(null) }
    var overflow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    val needle = query.trim()
    val shown = sessions.filter {
        when (filter) { ArchiveFilter.Hide -> !it.archived; ArchiveFilter.All -> true; ArchiveFilter.Only -> it.archived }
    }.filter { needle.isEmpty() || it.title.contains(needle, ignoreCase = true) }

    Column(Modifier.fillMaxHeight().background(c.sidebar).statusBarsPadding().navigationBarsPadding()
        .then(if (searching) Modifier.imePadding() else Modifier)
        .padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(top = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                SugarMascotVolume(SugarMascotPalette.OceanBlue, yaw = 0f, pitch = -8f, modifier = Modifier.size(28.dp))
                Text(stringResource(R.string.sugar_brand), style = DshType.l20, color = c.labelPrimary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            IconBtn(R.drawable.dsw_settings_outline, { onSettings(null) }, size = 44.dp, iconSize = 20.dp,
                contentDescription = stringResource(R.string.settings))
        }
        if (!searching) Row(Modifier.padding(vertical = 6.dp).fillMaxWidth().heightIn(min = 52.dp).clip(Radius.lg).background(c.floating),
            verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 52.dp).pressable(onNew, Radius.lg).padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DIcon(R.drawable.dsw_new_chat_outline, size = 20.dp, tint = c.labelPrimary)
                Text(stringResource(R.string.sugar_new_conversation), style = DshType.s14m, color = c.labelPrimary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            onTemporary?.let { open ->
                Box(Modifier.width(1.dp).height(24.dp).background(c.borderL2))
                IconBtn(R.drawable.sugar_eye_off, open, size = 48.dp, iconSize = 20.dp, tint = Color(0xFF50678C),
                    contentDescription = stringResource(R.string.temporary_chat_title))
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 8.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            val groupLabel = when (filter) {
                ArchiveFilter.Hide -> stringResource(if (projectIndex != null) R.string.drawer_projects else R.string.sessions)
                ArchiveFilter.All -> "全部会话"
                ArchiveFilter.Only -> "已归档"
            }
            Text(if (searching) "搜索 · ${shown.size}" else groupLabel, Modifier.weight(1f),
                style = DshType.xs13m, color = c.labelSecondary)
            if (!searching) onCreateProject?.let { create ->
                IconBtn(R.drawable.dsw_plus_outline, create, size = 44.dp, iconSize = 18.dp, tint = c.labelSecondary,
                    contentDescription = stringResource(R.string.drawer_create_project))
            }
            IconBtn(if (searching) R.drawable.dsw_close_outline else R.drawable.dsw_search_outline,
                { if (searching) clearSearch() else searching = true }, size = 44.dp, iconSize = 18.dp, tint = c.labelSecondary,
                contentDescription = stringResource(if (searching) R.string.sd_close_search else R.string.search_sessions))
            Box {
                IconBtn(R.drawable.dsw_sliders_two_outline, { filterOpen = true }, size = 48.dp, iconSize = 18.dp, tint = if (filter == ArchiveFilter.Hide) c.labelSecondary else c.info,
                    contentDescription = stringResource(R.string.filter_sessions) + "，" + groupLabel)
                DMenu(filterOpen, { filterOpen = false }) {
                    MenuSectionTitle(stringResource(R.string.filter_sessions))
                    MenuItem(stringResource(R.string.filter_hide_archived), { filter = ArchiveFilter.Hide; filterOpen = false }, selected = filter == ArchiveFilter.Hide)
                    MenuItem(stringResource(R.string.filter_all), { filter = ArchiveFilter.All; filterOpen = false }, selected = filter == ArchiveFilter.All)
                    MenuItem(stringResource(R.string.filter_only_archived), { filter = ArchiveFilter.Only; filterOpen = false }, selected = filter == ArchiveFilter.Only)
                }
            }
        }
        projectFeedback()
        if (searching) {
            val label = stringResource(R.string.search_sessions)
            DInput(query, { query = it }, Modifier.padding(horizontal = 2.dp, vertical = 4.dp)
                .focusRequester(searchFocus).onFocusChanged { searchFocused = it.isFocused }
                .semantics { contentDescription = label }, placeholder = label, minHeight = 48.dp,
                trailing = if (query.isEmpty()) null else ({
                    IconBtn(R.drawable.dsw_close_outline, { query = ""; searchFocus.requestFocus() }, size = 48.dp, contentDescription = "清空搜索")
                }))
        }
        // dsh: 会话已归档，可 [撤销].
        var archived by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(archived) { if (archived != null) { delay(5000); archived = null } }
        val archive: (String, Boolean) -> Unit = { id, on -> onArchive(id, on); archived = if (on) id else null }
        val projects = projectIndex?.projects.orEmpty().sortedByDescending { it.pinned }
        val projectIds = projects.mapTo(hashSetOf()) { it.id }
        val grouped = shown.groupBy { projectIndex?.bindings?.get(it.id)?.projectId?.takeIf { id -> id in projectIds } }
        LazyColumn(Modifier.weight(1f)) {
            if (projectIndex == null || needle.isNotEmpty()) {
                items(shown, key = { it.id }) { s ->
                    SessionRow(s, status[s.id] ?: RowStatus.Idle, s.id == currentId, now, { onOpen(s.id) }, onRename, onPin, onMute, archive, onDelete)
                }
            } else {
                (listOf(null) + projects).forEach { project ->
                    val groupId = project?.id
                    val rows = grouped[groupId].orEmpty()
                    val groupOpen = groupId in expanded || needle.isNotEmpty()
                    if (needle.isEmpty() || rows.isNotEmpty()) item("project:${groupId.orEmpty()}") {
                        DrawerProjectRow(project, groupOpen, projectRepository,
                            onToggle = { expanded = if (groupId in expanded) expanded - groupId else expanded + groupId },
                            onOpenFiles = { browsingProject = project; browsing = true },
                            canChangeDirectory = { projectIndex.bindings.none { (id, binding) ->
                                groupId == binding.projectId && status[id]?.let { it != RowStatus.Idle } == true
                            } },
                            onNew = { onNewInProject(groupId) })
                    }
                    if (groupOpen) items(rows, key = { it.id }) { s ->
                        Box(Modifier.padding(start = 12.dp)) {
                            SessionRow(s, status[s.id] ?: RowStatus.Idle, s.id == currentId, now, { onOpen(s.id) },
                                onRename, onPin, onMute, archive, onDelete)
                        }
                    }
                }
            }
            if (shown.isEmpty() && (needle.isNotEmpty() || projects.isEmpty() || filter == ArchiveFilter.Only)) item("empty") {
                EmptyNote(stringResource(if (needle.isEmpty()) R.string.no_sessions else R.string.no_matching_sessions))
            }
        }
        archived?.let { id ->
            Row(Modifier.padding(vertical = 4.dp).fillMaxWidth().heightIn(min = 44.dp).clip(Radius.md).background(c.toastBg).padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.session_archived), Modifier.weight(1f), style = DshType.xs13, color = androidx.compose.ui.graphics.Color.White)
                Text(stringResource(R.string.undo), Modifier.clip(Radius.sm).pressable({ onArchive(id, false); archived = null }, Radius.sm).padding(horizontal = 12.dp, vertical = 10.dp),
                    style = DshType.xs13m, color = c.link)
            }
        }
        if (!searching) Box {
            val selectedHost = hosts.find { it.id == workspaceId }
            val selectedState = remoteStates[workspaceId] ?: RemoteState.Idle
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).pressable({ overflow = true }, Radius.md).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DIcon(selectedHost?.remoteIcon ?: R.drawable.sugar_tetrahedron, size = 18.dp, tint = c.labelSecondary)
                Text(selectedHost?.displayName ?: workspaceId ?: stringResource(R.string.remote_this_phone),
                    Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (selectedHost != null) {
                    RemoteStateDot(selectedState)
                    Text(remoteStateText(selectedState), style = DshType.xxs12, color = c.labelSecondary, maxLines = 1)
                }
                DIcon(R.drawable.dsw_chevron_down_outline, size = 14.dp, tint = c.labelSecondary,
                    contentDescription = stringResource(R.string.remote_workspace))
            }
            DMenu(overflow, { overflow = false }) {
                MenuSectionTitle(stringResource(R.string.remote_workspace))
                MenuItem(stringResource(R.string.remote_this_phone), { overflow = false; onSwitchWorkspace(null) }, R.drawable.sugar_tetrahedron,
                    stringResource(R.string.remote_this_phone_desc), selected = workspaceId == null)
                hosts.forEach { host ->
                    val state = remoteStates[host.id] ?: RemoteState.Idle
                    MenuItem(host.displayName, { overflow = false; onSwitchWorkspace(host.id) }, host.remoteIcon,
                        host.remoteSummary(state), selected = workspaceId == host.id, trailing = { RemoteStateDot(state) })
                }
                if (selectedHost != null) RemoteConnectionAction(selectedState,
                    { overflow = false; onSwitchWorkspace(selectedHost.id) }, { overflow = false; onDisconnectHost(selectedHost.id) })
                MenuItem(stringResource(if (hosts.isEmpty()) R.string.remote_connect_computer else R.string.remote_manage),
                    { overflow = false; onSettings(SettingsSection.Remote.name) }, R.drawable.dsw_settings_outline)
            }
        }
    }
    if (browsing && projectRepository != null) ProjectFilesDialog(browsingProject, projectRepository) { browsing = false }
}

@Composable
private fun DrawerProjectRow(
    project: ProjectEntry?, expanded: Boolean, repository: WorkspaceRepository?, onToggle: () -> Unit,
    onOpenFiles: () -> Unit, canChangeDirectory: () -> Boolean, onNew: () -> Unit,
) {
    val c = Dsh.colors
    val name = project?.name ?: stringResource(R.string.sugar_drawer_default_group)
    val accent = if (c.isDark) Color(0xFFD0B8FF) else Color(0xFF67438D)
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun change(action: suspend () -> Unit, done: () -> Unit) {
        busy = true
        error = null
        scope.launch {
            try { action(); done() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.localizedMessage ?: failure.javaClass.simpleName }
            finally { busy = false }
        }
    }
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 48.dp).pressable(onToggle, Radius.md).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (project == null) Image(painterResource(R.drawable.sugar_brand), null, Modifier.size(20.dp))
                else DIcon(if (expanded) R.drawable.dsw_folder_open_outline else R.drawable.dsw_folder_close, size = 20.dp, tint = c.labelSecondary)
                Text(name, Modifier.weight(1f), style = DshType.s14m, color = if (project == null) accent else c.labelPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                DIcon(if (expanded) R.drawable.dsw_chevron_down_outline else R.drawable.dsw_chevron_right_outline, size = 14.dp,
                    tint = if (project == null) accent else c.labelSecondary)
            }
            if (repository != null) Box {
            IconBtn(R.drawable.dsw_ellipsis_outline, { menu = true }, size = 48.dp, iconSize = 18.dp,
                    contentDescription = stringResource(R.string.sugar_drawer_group_actions, name))
                if (menu) Popup(ProjectMenuPosition, { menu = false }, PopupProperties(focusable = true)) {
                    Surface(shape = Radius.lg, color = c.bgLayer2, border = BorderStroke(1.dp, c.borderL2), shadowElevation = 8.dp) {
                        Column(Modifier.width(IntrinsicSize.Max).padding(4.dp)) {
                            if (project != null) {
                                MenuItem(stringResource(if (project.pinned) R.string.unpin_session else R.string.sugar_drawer_pin_project), {
                                    menu = false
                                    change({ repository.pinProject(project.id, !project.pinned) }, {})
                                }, R.drawable.dsw_pin_outline, selected = project.pinned, enabled = !busy)
                                MenuItem(stringResource(R.string.rename), { menu = false; error = null; renaming = true }, R.drawable.dsw_edit_outline)
                                MenuItem(stringResource(R.string.settings), { menu = false; settings = true }, R.drawable.dsw_settings_outline)
                            }
                            MenuItem(stringResource(R.string.sugar_drawer_open_files), { menu = false; onOpenFiles() }, R.drawable.dsw_folder_open_outline)
                            if (project != null) {
                                MenuDivider()
                                MenuItem(stringResource(R.string.sugar_drawer_remove_project), { menu = false; error = null; deleting = true },
                                    R.drawable.dsw_trash_outline, danger = true)
                            }
                        }
                    }
                }
            }
            IconBtn(R.drawable.dsw_edit_outline, onNew, size = 48.dp, iconSize = 18.dp,
                contentDescription = stringResource(R.string.sugar_drawer_new_in_group, name))
        }
        if (!renaming && !deleting) error?.let { Text(it, style = DshType.xs13, color = c.error) }
    }
    if (project == null || repository == null) return
    if (settings) ProjectSettingsDialog(project, repository, canChangeDirectory) { settings = false }
    if (renaming) {
        var title by remember { mutableStateOf(project.name) }
        DDialog({ if (!busy) renaming = false }, stringResource(R.string.rename), buttons = {
            DButton(stringResource(R.string.cancel), { renaming = false }, enabled = !busy, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.save), { change({ repository.renameProject(project.id, title) }, { renaming = false }) },
                enabled = !busy && title.isNotBlank() && title.trim() != project.name)
        }) {
            DInput(title, { if (!busy) title = it }, singleLine = true)
            error?.let { Text(it, style = DshType.xs13, color = c.error) }
        }
    }
    if (deleting) DDialog({ if (!busy) deleting = false }, stringResource(R.string.sugar_drawer_remove_project), buttons = {
        DButton(stringResource(R.string.cancel), { deleting = false }, enabled = !busy, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.delete), { change({ repository.removeProject(project.id) }, { deleting = false }) },
            enabled = !busy, variant = BtnVariant.Danger)
    }) {
        Text(stringResource(R.string.sugar_drawer_remove_project_body, name), style = DshType.s14)
        error?.let { Text(it, style = DshType.xs13, color = c.error) }
    }
}

private object ProjectMenuPosition : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (anchorBounds.right - popupContentSize.width).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val y = if (anchorBounds.bottom + popupContentSize.height <= windowSize.height) anchorBounds.bottom
            else (anchorBounds.top - popupContentSize.height).coerceAtLeast(0)
        return IntOffset(x, y)
    }
}

@Composable
private fun SessionRow(
    s: SessionEntity, st: RowStatus, selected: Boolean, now: Long, onClick: () -> Unit,
    onRename: (String, String) -> Unit, onPin: (String, Boolean) -> Unit, onMute: (String, Boolean) -> Unit,
    onArchive: (String, Boolean) -> Unit, onDelete: (String) -> Unit,
) {
    val c = Dsh.colors
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Box {
        val source = remember { MutableInteractionSource() }
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).pressMotion(source, Radius.md).clip(Radius.md)
            .semantics { this.selected = selected }
            .background(if (selected) c.selectedFill else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(source, androidx.compose.material3.ripple(color = c.selectionAccent), role = Role.Button,
                onClick = onClick, onLongClick = { menu = true })
            .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                when {
                    st == RowStatus.Approval -> Box(Modifier.size(6.dp).clip(CircleShape).background(c.warn))
                    st == RowStatus.Question -> Box(Modifier.size(6.dp).clip(CircleShape).background(c.business))
                    st == RowStatus.Running -> Spinner(12.dp, c.labelTertiary)
                    s.unread -> Box(Modifier.size(6.dp).clip(CircleShape).background(c.business))
                    s.pinned -> DIcon(R.drawable.dsw_pin_outline, size = 12.dp, tint = c.labelCaption)
                }
            }
            Spacer(Modifier.width(6.dp))
            val trailing = when (st) {
                RowStatus.Approval -> stringResource(R.string.row_approval)
                RowStatus.Question -> stringResource(R.string.row_answer)
                else -> Fmt.relative(context, s.updatedAt, now)
            }
            Column(Modifier.weight(1f).padding(start = 2.dp, end = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(s.title.ifBlank { stringResource(R.string.untitled) }, style = DshType.s14.copy(lineHeight = DshType.xs13.lineHeight),
                    color = if (selected) c.selectedInk else if (s.archived) c.labelSecondary else c.labelPrimary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(trailing, style = DshType.xxs12,
                        color = if (st == RowStatus.Approval) c.warnLabel else c.labelTertiary, maxLines = 1)
                    if (s.muted) DIcon(R.drawable.dsw_bell_off_outline, size = 12.dp, tint = c.labelCaption,
                        contentDescription = stringResource(R.string.session_muted))
                }
            }
            // Explicit "…" (spec §1.2): rename / pin / archive / delete are not long-press-only.
            IconBtn(R.drawable.dsw_ellipsis_outline, { menu = true }, size = 48.dp, iconSize = 16.dp, tint = c.labelSecondary,
                contentDescription = stringResource(R.string.more_actions))
        }
        DMenu(menu, { menu = false }) {
            MenuItem(stringResource(if (s.pinned) R.string.unpin_session else R.string.pin_session), { menu = false; onPin(s.id, !s.pinned) }, R.drawable.dsw_pin_outline)
            MenuItem(stringResource(if (s.muted) R.string.unmute_session else R.string.mute_session), { menu = false; onMute(s.id, !s.muted) }, R.drawable.dsw_bell_off_outline)
            MenuItem(stringResource(R.string.rename), { menu = false; renaming = true }, R.drawable.dsw_edit_outline)
            MenuItem(stringResource(if (s.archived) R.string.unarchive_session else R.string.archive_session), { menu = false; onArchive(s.id, !s.archived) },
                if (s.archived) R.drawable.dsw_unarchive_outline else R.drawable.dsw_archive_outline)
            MenuDivider()
            MenuItem(stringResource(R.string.delete_session), { menu = false; deleting = true }, R.drawable.dsw_trash_outline, danger = true)
        }
    }
    if (renaming) {
        var title by remember { mutableStateOf(s.title) }
        DDialog({ renaming = false }, stringResource(R.string.rename), buttons = {
            DButton(stringResource(R.string.cancel), { renaming = false }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.save), { renaming = false; onRename(s.id, title.trim()) }, enabled = title.isNotBlank())
        }) { DInput(title, { title = it }) }
    }
    if (deleting) DDialog({ deleting = false }, stringResource(R.string.delete_session_title), buttons = {
        DButton(stringResource(R.string.cancel), { deleting = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.delete), { deleting = false; onDelete(s.id) }, variant = BtnVariant.Danger)
    }) { Text(stringResource(R.string.delete_session_body), style = DshType.s14, color = c.labelSecondary) }
}
