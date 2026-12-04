package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.LocalReducedMotion
import io.github.jackwener.dsh.core.ecosystem.BackgroundDownload
import io.github.jackwener.dsh.core.ecosystem.DownloadPhase
import kotlinx.coroutines.delay

@Composable
internal fun DownloadChips(downloads: List<BackgroundDownload>, onOpen: (String) -> Unit) {
    var now by remember(downloads) { mutableLongStateOf(System.currentTimeMillis()) }
    val expiresAt = downloads.mapNotNull { it.completedAt?.plus(COMPLETION_DISPLAY_MS) }.filter { it > now }.minOrNull()
    LaunchedEffect(expiresAt) {
        if (expiresAt != null) {
            delay((expiresAt - System.currentTimeMillis()).coerceAtLeast(0))
            now = System.currentTimeMillis()
        }
    }
    val visible = downloads.filter { it.phase != DownloadPhase.Complete || (it.completedAt ?: 0L) + COMPLETION_DISPLAY_MS > now }.take(2)
    if (visible.isEmpty()) return
    BoxWithConstraints(Modifier.padding(horizontal = 12.dp)) {
        val gap = 6.dp
        val width = ((maxWidth - gap * (visible.size - 1)) / visible.size).coerceAtMost(238.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            for (task in visible) key(task.id) {
                DownloadChip(task, Modifier.widthIn(max = width)) { onOpen(task.id) }
            }
        }
    }
}

@Composable
private fun DownloadChip(task: BackgroundDownload, modifier: Modifier, onOpen: () -> Unit) {
    val colors = Dsh.colors
    val reducedMotion = LocalReducedMotion.current
    val complete = task.phase == DownloadPhase.Complete
    val attention = !complete && !task.pending
    val tint = if (attention) colors.warn else colors.labelPrimary
    Row(modifier.heightIn(min = 44.dp).clip(CircleShape)
        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.background_downloads), onClick = onOpen),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.clip(CircleShape).background(colors.bgModule).padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(23.dp), contentAlignment = Alignment.Center) {
                if (task.pending) {
                    val progress = task.progress?.div(100f)
                    if (progress != null || reducedMotion) {
                        CircularProgressIndicator(progress = { progress ?: 0f }, modifier = Modifier.size(22.dp), strokeWidth = 1.5.dp)
                    } else CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 1.5.dp)
                }
                DIcon(if (complete) R.drawable.dsw_check_outline else R.drawable.dsw_download_outline, size = 12.dp, tint = tint)
            }
            Text(task.file?.substringAfterLast('/') ?: task.name,
                if (reducedMotion) Modifier else Modifier.basicMarquee(iterations = 1, initialDelayMillis = 700, velocity = 24.dp),
                color = tint, style = DshType.xxs12m, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private const val COMPLETION_DISPLAY_MS = 2400L
