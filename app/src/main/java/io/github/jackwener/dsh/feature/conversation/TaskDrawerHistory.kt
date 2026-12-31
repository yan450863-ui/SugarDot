package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.ecosystem.BackgroundDownload
import io.github.jackwener.dsh.core.ecosystem.DownloadPhase
import io.github.jackwener.dsh.core.session.SessionTask
import io.github.jackwener.dsh.core.session.TaskPhase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

internal data class TaskDrawerMarks(val hidden: Set<String>, val read: Set<String>)

@Singleton
class TaskDrawerHistory @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("task-drawer-history", Context.MODE_PRIVATE)
    private val trackingSince = preferences.getLong("trackingSince", 0L).takeIf { it > 0L }
        ?: System.currentTimeMillis().also { preferences.edit().putLong("trackingSince", it).apply() }
    private var viewed = preferences.getStringSet("viewed", emptySet()).orEmpty().toSet()
    private val marks = MutableStateFlow(TaskDrawerMarks(
        preferences.getStringSet("hidden", emptySet()).orEmpty().toSet(),
        preferences.getStringSet("read", emptySet()).orEmpty().toSet(),
    ))
    internal val state = marks.asStateFlow()

    // The foreground conversation is already visible. Exclude it only from swipe routing,
    // not from the task list, badge counts, or the persisted visit/read history.
    internal fun hasNews(
        downloads: List<BackgroundDownload>, tasks: List<SessionTask>, currentSessionId: String,
    ): Boolean =
        downloads.any { it.visitKey !in viewed && (it.phase != DownloadPhase.Complete ||
            (it.completedAt ?: 0L) >= trackingSince || it.drawerKey !in marks.value.read) } ||
        tasks.any { task ->
            task.session.id != currentSessionId && task.visitKey !in viewed &&
                (task.phase != TaskPhase.Complete || task.updatedAt >= trackingSince || task.session.unread)
        }

    internal fun markViewed(downloads: List<BackgroundDownload>, tasks: List<SessionTask>,
        allDownloads: List<BackgroundDownload> = downloads) {
        val snapshot = buildSet {
            // The drawer only shows this session. Keep previously seen downloads from other sessions.
            allDownloads.forEach { if (it.visitKey in viewed) add(it.visitKey) }
            downloads.forEach { add(it.visitKey) }
            tasks.forEach { add(it.visitKey) }
        }
        if (snapshot == viewed) return
        viewed = snapshot
        preferences.edit().putStringSet("viewed", snapshot).apply()
    }

    @Synchronized
    internal fun markRead(id: String) = save(marks.value.copy(read = marks.value.read + id))

    @Synchronized
    internal fun hide(ids: Collection<String>) = save(TaskDrawerMarks(marks.value.hidden + ids, marks.value.read - ids.toSet()))

    private fun save(value: TaskDrawerMarks) {
        if (value == marks.value) return
        preferences.edit().putStringSet("hidden", value.hidden).putStringSet("read", value.read).apply()
        marks.value = value
    }
}

internal val BackgroundDownload.drawerKey get() = "download/$id/$requestId"
internal val BackgroundDownload.clearable get() = phase == DownloadPhase.Complete || phase == DownloadPhase.Failed
internal val SessionTask.drawerKey get() = "session/${session.id}/${endSequence ?: updatedAt}/$phase"
internal val SessionTask.clearable get() = phase == TaskPhase.Complete || phase == TaskPhase.Interrupted || phase == TaskPhase.Failed

private val BackgroundDownload.visitKey get() = "$drawerKey/${if (pending) "active" else phase.name}"
private val SessionTask.visitKey get() = if (clearable) drawerKey else "session/${session.id}/${endSequence ?: 0L}/$phase"
