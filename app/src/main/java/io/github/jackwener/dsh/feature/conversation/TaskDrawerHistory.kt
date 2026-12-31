package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
    private var viewed by mutableStateOf(preferences.getStringSet("viewed", emptySet()).orEmpty().toSet())
    private val marks = MutableStateFlow(TaskDrawerMarks(
        preferences.getStringSet("hidden", emptySet()).orEmpty().toSet(),
        preferences.getStringSet("read", emptySet()).orEmpty().toSet(),
    ))
    internal val state = marks.asStateFlow()

    // Visiting a task controls swipe routing only. Opening a result controls Clear read.
    internal fun hasNews(
        downloads: List<BackgroundDownload>, tasks: List<SessionTask>, currentSessionId: String,
    ): Boolean = unseenCount(downloads, tasks, currentSessionId) > 0

    internal fun unseenCount(
        downloads: List<BackgroundDownload>, tasks: List<SessionTask>, currentSessionId: String,
    ): Int =
        downloads.count { it.drawerKey !in viewed && it.drawerKey !in marks.value.read &&
            (it.phase != DownloadPhase.Complete || (it.completedAt ?: 0L) >= trackingSince) } +
        tasks.count { task ->
            task.session.id != currentSessionId && task.visitKey !in viewed && task.drawerKey !in marks.value.read &&
                (!task.clearable || task.session.unread)
        }

    internal fun markForeground(task: SessionTask?, chips: List<BackgroundDownload>) {
        if (task?.visitKey in viewed && chips.all { it.drawerKey in viewed }) return
        saveVisits(viewed + listOfNotNull(task?.visitKey) + chips.map { it.drawerKey })
    }

    internal fun markViewed(downloads: List<BackgroundDownload>, tasks: List<SessionTask>,
        allDownloads: List<BackgroundDownload> = downloads) {
        val snapshot = buildSet {
            // The drawer only shows this session. Keep previously seen downloads from other sessions.
            allDownloads.forEach { if (it.drawerKey in viewed) add(it.drawerKey) }
            downloads.forEach { add(it.drawerKey) }
            tasks.forEach { add(it.visitKey) }
        }
        saveVisits(snapshot)
    }

    private fun saveVisits(snapshot: Set<String>) {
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

// turn/start and turn/end share the turn number, but have different event sequences.
internal val SessionTask.visitKey get() = "session/${session.id}/${turn?.let { "turn/$it" } ?: endSequence ?: startedAt ?: updatedAt}"
