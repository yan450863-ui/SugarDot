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
    private val marks = MutableStateFlow(TaskDrawerMarks(
        preferences.getStringSet("hidden", emptySet()).orEmpty().toSet(),
        preferences.getStringSet("read", emptySet()).orEmpty().toSet(),
    ))
    internal val state = marks.asStateFlow()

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
