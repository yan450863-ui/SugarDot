package io.github.jackwener.dsh.feature.conversation

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.material3.TextButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Fmt
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.ecosystem.BackgroundDownload
import io.github.jackwener.dsh.core.ecosystem.DownloadPhase
import io.github.jackwener.dsh.core.session.SessionTask
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.TaskPhase
import java.text.DateFormat
import java.util.Date

internal enum class TaskGroup(val label: Int) {
    Pending(R.string.drawer_pending), Active(R.string.drawer_active), Done(R.string.drawer_done)
}

internal sealed class DrawerTask(val key: String, val group: TaskGroup, val time: Long) {
    class Download(val item: BackgroundDownload) : DrawerTask(item.drawerKey, when {
        item.pending -> TaskGroup.Active
        item.phase == DownloadPhase.Complete -> TaskGroup.Done
        else -> TaskGroup.Pending
    }, maxOf(item.completedAt ?: 0L, item.checkedAt ?: 0L))

    class Session(val item: SessionTask) : DrawerTask(item.drawerKey, when (item.phase) {
        TaskPhase.Running -> TaskGroup.Active
        TaskPhase.Complete -> TaskGroup.Done
        else -> TaskGroup.Pending
    }, item.updatedAt)
}

internal fun drawerTasks(downloads: List<BackgroundDownload>, sessions: List<SessionTask>): List<DrawerTask> =
    (downloads.map { DrawerTask.Download(it) } + sessions.map { DrawerTask.Session(it) })
        .sortedWith(compareBy<DrawerTask> { it.group }.thenByDescending { it.time })

@Composable
internal fun BackgroundTaskDrawer(
    entries: List<DrawerTask>,
    focusedId: String?,
    onOpen: (BackgroundDownload) -> Unit,
    onRetry: (String) -> Unit,
    projection: Pair<String, Conversation>?,
    onOpenSession: (String) -> Unit,
    onPauseSession: (String) -> Unit, onStopSession: (String) -> Unit,
    onContinueSession: (String) -> Unit,
    onDelete: (String) -> Unit,
    readKeys: List<String>,
    onClearRead: (List<String>) -> Unit,
    onInspectDownload: (BackgroundDownload) -> Unit,
) {
    var filter by androidx.compose.runtime.saveable.rememberSaveable(focusedId) { mutableStateOf<TaskGroup?>(null) }
    val groups = remember(entries, filter) { entries.filter { filter == null || it.group == filter }.groupBy { it.group } }
    val visibleRead = readKeys.intersect(groups.values.flatten().map { it.key }.toSet()).toList()
    val listState = rememberLazyListState()
    var locating by remember(focusedId) { mutableStateOf(focusedId != null) }
    LaunchedEffect(filter, focusedId, locating && entries.any { it is DrawerTask.Download && it.item.id == focusedId }) {
        if (locating) {
            var offset = 0
            for (rows in groups.values) {
                val index = rows.indexOfFirst { it is DrawerTask.Download && it.item.id == focusedId }
                if (index >= 0) {
                    listState.scrollToItem(offset + 1 + index)
                    locating = false
                    break
                }
                offset += rows.size + 1
            }
        }
    }
    var clearRequest by remember { mutableStateOf<List<String>?>(null) }
    clearRequest?.let { requested ->
        val eligible = requested.intersect(visibleRead.toSet()).toList()
        DDialog({ clearRequest = null }, stringResource(R.string.drawer_clear_title), buttons = {
            DButton(stringResource(R.string.cancel), { clearRequest = null }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.drawer_clear), { clearRequest = null; onClearRead(eligible) }, enabled = eligible.isNotEmpty())
        }) { Text(stringResource(R.string.drawer_clear_body, eligible.size)) }
    }
    Column(Modifier.fillMaxSize()) {
        WorkHeading(stringResource(R.string.header_tasks), stringResource(R.string.w_background))
        WorkTabs(
            labels = listOf(null, TaskGroup.Active, TaskGroup.Pending, TaskGroup.Done)
                .map { stringResource(it?.label ?: R.string.drawer_all) },
            selected = listOf(null, TaskGroup.Active, TaskGroup.Pending, TaskGroup.Done).indexOf(filter),
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        ) { index ->
            locating = false
            filter = listOf(null, TaskGroup.Active, TaskGroup.Pending, TaskGroup.Done)[index]
            listState.requestScrollToItem(0)
        }
        if (groups.isEmpty()) {
            Text(stringResource(if (filter == null) R.string.task_center_empty else R.string.drawer_empty),
                Modifier.fillMaxWidth().padding(vertical = 32.dp), textAlign = TextAlign.Center, color = Dsh.colors.labelSecondary)
        } else LazyColumn(Modifier.fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            groups.forEach { (group, rows) ->
                item(key = group.name) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val label = if (filter == null && group == TaskGroup.Done) R.string.drawer_history else group.label
                        Text("${stringResource(label)} · ${rows.size}", Modifier.weight(1f), style = DshType.xs13m, color = Dsh.colors.labelSecondary)
                        if (group == groups.keys.first() && visibleRead.isNotEmpty()) TextButton({ clearRequest = visibleRead }) {
                            Text(stringResource(R.string.drawer_clear_read), style = DshType.xs13m, color = Dsh.colors.labelSecondary)
                        }
                    }
                }
                items(rows, key = { it.key }) { entry ->
                    when (entry) {
                        is DrawerTask.Download -> {
                            val task = entry.item
                            BackgroundTaskRow(task, task.id == focusedId, { onOpen(task) }, { onRetry(task.id) },
                                { onInspectDownload(task) }, { onDelete(task.drawerKey) })
                        }
                        is DrawerTask.Session -> SessionTaskRow(entry.item, projection, onOpenSession, onPauseSession, onStopSession, onContinueSession, onDelete)
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionTaskRow(task: SessionTask, projection: Pair<String, Conversation>?, onOpenSession: (String) -> Unit,
    onPauseSession: (String) -> Unit, onStopSession: (String) -> Unit, onContinueSession: (String) -> Unit, onDelete: (String) -> Unit) {
    val c = Dsh.colors
    val title = task.session.title.ifBlank { stringResource(R.string.task_conversation) }
    val current = projection?.takeIf { it.first == task.session.id }?.second?.turns?.lastOrNull()
    val last = current
        ?.takeIf { it.endTime == task.updatedAt && task.phase == TaskPhase.Complete }
    val issues = remember(last) { last?.let { executionSummary(it.blocks) }?.takeIf { it.hasIssues } }
    val status = if (task.paused) "已暂停" else issues?.issues ?: if (task.phase == TaskPhase.Complete && last == null) "本轮已结束" else stringResource(when (task.phase) {
        TaskPhase.Running -> R.string.task_running
        TaskPhase.Waiting -> R.string.task_waiting
        TaskPhase.Offline -> R.string.task_offline
        TaskPhase.Complete -> R.string.task_complete
        TaskPhase.Interrupted -> R.string.task_interrupted
        TaskPhase.Failed -> R.string.task_failed
    }).removePrefix("SugarDot · ")
    val tone = when (task.phase) {
        TaskPhase.Running -> c.info
        TaskPhase.Complete -> when {
            issues == null -> if (last == null) c.labelSecondary else c.success
            issues.failed > 0 -> c.error
            else -> c.warnLabel
        }
        TaskPhase.Failed -> c.error
        else -> c.warnLabel
    }
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.floating)) {
        Row(Modifier.fillMaxWidth().pressable({
            onOpenSession(task.session.id)
        }, Radius.md, onClickLabel = stringResource(R.string.task_open))
            .padding(start = 14.dp, end = 2.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TaskBadge(R.drawable.dsw_code_outline, tone)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = DshType.xs13m, color = workInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(7.dp).background(tone, CircleShape))
                    Text(status, Modifier.weight(1f, fill = false), style = DshType.xxs12m, color = tone)
                    Text(Fmt.stamp(LocalContext.current, task.updatedAt), style = DshType.xxs12, color = c.labelSecondary)
                }
            }
            TaskMenu(title, { onDelete(task.drawerKey) })
        }
        val now = visibleClock(task.startedAt != null)
        val stats = listOfNotNull(
            task.startedAt?.let { "运行 ${((now - it) / 1000).coerceAtLeast(0)} 秒" }
                ?: last?.let { "耗时 ${((task.updatedAt - it.startTime) / 1000).coerceAtLeast(0)} 秒" },
            current?.usage?.total?.takeIf { it > 0 && (last != null || current.endTime == null) }?.let { "$it Token" },
            if (task.queued > 0) "排队 ${task.queued}" else null,
            if (task.agents > 0) "子代理 ${task.agents}" else null,
            if (task.paused) "继续时按记录恢复，排队消息已退回草稿" else null)
        if (stats.isNotEmpty()) Text(stats.joinToString(" · "), Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp), style = DshType.xxs12, color = c.labelSecondary)
        if (task.phase != TaskPhase.Complete) {
            val resume = task.phase == TaskPhase.Interrupted || task.phase == TaskPhase.Failed
            HorizontalDivider(color = c.borderL1)
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.End) {
                if (task.phase == TaskPhase.Running) TextButton({ onPauseSession(task.session.id) }) {
                    Text("暂停", style = DshType.s14m, color = c.info)
                }
                if (task.phase == TaskPhase.Waiting || resume) TextButton({ onOpenSession(task.session.id) }) {
                    Text(if (resume) "查看记录" else "去处理", style = DshType.s14m, color = c.link)
                }
                TextButton(onClick = { if (resume) onContinueSession(task.session.id) else onStopSession(task.session.id) }) {
                    Text(stringResource(if (resume) R.string.task_continue else R.string.task_stop),
                        color = if (resume) c.info else c.error, style = DshType.s14m)
                }
            }
        }
    }
}

@Composable
private fun TaskMenu(title: String, remove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    Box {
        IconBtn(R.drawable.dsw_ellipsis_outline, { menu = true }, size = 48.dp, iconSize = 18.dp,
            contentDescription = stringResource(R.string.more_actions) + "，" + title)
        DMenu(menu, { menu = false }) {
            MenuItem("移除记录", { menu = false; confirm = true }, R.drawable.dsw_trash_outline, danger = true)
        }
    }
    if (confirm) DDialog({ confirm = false }, "移除任务记录？", buttons = {
        DButton(stringResource(R.string.cancel), { confirm = false }, variant = BtnVariant.Outline)
        DButton("移除", { confirm = false; remove() }, variant = BtnVariant.Danger)
    }) { Text("仅从列表移除「$title」的记录。对话和文件会保留，正在运行的任务会继续。") }
}

@Composable
private fun downloadState(task: BackgroundDownload) = stringResource(when (task.phase) {
        DownloadPhase.Queued -> R.string.background_download_queued
        DownloadPhase.Checking -> R.string.background_download_checking
        DownloadPhase.Downloading -> R.string.background_download_running
        DownloadPhase.Saving -> R.string.background_download_saving
        DownloadPhase.Complete -> R.string.background_download_complete
        DownloadPhase.Failed -> R.string.background_download_failed
        DownloadPhase.AuthorizationRequired -> R.string.background_download_permission_required
        DownloadPhase.Uncertain -> R.string.background_download_uncertain
    })

@Composable
internal fun BackgroundTaskRow(task: BackgroundDownload, focused: Boolean, onOpen: () -> Unit, onRetry: () -> Unit,
    onInspect: () -> Unit, onDelete: (() -> Unit)? = null) {
    val action = when (task.phase) {
        DownloadPhase.Complete -> R.string.background_download_open
        DownloadPhase.Failed -> R.string.background_download_retry
        DownloadPhase.AuthorizationRequired -> if (task.builtIn) R.string.background_download_retry else R.string.background_download_authorize
        DownloadPhase.Uncertain -> if (task.canReconcile) R.string.background_download_check else R.string.task_details
        else -> R.string.task_details
    }
    val c = Dsh.colors
    val context = LocalContext.current
    val name = task.file?.substringAfterLast('/') ?: task.name
    val complete = task.phase == DownloadPhase.Complete
    val state = downloadState(task)
    val progress = task.progress?.takeIf { task.pending && it in 0..100 }
    val size = task.bytes?.let { Formatter.formatShortFileSize(context, it) }
    val status = when {
        complete -> listOfNotNull(size, task.completedAt?.let { Fmt.stamp(context, it) }).joinToString(" · ").ifEmpty { state }
        progress != null -> stringResource(R.string.background_download_percent, state, progress)
        else -> state
    }
    val tone = when (task.phase) {
        DownloadPhase.Failed -> c.error
        DownloadPhase.Uncertain, DownloadPhase.AuthorizationRequired -> c.warnLabel
        DownloadPhase.Complete -> c.labelSecondary
        else -> c.actionInk
    }
    val (icon, shortcut) = when (action) {
        R.string.background_download_open -> R.drawable.dsw_folder_open_outline to onOpen
        R.string.background_download_retry -> R.drawable.dsw_refresh_outline to onRetry
        R.string.background_download_authorize -> R.drawable.dsw_shield_outline to onRetry
        R.string.background_download_check -> R.drawable.dsw_search_outline to onRetry
        else -> R.drawable.dsw_info_outline to onInspect
    }
    Row(Modifier.fillMaxWidth()
        .then(when {
            focused -> Modifier.background(c.selectedFill, Radius.md)
            onDelete != null -> Modifier.background(c.floating, Radius.md)
            else -> Modifier
        })
        .pressable(if (complete) onOpen else onInspect, onLongClick = if (complete) onInspect else null,
            onClickLabel = stringResource(if (complete) R.string.background_download_open else R.string.task_details))
        .heightIn(min = 56.dp).padding(start = 14.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        DIcon(R.drawable.dsw_download_outline, size = 19.dp, tint = c.labelSecondary)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = DshType.s14m, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(status, style = DshType.xxs12, color = tone, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (progress != null) LinearProgressIndicator(progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth(), color = c.selectionAccent)
        }
        IconBtn(icon, shortcut, size = 48.dp, iconSize = 18.dp, tint = c.actionInk,
            contentDescription = stringResource(action) + " · " + name)
        if (onDelete != null) TaskMenu(name, onDelete)
    }
}

@Composable
internal fun DownloadDialogs(vm: HomeViewModel, downloads: List<BackgroundDownload>,
    openDownloadId: String?, inspectDownloadId: String?, onDismiss: () -> Unit) {
    downloads.firstOrNull { it.id == inspectDownloadId }?.let { task ->
        DDialog(onDismiss, task.file?.substringAfterLast('/') ?: task.name, buttons = {
            DButton(stringResource(R.string.close), onDismiss)
        }) {
            Text(stringResource(if (task.builtIn) R.string.background_download_builtin_executor
                else R.string.background_download_executor, downloadState(task)), style = DshType.s14m, color = Dsh.colors.labelPrimary)
            task.error?.let { Text(it, style = DshType.xs13, color = Dsh.colors.error) }
            if (!task.builtIn && task.phase == DownloadPhase.Uncertain && task.taskId == null) {
                Text(stringResource(R.string.download_center_missing_id), style = DshType.xs13)
            }
            val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            val details = listOfNotNull(task.bytes?.let { Formatter.formatShortFileSize(LocalContext.current, it) },
                task.completedAt?.let { date.format(Date(it)) })
            if (details.isNotEmpty()) Text(details.joinToString(" · "), style = DshType.xs13)
            task.checkedAt?.let { Text(stringResource(R.string.background_download_checked_at, date.format(Date(it))), style = DshType.xs13) }
            Text(stringResource(R.string.task_request_id, task.taskId ?: task.requestId), style = DshType.xs13)
        }
    }
    downloads.firstOrNull { it.id == openDownloadId }?.let { task ->
        task.file?.let { path ->
            io.github.jackwener.dsh.feature.sessiondetails.WorkspaceFilePreview(
                vm.workspaceRepository, task.binding.sessionId, task.binding.rootPath, path,
                ensureReady = { vm.ensureWorkspace(task.binding.sessionId) }, onDismiss = onDismiss,
            )
        }
    }
}
