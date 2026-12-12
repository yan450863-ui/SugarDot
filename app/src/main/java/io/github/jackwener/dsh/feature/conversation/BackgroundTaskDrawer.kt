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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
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
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.ecosystem.BackgroundDownload
import io.github.jackwener.dsh.core.ecosystem.DownloadPhase
import io.github.jackwener.dsh.core.session.SessionTask
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.TaskPhase
import java.text.DateFormat
import java.util.Date

@Composable
internal fun BackgroundTaskDrawer(
    downloads: List<BackgroundDownload>,
    focusedId: String?,
    onOpen: (BackgroundDownload) -> Unit,
    onRetry: (String) -> Unit,
    tasks: List<SessionTask>,
    projection: Pair<String, Conversation>?,
    onOpenSession: (String) -> Unit,
    onStopSession: (String) -> Unit,
    onContinueSession: (String) -> Unit,
    onDelete: (String) -> Unit,
    readKeys: List<String>,
    onClearRead: (List<String>) -> Unit,
    onInspectDownload: (BackgroundDownload) -> Unit,
) {
    val listState = rememberLazyListState()
    val focusedIndex = downloads.indexOfFirst { it.id == focusedId }
    LaunchedEffect(focusedId, focusedIndex) {
        if (focusedIndex >= 0) listState.scrollToItem(focusedIndex)
    }
    var clearRequest by remember { mutableStateOf<List<String>?>(null) }
    clearRequest?.let { requested ->
        val eligible = requested.intersect(readKeys.toSet()).toList()
        DDialog({ clearRequest = null }, "清理已读任务？", buttons = {
            DButton(stringResource(R.string.cancel), { clearRequest = null }, variant = BtnVariant.Outline)
            DButton("清理", { clearRequest = null; onClearRead(eligible) }, enabled = eligible.isNotEmpty())
        }) { Text("从任务列表移除 ${eligible.size} 条已读记录，对话和下载文件会保留。") }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val active = tasks.count { it.phase == TaskPhase.Running } + downloads.count { it.pending }
            val waiting = tasks.count { it.phase == TaskPhase.Waiting || it.phase == TaskPhase.Offline } +
                downloads.count { it.phase == DownloadPhase.AuthorizationRequired || it.phase == DownloadPhase.Uncertain }
            val caption = listOfNotNull(if (active > 0) "进行中 $active" else null, if (waiting > 0) "等待 $waiting" else null)
                .joinToString(" · ").ifEmpty { "全部任务 ${downloads.size + tasks.size}" }
            Text(caption,
                Modifier.weight(1f), style = DshType.s14m, color = Dsh.colors.labelPrimary)
            if (readKeys.isNotEmpty()) TextButton({ clearRequest = readKeys }) {
                Text("清理已读", style = DshType.xs13m, color = Dsh.colors.labelSecondary)
            }
        }
        if (downloads.isEmpty() && tasks.isEmpty()) {
            Text(stringResource(R.string.task_center_empty), Modifier.padding(vertical = 12.dp), color = Dsh.colors.labelSecondary)
        } else LazyColumn(Modifier.fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(downloads, key = { "download/${it.id}" }) { task ->
                BackgroundTaskRow(task, task.id == focusedId, { onOpen(task) }, { onRetry(task.id) },
                    { onInspectDownload(task) }, { onDelete(task.drawerKey) })
            }
            items(tasks, key = { "session/${it.session.id}" }) { task ->
                val c = Dsh.colors
                val title = task.session.title.ifBlank { stringResource(R.string.task_conversation) }
                val last = projection?.takeIf { it.first == task.session.id }?.second?.turns?.lastOrNull()
                    ?.takeIf { it.endTime == task.updatedAt && task.phase == TaskPhase.Complete }
                val issues = remember(last) { last?.let { executionSummary(it.blocks) }?.takeIf { it.hasIssues } }
                val status = issues?.issues ?: if (task.phase == TaskPhase.Complete && last == null) "本轮已结束" else stringResource(when (task.phase) {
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
                    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = stringResource(R.string.task_open)) {
                        onOpenSession(task.session.id)
                    }.padding(start = 14.dp, end = 2.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(title, style = DshType.s14m, color = c.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(Modifier.size(7.dp).background(tone, CircleShape))
                                Text(status, Modifier.weight(1f, fill = false), style = DshType.xxs12m, color = tone)
                                Text(Fmt.stamp(LocalContext.current, task.updatedAt), style = DshType.xxs12, color = c.labelSecondary)
                            }
                        }
                        TaskMenu(title, { onDelete(task.drawerKey) })
                    }
                    if (task.phase != TaskPhase.Complete) {
                        val resume = task.phase == TaskPhase.Interrupted || task.phase == TaskPhase.Failed
                        HorizontalDivider(color = c.borderL1)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.End) {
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
private fun BackgroundTaskRow(task: BackgroundDownload, focused: Boolean, onOpen: () -> Unit, onRetry: () -> Unit,
    onInspect: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val state = stringResource(when (task.phase) {
        DownloadPhase.Queued -> R.string.background_download_queued
        DownloadPhase.Checking -> R.string.background_download_checking
        DownloadPhase.Downloading -> R.string.background_download_running
        DownloadPhase.Saving -> R.string.background_download_saving
        DownloadPhase.Complete -> R.string.background_download_complete
        DownloadPhase.Failed -> R.string.background_download_failed
        DownloadPhase.AuthorizationRequired -> R.string.background_download_permission_required
        DownloadPhase.Uncertain -> R.string.background_download_uncertain
    })
    val action = when (task.phase) {
        DownloadPhase.Complete -> R.string.background_download_open
        DownloadPhase.Failed -> R.string.background_download_retry
        DownloadPhase.AuthorizationRequired -> R.string.background_download_authorize
        DownloadPhase.Uncertain -> R.string.background_download_check
        else -> R.string.task_details
    }
    val name = task.file?.substringAfterLast('/') ?: task.name
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(if (focused) Dsh.colors.selectedFill else Dsh.colors.floating)
        .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f), style = DshType.s14m,
                color = Dsh.colors.labelPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            TaskMenu(name, onDelete)
        }
        val label = stringResource(R.string.background_download_executor, state)
        val tone = when (task.phase) {
            DownloadPhase.Complete -> Dsh.colors.success
            DownloadPhase.Failed -> Dsh.colors.error
            DownloadPhase.Uncertain, DownloadPhase.AuthorizationRequired -> Dsh.colors.warnLabel
            else -> Dsh.colors.info
        }
        val progress = task.progress?.takeIf { task.pending && it in 0..100 }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(7.dp).background(tone, CircleShape))
            Text(progress?.let { stringResource(R.string.background_download_percent, label, it) } ?: label,
                style = DshType.xxs12m, color = tone)
        }
        if (progress != null) {
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        }
        val details = listOfNotNull(task.bytes?.let { Formatter.formatShortFileSize(context, it) },
            task.completedAt?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) })
        if (details.isNotEmpty()) Text(details.joinToString(" · "), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
        task.error?.let { Text(it, style = DshType.xxs12, color = Dsh.colors.error) }
        task.checkedAt?.let { Text(stringResource(R.string.background_download_checked_at,
            DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it))), style = DshType.xxs12, color = Dsh.colors.labelTertiary) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DButton(stringResource(action), when (task.phase) {
                DownloadPhase.Complete -> onOpen
                DownloadPhase.Failed, DownloadPhase.AuthorizationRequired, DownloadPhase.Uncertain -> onRetry
                else -> onInspect
            }, size = BtnSize.Sm, variant = BtnVariant.Outline)
            if (task.phase == DownloadPhase.Failed) DButton(stringResource(R.string.task_details), onInspect,
                size = BtnSize.Sm, variant = BtnVariant.Ghost)
        }
    }
}
