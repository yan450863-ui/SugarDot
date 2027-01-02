package io.github.jackwener.dsh.feature.conversation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.semantics.stateDescription
import io.github.jackwener.dsh.core.session.SessionTask
import io.github.jackwener.dsh.core.session.TaskPhase
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import io.github.jackwener.dsh.core.designsystem.AnchoredMenuPosition
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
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
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.EmptyNote
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.MenuDivider
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.MenuSectionTitle
import io.github.jackwener.dsh.core.designsystem.pressMotion
import io.github.jackwener.dsh.core.designsystem.Radius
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
import io.github.jackwener.dsh.feature.settings.trustLabel
import io.github.jackwener.dsh.feature.settings.RemoteStateDot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class ArchiveFilter { Hide, All, Only }

@Composable
internal fun rememberSessionFolders(workspaceId: String?): Pair<Set<String>, (String) -> Unit> {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("session-drawer-folders", android.content.Context.MODE_PRIVATE) }
    val folderKey = workspaceId?.let { "desktop:$it" } ?: "local"
    var folders by remember(folderKey) {
        mutableStateOf(preferences.getStringSet(folderKey, null)?.toSet()
            ?: if (workspaceId == null) setOf("default") else emptySet())
    }
    return folders to { key: String ->
        val next = if (key in folders) folders - key else folders + key
        preferences.edit().putStringSet(folderKey, next).apply()
        folders = next
    }
}

@Composable
internal fun SessionDrawer(
    onUpdate: (() -> Unit)?,
    layer: DrawerLayer,
    sessions: List<SessionEntity>,
    tasks: List<SessionTask>,
    status: Map<String, RowStatus>,
    currentId: String,
    onNew: () -> Unit,
    onOpen: (String) -> Unit,
    /** Opens Settings, optionally at a section (SettingsSection name). */
    onSettings: (String?) -> Unit,
    onRename: (String, String) -> Unit,
    onPin: (String, Boolean) -> Unit,
    onMove: (String, String?, (String?) -> Unit) -> Unit,
    onArchive: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onBatch: (Set<String>, Boolean, String?, (Set<String>) -> Unit) -> Unit,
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
    desktop: DesktopDrawer? = null,
) {
    val c = Dsh.colors
    val taskBySession = remember(tasks) { tasks.associateBy { it.session.id } }
    val searching = layer.searching
    val motion = rememberHomeMotion()
    val hit = remember { SearchBounds() }
    var query by remember { mutableStateOf("") }
    var filter by rememberSaveable(workspaceId) { mutableStateOf(ArchiveFilter.Hide) }
    val searchFocus = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var searchFocused by remember { mutableStateOf(false) }
    LaunchedEffect(drawerOpen, searching) {
        if (!drawerOpen) layer.dismiss()
        if (!drawerOpen || !searching) {
            if (searchFocused) {
                focus.clearFocus()
                keyboard?.hide()
            }
            query = ""
        } else {
            if (motion) delay(230)
            searchFocus.requestFocus()
            keyboard?.show()
        }
    }
    BackHandler(drawerOpen && (searching || layer.workspace)) { layer.dismiss() }
    var filterOpen by remember { mutableStateOf(false) }
    var chooseAssistant by remember(workspaceId, desktop?.connection, drawerOpen) { mutableStateOf(false) }
    val now = visibleClock(drawerOpen, 30_000L)
    val (folders, toggleFolder) = rememberSessionFolders(workspaceId)
    var moving by remember(workspaceId) { mutableStateOf<String?>(null) }
    val pickDestination: ((String) -> Unit)? = if (projectIndex == null) null else ({ moving = it })
    var browsing by remember { mutableStateOf(false) }
    var browsingProject by remember { mutableStateOf<ProjectEntry?>(null) }

    val needle = if (searching) query.trim() else ""
    val shown = remember(sessions, filter, needle) {
        sessions.filter {
            val included = when (filter) {
                ArchiveFilter.Hide -> !it.archived
                ArchiveFilter.All -> true
                ArchiveFilter.Only -> it.archived
            }
            included && (needle.isEmpty() || it.title.contains(needle, ignoreCase = true))
        }
    }

    Box(Modifier.fillMaxHeight().guardSearch(layer, hit, needle.isNotEmpty())) {
        Column(Modifier.fillMaxHeight().background(c.sidebar).statusBarsPadding().navigationBarsPadding()
            .then(if (searching) Modifier.imePadding().searchViewport() else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp)) {
            DrawerHeader(onUpdate) { onSettings(null) }
            Row(Modifier.padding(vertical = 6.dp).fillMaxWidth().heightIn(min = 52.dp).clip(Radius.lg).background(c.floating),
                verticalAlignment = Alignment.CenterVertically) {
                // Bridge conversations must use the same phone attachment flow from both new-chat buttons.
                val bridge = desktop?.takeUnless { it.web }
                Row(Modifier.weight(1f).heightIn(min = 52.dp).pressable({
                    when {
                        bridge == null -> onNew()
                        bridge.error != null || bridge.assistants.isEmpty() -> bridge.refresh()
                        bridge.assistants.size == 1 -> bridge.create(bridge.assistants.single())
                        else -> chooseAssistant = true
                    }
                }, Radius.lg, enabled = bridge?.loading != true && (desktop?.web != true || !desktop.loading && "dsh" in desktop.assistants)).padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    DIcon(R.drawable.dsw_new_chat_outline, size = 20.dp, tint = c.labelPrimary)
                    Text(stringResource(R.string.sugar_new_conversation), style = DshType.s14m, color = c.labelPrimary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (bridge != null && bridge.error == null && bridge.assistants.size > 1) {
                        DMenu(chooseAssistant, { chooseAssistant = false }) {
                            bridge.assistants.forEach { name ->
                                MenuItem(if (name == "codex") "Codex" else "DSH NEXT", {
                                    chooseAssistant = false
                                    bridge.create(name)
                                })
                            }
                        }
                    }
                }
                onTemporary?.let { open ->
                    Box(Modifier.width(1.dp).height(24.dp).background(c.borderL2))
                    IconBtn(R.drawable.sugar_eye_off, open, size = 48.dp, iconSize = 20.dp, tint = if (c.isDark) c.labelSecondary else Color(0xFF50678C),
                        contentDescription = stringResource(R.string.temporary_chat_title))
                }
            }
            DrawerSearch(searching, motion, query, { query = it }, searchFocus, { searchFocused = it }, hit) {
                Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val groupLabel = when (filter) {
                        ArchiveFilter.Hide -> stringResource(if (projectIndex != null) R.string.drawer_projects else R.string.sessions)
                        ArchiveFilter.All -> "全部会话"
                        ArchiveFilter.Only -> "已归档"
                    }
                    Text(groupLabel, Modifier.weight(1f),
                        style = DshType.xs13m, color = c.labelSecondary)
                    desktop?.let { feed ->
                        if (feed.loading) Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Spinner(16.dp) }
                        else IconBtn(R.drawable.dsw_refresh_outline, feed.refresh, size = 40.dp, iconSize = 17.dp,
                            contentDescription = stringResource(R.string.desktop_refresh))
                    }
                    onCreateProject?.let { create ->
                        IconBtn(R.drawable.dsw_plus_outline, create, size = 40.dp, iconSize = 17.dp, tint = c.labelSecondary,
                            contentDescription = stringResource(R.string.drawer_create_project))
                    }
                    IconBtn(R.drawable.dsw_search_outline, { layer.searching = true },
                        modifier = Modifier.onGloballyPositioned { hit.icon = it.boundsInRoot().center.x },
                        size = 40.dp, iconSize = 17.dp, tint = c.labelSecondary,
                        contentDescription = stringResource(R.string.search_sessions))
                    if (desktop?.web != true) Box {
                        IconBtn(R.drawable.dsw_sliders_two_outline, { filterOpen = true }, size = 40.dp, iconSize = 17.dp, tint = if (filter == ArchiveFilter.Hide) c.labelSecondary else c.info,
                            contentDescription = stringResource(R.string.filter_sessions) + "，" + groupLabel)
                        DMenu(filterOpen, { filterOpen = false }) {
                            MenuSectionTitle(stringResource(R.string.filter_sessions))
                            MenuItem(stringResource(R.string.filter_hide_archived), { filter = ArchiveFilter.Hide; filterOpen = false }, selected = filter == ArchiveFilter.Hide)
                            MenuItem(stringResource(R.string.filter_all), { filter = ArchiveFilter.All; filterOpen = false }, selected = filter == ArchiveFilter.All)
                            MenuItem(stringResource(R.string.filter_only_archived), { filter = ArchiveFilter.Only; filterOpen = false }, selected = filter == ArchiveFilter.Only)
                        }
                    }
                }
            }
            projectFeedback()
            // dsh: 会话已归档，可 [撤销].
            var archived by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(archived) { if (archived != null) { delay(5000); archived = null } }
            val archive: (String, Boolean) -> Unit = { id, on -> onArchive(id, on); archived = if (on) id else null }
            val projects = remember(projectIndex?.projects) { projectIndex?.projects.orEmpty().sortedByDescending { it.pinned } }
            val grouped = remember(shown, projects, projectIndex?.bindings, needle.isEmpty()) {
                if (projectIndex == null || needle.isNotEmpty()) emptyMap() else {
                    val ids = projects.mapTo(hashSetOf()) { it.id }
                    shown.groupBy { projectIndex.bindings[it.id]?.projectId?.takeIf(ids::contains) }
                }
            }
            val visibleRows = if (grouped.isEmpty()) shown else grouped.flatMap { (id, rows) ->
                if ((id?.let { "project:$it" } ?: "default") in folders) rows else emptyList()
            }
            val eligible = visibleRows.filter { it.canManageHistory(status[it.id] ?: RowStatus.Idle) }
                .mapTo(mutableSetOf()) { it.id }
            var picked by remember(workspaceId, drawerOpen, filter, needle, folders, searching) { mutableStateOf(emptySet<String>()) }
            var applying by remember { mutableStateOf(false) }
            val selectedRows = visibleRows.filter { it.id in picked }
            val selecting = selectedRows.isNotEmpty()
            var confirmDelete by remember(picked, selecting) { mutableStateOf(false) }
            val context = LocalContext.current
            fun toggle(id: String) {
                if (!applying) picked = if (id in picked) picked - id else if (id in eligible) picked + id else picked
            }
            fun applyBatch(delete: Boolean, project: String?) {
                val ids = selectedRows.mapTo(mutableSetOf()) { it.id }
                applying = true
                onBatch(ids, delete, project) { failed ->
                    applying = false
                    picked = failed
                    android.widget.Toast.makeText(context, context.getString(R.string.batch_result, ids.size - failed.size, failed.size), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            BackHandler(drawerOpen && selecting) { if (!applying) picked = emptySet() }
            if (selecting) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.history_selected, selectedRows.size), Modifier.weight(1f), style = DshType.s14m)
                DButton(stringResource(R.string.file_all), { picked = eligible }, variant = BtnVariant.Ghost, enabled = !applying)
                DButton(stringResource(R.string.cancel), { picked = emptySet() }, variant = BtnVariant.Ghost, enabled = !applying)
            }
            if (confirmDelete) DeleteHistoryDialog(selectedRows.joinToString("、") { it.title }, selectedRows.size,
                selectedRows.all { it.id in eligible }, { confirmDelete = false }, { applyBatch(true, null) })
            val target = moving
            if (target != null && projectIndex != null && (target.isNotEmpty() || selecting)) {
                val current = projectIndex.bindings[target]?.projectId
                val batch = target.isEmpty()
                var busy by remember(target) { mutableStateOf(false) }
                var problem by remember(target) { mutableStateOf<String?>(null) }
                DDialog({ if (!busy) moving = null }, stringResource(R.string.move_session), buttons = {
                    DButton(stringResource(R.string.cancel), { moving = null }, variant = BtnVariant.Outline, enabled = !busy)
                }) {
                    Text(stringResource(R.string.move_session_hint), style = DshType.xs13, color = c.labelSecondary)
                    Column {
                        (listOf(null) + projects).forEach { project ->
                            val id = project?.id
                            MenuItem(project?.name ?: stringResource(R.string.sugar_drawer_default_group), {
                                if (batch) { moving = null; applyBatch(false, id) } else if (!busy && id != current) {
                                    busy = true
                                    problem = null
                                    onMove(target, id) { failure ->
                                        busy = false
                                        if (failure == null) moving = null else problem = failure
                                    }
                                }
                            }, R.drawable.dsw_folder_close, selected = !batch && id == current, enabled = !busy && (batch || id != current))
                        }
                    }
                    problem?.let { Text(it, style = DshType.xs13, color = c.error) }
                }
            }
            val treeState = rememberLazyListState()
            val resultState = rememberLazyListState()
            LaunchedEffect(needle) { if (needle.isNotEmpty()) resultState.scrollToItem(0) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { hit.results = it.boundsInRoot() },
                state = if (needle.isEmpty()) treeState else resultState) {
                if (desktop != null && filter != ArchiveFilter.Only) {
                    desktopSessions(desktop, needle, now, folders, toggleFolder)
                    if (shown.isNotEmpty()) item("phone-origin") {
                        Text(stringResource(R.string.desktop_from_phone), Modifier.padding(start = 9.dp, top = 14.dp, bottom = 6.dp),
                            style = DshType.xs13m, color = c.labelSecondary)
                    }
                }
                if (projectIndex == null || needle.isNotEmpty()) {
                    items(shown, key = { it.id }) { s ->
                        SessionRow(s, taskBySession[s.id], status[s.id] ?: RowStatus.Idle, s.id == currentId && desktop?.selected == null, now, { onOpen(s.id) }, onRename, onPin, pickDestination, archive, onDelete, selecting, s.id in picked, { toggle(s.id) })
                    }
                } else {
                    (listOf(null) + projects).forEach { project ->
                        val groupId = project?.id
                        val rows = grouped[groupId].orEmpty()
                        val key = groupId?.let { "project:$it" } ?: "default"
                        val groupOpen = key in folders
                        if (needle.isEmpty() || rows.isNotEmpty()) item("project:${groupId.orEmpty()}") {
                            Box(if (motion) Modifier.animateItem() else Modifier) {
                                DrawerProjectRow(project, groupOpen, projectRepository,
                                    onToggle = { toggleFolder(key) },
                                    onOpenFiles = { browsingProject = project; browsing = true },
                                    canChangeDirectory = { projectIndex.bindings.none { (id, binding) ->
                                        groupId == binding.projectId && status[id]?.let { it != RowStatus.Idle } == true
                                    } },
                                    onNew = { onNewInProject(groupId) })
                            }
                        }
                        if (groupOpen) items(rows, key = { it.id }) { s ->
                            Box((if (motion) Modifier.animateItem() else Modifier).drawBehind {
                                val x = if (layoutDirection == LayoutDirection.Ltr) 11.dp.toPx() else size.width - 11.dp.toPx()
                                drawLine(c.labelTertiary.copy(alpha = .32f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                            }.padding(start = 18.dp)) {
                                SessionRow(s, taskBySession[s.id], status[s.id] ?: RowStatus.Idle, s.id == currentId && desktop?.selected == null, now, { onOpen(s.id) },
                                    onRename, onPin, pickDestination, archive, onDelete, selecting, s.id in picked, { toggle(s.id) })
                            }
                        }
                    }
                }
                if (shown.isEmpty() && (desktop == null || filter == ArchiveFilter.Only) && (needle.isNotEmpty() || projects.isEmpty() || filter == ArchiveFilter.Only)) item("empty") {
                    EmptyNote(stringResource(if (needle.isEmpty()) R.string.no_sessions else R.string.no_matching_sessions))
                }
            }
            if (selecting) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                val ready = !applying && selectedRows.all { it.id in eligible }
                if (projectIndex != null) DButton(stringResource(R.string.move_session), { moving = "" }, variant = BtnVariant.Outline,
                    enabled = ready && selectedRows.all { it.hostId == null && it.parentId == null })
                DButton(stringResource(R.string.delete), { confirmDelete = true }, variant = BtnVariant.Danger, enabled = ready)
            }
            archived?.let { id ->
                Row(Modifier.padding(vertical = 4.dp).fillMaxWidth().heightIn(min = 44.dp).clip(Radius.md).background(c.toastBg).padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.session_archived), Modifier.weight(1f), style = DshType.xs13, color = androidx.compose.ui.graphics.Color.White)
                    Text(stringResource(R.string.undo), Modifier.clip(Radius.sm).pressable({ onArchive(id, false); archived = null }, Radius.sm).padding(horizontal = 12.dp, vertical = 10.dp),
                        style = DshType.xs13m, color = c.link)
                }
            }
            Box {
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.borderL2))
                val selectedHost = hosts.find { it.id == workspaceId }
                val selectedState = remoteStates[workspaceId] ?: RemoteState.Idle
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).pressable({ layer.workspace = true }, Radius.md).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DIcon(selectedHost?.remoteIcon ?: R.drawable.sugar_tetrahedron, size = 18.dp, tint = c.labelSecondary)
                    Text(selectedHost?.displayName ?: workspaceId ?: stringResource(R.string.remote_this_phone),
                        Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (selectedHost != null) {
                        RemoteStateDot(selectedState)
                        Text(selectedHost.trustLabel() + " · " + remoteStateText(selectedState), style = DshType.xxs12,
                            color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    DIcon(R.drawable.dsw_chevron_down_outline, size = 14.dp, tint = c.labelSecondary,
                        contentDescription = stringResource(R.string.remote_workspace))
                }
            }
        }
        DrawerWorkspace(layer, motion, workspaceId, hosts, remoteStates, onSwitchWorkspace, onDisconnectHost)
    }
    if (browsing && projectRepository != null) ProjectFilesDialog(browsingProject, projectRepository) { browsing = false }
}

@Composable
internal fun DrawerGroupHeader(name: String, expanded: Boolean, onToggle: () -> Unit, branded: Boolean = false,
                           actions: @Composable () -> Unit = {}) {
    val c = Dsh.colors
    val toggleLabel = stringResource(if (expanded) R.string.magpie_collapse else R.string.magpie_expand)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).pressable(onToggle, Radius.md, onClickLabel = toggleLabel),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (branded) Image(painterResource(R.drawable.sugar_brand), null, Modifier.size(20.dp))
            else DIcon(if (expanded) R.drawable.dsw_folder_open_outline else R.drawable.dsw_folder_close, size = 20.dp, tint = c.labelSecondary)
            Text(name, Modifier.weight(1f), style = DshType.s14m, color = if (branded) c.brandPrimary else c.labelPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        actions()
        val angle by animateFloatAsState(if (expanded) 90f else 0f,
            tween(if (rememberHomeMotion()) 210 else 0), label = "project arrow")
        // The chevron shares the row's hit target and ripple. Its siblings own their actions.
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            DIcon(R.drawable.dsw_chevron_right_outline, Modifier.rotate(angle), size = 14.dp, tint = c.labelSecondary)
        }
    }
}

@Composable
private fun DrawerProjectRow(
    project: ProjectEntry?, expanded: Boolean, repository: WorkspaceRepository?, onToggle: () -> Unit,
    onOpenFiles: () -> Unit, canChangeDirectory: () -> Boolean, onNew: () -> Unit,
) {
    val c = Dsh.colors
    val name = project?.name ?: stringResource(R.string.sugar_drawer_default_group)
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
        DrawerGroupHeader(name, expanded, onToggle, branded = project == null) {
            if (repository != null) Box {
                IconBtn(R.drawable.dsw_ellipsis_outline, { menu = true }, size = 40.dp, iconSize = 17.dp,
                    contentDescription = stringResource(R.string.sugar_drawer_group_actions, name))
                val gap = with(LocalDensity.current) { 4.dp.roundToPx() }
                if (menu) Popup(AnchoredMenuPosition(aboveFirst = false, gap = gap, margin = gap), { menu = false }, PopupProperties(focusable = true)) {
                    Surface(shape = Radius.lg, color = c.bgLayer2, border = BorderStroke(1.dp, c.borderL2), shadowElevation = 8.dp) {
                        Column(Modifier.width(IntrinsicSize.Max).heightIn(max = (LocalConfiguration.current.screenHeightDp * .7f).dp)
                            .verticalScroll(rememberScrollState()).padding(4.dp)) {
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
            if (project != null) IconBtn(R.drawable.dsw_edit_outline, onNew, size = 40.dp, iconSize = 17.dp,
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

@Composable
internal fun SessionLine(name: String, updated: Long, st: RowStatus, selected: Boolean, now: Long,
                         onClick: () -> Unit, marker: Pair<Color, Int>? = null, onMore: (() -> Unit)? = null,
                         archived: Boolean = false, pinned: Boolean = false,
                         longPress: (() -> Unit)? = onMore, checked: Boolean? = null) {
    val c = Dsh.colors
    val context = LocalContext.current
    val source = remember { MutableInteractionSource() }
    val activeFill = if (c.isDark) c.sidebarActive else Color(0xFFD4D5D8)
    val fill by animateColorAsState(if (selected) activeFill else activeFill.copy(alpha = 0f),
        tween(140), label = "session selection")
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).pressMotion(source, Radius.md).clip(Radius.md)
        .semantics { this.selected = selected }
        .background(fill)
        .combinedClickable(source, null, role = Role.Button,
            onClick = onClick, onLongClick = longPress)
        .padding(start = 9.dp, end = if (onMore == null) 9.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
        val slot by animateFloatAsState(if (marker == null) 0f else 13f, tween(150), label = "session marker")
        if (marker != null || slot > 0f) {
            Box(Modifier.width(slot.dp), contentAlignment = Alignment.CenterStart) {
                if (marker != null) {
                    val label = stringResource(marker.second)
                    Box(Modifier.size(6.dp).background(marker.first, CircleShape).semantics { stateDescription = label })
                }
            }
        }
        val trailing = when (st) {
            RowStatus.Approval -> stringResource(R.string.row_approval)
            RowStatus.Question -> stringResource(R.string.row_answer)
            RowStatus.Running -> if (onMore == null) stringResource(R.string.desktop_active) else stringResource(marker?.second ?: R.string.drawer_active)
            else -> if (updated > 0) Fmt.relative(context, updated, now) else ""
        }
        val title = name.ifBlank { stringResource(R.string.untitled) }
        val stacked = LocalDensity.current.fontScale > 1.18f
        val ink = when (st) {
            RowStatus.Approval -> c.warnLabel
            RowStatus.Question -> if (selected && c.isDark) c.selectionAccent else c.business
            else -> c.labelSecondary
        }
        Column(Modifier.weight(1f).padding(end = 6.dp, top = 3.dp, bottom = 3.dp)) {
            Text(title, style = if (selected) DshType.s14m else DshType.s14,
                color = if (archived && !selected) c.labelSecondary else c.labelPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (stacked) Text(trailing, style = DshType.xxs12, color = ink, maxLines = 1)
        }
        if (pinned) DIcon(R.drawable.dsw_pin_outline, Modifier.padding(end = 3.dp), size = 12.dp, tint = c.labelSecondary,
            contentDescription = null)
        if (!stacked) Text(trailing, Modifier.padding(start = 3.dp), style = DshType.xxs12, color = ink, maxLines = 1)
        // Explicit "…" (spec §1.2): rename / pin / archive / delete are not long-press-only.
        if (checked != null) io.github.jackwener.dsh.core.designsystem.DCheckbox(checked, null)
        else if (onMore != null) IconBtn(R.drawable.dsw_ellipsis_outline, onMore, size = 48.dp, iconSize = 16.dp, tint = c.labelSecondary,
            contentDescription = stringResource(R.string.more_actions))
    }
}

@Composable
private fun SessionRow(
    s: SessionEntity, task: SessionTask?, st: RowStatus, selected: Boolean, now: Long, onClick: () -> Unit,
    onRename: (String, String) -> Unit, onPin: (String, Boolean) -> Unit, onMove: ((String) -> Unit)?,
    onArchive: (String, Boolean) -> Unit, onDelete: (String) -> Unit,
    selecting: Boolean, picked: Boolean, toggle: () -> Unit,
) {
    val c = Dsh.colors
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Box {
        val marker = when {
            st == RowStatus.Approval -> c.warnSecondary to R.string.row_approval
            st == RowStatus.Question -> c.business to R.string.row_answer
            task?.phase == TaskPhase.Offline -> c.warnSecondary to R.string.waiting_network
            task?.paused == true -> c.warnSecondary to R.string.sidebar_paused
            task?.phase == TaskPhase.Waiting -> c.business to R.string.task_waiting
            task?.phase == TaskPhase.Interrupted -> c.warnSecondary to R.string.sidebar_paused
            st == RowStatus.Running -> c.business to R.string.drawer_active
            task?.phase == TaskPhase.Complete && s.unread -> c.success to R.string.reply_status_done_short
            else -> null
        }
        SessionLine(s.title, s.updatedAt, st, if (selecting) picked else selected, now, if (selecting) toggle else onClick,
            marker, { menu = true }, s.archived, s.pinned, toggle, if (selecting) picked else null)
        DMenu(menu, { menu = false }) {
            MenuItem(stringResource(if (s.pinned) R.string.unpin_session else R.string.pin_session), { menu = false; onPin(s.id, !s.pinned) }, R.drawable.dsw_pin_outline)
            if (onMove != null && s.hostId == null && s.parentId == null) {
                MenuItem(stringResource(R.string.move_session), { menu = false; onMove(s.id) }, R.drawable.dsw_folder_close,
                    enabled = !s.running && st == RowStatus.Idle)
            }
            MenuItem(stringResource(R.string.rename), { menu = false; renaming = true }, R.drawable.dsw_edit_outline)
            SessionHistoryActions(s, st, { menu = false; onArchive(s.id, !s.archived) }, { menu = false; deleting = true })
        }
    }
    if (renaming) {
        var title by remember { mutableStateOf(s.title) }
        DDialog({ renaming = false }, stringResource(R.string.rename), buttons = {
            DButton(stringResource(R.string.cancel), { renaming = false }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.save), { renaming = false; onRename(s.id, title.trim()) }, enabled = title.isNotBlank())
        }) { DInput(title, { title = it }) }
    }
    if (deleting) DeleteSessionDialog(s, st, { deleting = false }, { onDelete(s.id) })
}

internal fun SessionEntity.canManageHistory(status: RowStatus) = !running && status == RowStatus.Idle

@Composable
internal fun SessionHistoryActions(s: SessionEntity, status: RowStatus, archive: () -> Unit, delete: () -> Unit) {
    val idle = s.canManageHistory(status)
    MenuItem(stringResource(if (s.archived) R.string.unarchive_session else R.string.archive_session), archive,
        if (s.archived) R.drawable.dsw_unarchive_outline else R.drawable.dsw_archive_outline, enabled = idle)
    MenuDivider()
    MenuItem(stringResource(R.string.delete_session), delete, R.drawable.dsw_trash_outline,
        description = if (idle) null else stringResource(R.string.storage_busy), danger = true, enabled = idle)
}

@Composable
internal fun DeleteSessionDialog(s: SessionEntity, status: RowStatus, dismiss: () -> Unit, confirm: () -> Unit) {
    DeleteHistoryDialog(s.title, 1, s.canManageHistory(status), dismiss, confirm)
}

@Composable
internal fun DeleteHistoryDialog(title: String, count: Int, idle: Boolean, dismiss: () -> Unit, confirm: () -> Unit) {
    val question = if (count == 1) stringResource(R.string.delete_session_title) else stringResource(R.string.history_delete, count)
    DDialog(dismiss, question, buttons = {
        DButton(stringResource(R.string.cancel), dismiss, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.delete), { dismiss(); confirm() }, variant = BtnVariant.Danger, enabled = idle)
    }) {
        Text(title, style = DshType.base16, color = Dsh.colors.labelPrimary, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Text(stringResource(R.string.delete_session_body) + " " + stringResource(R.string.storage_keep), style = DshType.s14)
        if (!idle) Text(stringResource(R.string.storage_busy), style = DshType.s14, color = Dsh.colors.error)
    }
}

@Composable
internal fun DrawerHeader(onUpdate: (() -> Unit)?, onSettings: () -> Unit) {
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(top = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.sugar_brand), null, Modifier.size(28.dp))
            Text(stringResource(R.string.sugar_brand), style = DshType.l20, color = c.labelPrimary,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (onUpdate != null) DrawerUpdateButton(onUpdate)
        IconBtn(R.drawable.dsw_settings_outline, onSettings, size = 44.dp, iconSize = 20.dp,
            contentDescription = stringResource(R.string.settings))
    }
}

@Composable
private fun DrawerUpdateButton(onClick: () -> Unit) {
    Box(Modifier.height(44.dp).pressable(onClick, CircleShape), contentAlignment = Alignment.Center) {
        Row(Modifier.background(Color.Black, CircleShape).padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            DIcon(R.drawable.sugar_send_arrow, Modifier.drawWithContent {
                val offset = .35.dp.toPx()
                translate(left = -offset) { this@drawWithContent.drawContent() }
                translate(left = offset) { this@drawWithContent.drawContent() }
            }, size = 15.dp, tint = Color.White)
            Text(stringResource(R.string.upd_update), style = DshType.xxs12m, fontWeight = FontWeight.Bold,
                color = Color.White, maxLines = 1)
        }
    }
}
