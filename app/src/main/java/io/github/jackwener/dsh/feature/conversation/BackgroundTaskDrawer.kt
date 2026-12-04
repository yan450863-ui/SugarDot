package io.github.jackwener.dsh.feature.conversation

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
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
import io.github.jackwener.dsh.core.session.TaskPhase
import java.text.DateFormat
import java.util.Date

@Composable
internal fun BackgroundTaskDrawer(
    downloads: List<BackgroundDownload>,
    focusedId: String?,
    onClose: () -> Unit,
    onOpen: (BackgroundDownload) -> Unit,
    onRetry: (String) -> Unit,
    tasks: List<SessionTask>,
    onOpenSession: (String) -> Unit,
    onStopSession: (String) -> Unit,
    onContinueSession: (String) -> Unit,
    onDelete: (String) -> Unit,
    onClearRead: () -> Unit,
    canClearRead: Boolean,
    onInspectDownload: (BackgroundDownload) -> Unit,
) {
    val listState = rememberLazyListState()
    val focusedIndex = downloads.indexOfFirst { it.id == focusedId }
    LaunchedEffect(focusedId, focusedIndex) {
        if (focusedIndex >= 0) listState.scrollToItem(focusedIndex)
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.background_downloads), Modifier.weight(1f), style = DshType.base16m, color = Dsh.colors.labelPrimary)
            IconBtn(R.drawable.dsw_archive_check_outline, onClearRead, enabled = canClearRead,
                contentDescription = stringResource(R.string.task_clear_read))
            IconBtn(R.drawable.dsw_close_outline, onClose, contentDescription = stringResource(R.string.background_download_close))
        }
        if (downloads.isEmpty() && tasks.isEmpty()) {
            Text(stringResource(R.string.task_center_empty), Modifier.padding(vertical = 12.dp), color = Dsh.colors.labelSecondary)
        } else LazyColumn(Modifier.fillMaxWidth(), state = listState) {
            items(downloads, key = { "download/${it.id}" }) { task ->
                BackgroundTaskRow(task, task.id == focusedId, { onOpen(task) }, { onRetry(task.id) },
                    { onInspectDownload(task) }, { onDelete(task.drawerKey) })
                HorizontalDivider(color = Dsh.colors.labelTertiary.copy(alpha = .18f))
            }
            items(tasks, key = { "session/${it.session.id}" }) { task ->
                Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(task.session.title.ifBlank { stringResource(R.string.task_conversation) }, Modifier.weight(1f), style = DshType.xs13m,
                            color = Dsh.colors.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        IconBtn(R.drawable.dsw_trash_outline, { onDelete(task.drawerKey) }, size = 40.dp,
                            contentDescription = stringResource(R.string.task_remove_record))
                    }
                    Text(stringResource(when (task.phase) {
                        TaskPhase.Running -> R.string.task_running
                        TaskPhase.Waiting -> R.string.task_waiting
                        TaskPhase.Offline -> R.string.task_offline
                        TaskPhase.Complete -> R.string.task_complete
                        TaskPhase.Interrupted -> R.string.task_interrupted
                        TaskPhase.Failed -> R.string.task_failed
                    }), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DButton(stringResource(R.string.task_open), { onOpenSession(task.session.id) }, size = BtnSize.Sm, variant = BtnVariant.Outline)
                        if (task.phase in setOf(TaskPhase.Running, TaskPhase.Waiting, TaskPhase.Offline)) {
                            DButton(stringResource(R.string.task_stop), { onStopSession(task.session.id) }, size = BtnSize.Sm, variant = BtnVariant.Ghost)
                        } else if (task.phase in setOf(TaskPhase.Interrupted, TaskPhase.Failed)) {
                            DButton(stringResource(R.string.task_continue), { onContinueSession(task.session.id) }, size = BtnSize.Sm, variant = BtnVariant.Ghost)
                        }
                    }
                }
                HorizontalDivider(color = Dsh.colors.labelTertiary.copy(alpha = .18f))
            }
        }
    }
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
    val background = if (focused) Modifier.background(Dsh.colors.selector) else Modifier
    Column(Modifier.fillMaxWidth().then(background).padding(horizontal = 6.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(task.file?.substringAfterLast('/') ?: task.name, Modifier.weight(1f), style = DshType.xs13m,
                color = Dsh.colors.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconBtn(R.drawable.dsw_trash_outline, onDelete, size = 40.dp,
                contentDescription = stringResource(R.string.task_remove_record))
        }
        val label = stringResource(R.string.background_download_executor, state)
        Text(task.progress?.let { stringResource(R.string.background_download_percent, label, it) } ?: label,
            style = DshType.xxs12, color = Dsh.colors.labelSecondary)
        task.progress?.let { progress ->
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        }
        val details = listOfNotNull(task.bytes?.let { Formatter.formatShortFileSize(context, it) },
            task.completedAt?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) })
        if (details.isNotEmpty()) Text(details.joinToString(" · "), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
        task.error?.let { Text(it, style = DshType.xxs12, color = Dsh.colors.labelSecondary) }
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
