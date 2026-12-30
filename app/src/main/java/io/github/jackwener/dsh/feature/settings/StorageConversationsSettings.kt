package io.github.jackwener.dsh.feature.settings

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Process
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.core.engine.LinuxExtension
import io.github.jackwener.dsh.feature.conversation.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

// Android includes cache in dataBytes. Directory estimates never contribute to this total.
internal data class AppSpace(val app: Long, val data: Long, val cache: Long) {
    val total get() = app + data
    val userData get() = (data - cache).coerceAtLeast(0)
}

private fun readSpace(context: Context): AppSpace? = try {
    val service = context.getSystemService(StorageStatsManager::class.java)
    val stats = service.queryStatsForUid(context.applicationInfo.storageUuid, Process.myUid())
    AppSpace(stats.appBytes, stats.dataBytes, stats.cacheBytes)
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

internal fun historyRows(rows: List<SessionEntity>, archived: Boolean, query: String): List<SessionEntity> {
    val term = query.trim()
    return rows.filter { it.archived == archived && it.title.contains(term, ignoreCase = true) }
}

@Composable
internal fun StorageConversationsSettings(home: HomeViewModel, openHistory: (Boolean) -> Unit) {
    val rows by home.localConversations.collectAsStateWithLifecycle(initialValue = emptyList())
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("visual-web", 0) }
    var days by remember { mutableIntStateOf(prefs.getInt("photoDays", 30)) }
    var clearing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val feedback = LocalFeedback.current
    var space by remember { mutableStateOf<AppSpace?>(null) }
    var available by remember { mutableLongStateOf(0) }
    var reading by remember { mutableStateOf(true) }
    var expanded by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<LinuxExtension.Storage?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(expanded, reading) {
        if (!expanded || reading) return@LaunchedEffect
        failed = false
        details = try {
            withContext(Dispatchers.IO) { LinuxExtension.storage(context.filesDir) }
        } catch (_: IOException) {
            failed = true
            null
        }
    }
    suspend fun refresh() {
        reading = true
        details = null
        space = withContext(Dispatchers.IO) { readSpace(context) }
        available = withContext(Dispatchers.IO) { PhotoStore.reclaimable(context) }
        reading = false
    }
    LaunchedEffect(context) { refresh() }
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SettingsCard {
                SettingsRow(stringResource(R.string.storage_used), divider = false) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(space?.let { size(it.total) } ?: if (reading) "…" else "—",
                            style = DshType.l20, color = Dsh.colors.brandPrimary)
                        IconBtn(R.drawable.dsw_refresh_outline, { scope.launch { refresh() } }, size = 48.dp,
                            contentDescription = stringResource(R.string.sd_refresh), enabled = !reading && !clearing)
                    }
                }
                val current = space
                if (current != null) {
                    SizeLine(R.string.storage_app, size(current.app))
                    SizeLine(R.string.storage_data, size(current.userData))
                    SizeLine(R.string.storage_cache, size(current.cache))
                    SettingsRow(stringResource(R.string.storage_details), onClick = { expanded = !expanded }) {
                        Chevron(open = expanded, tint = Dsh.colors.labelSecondary)
                    }
                    if (expanded) {
                        val data = details
                        if (data != null) StorageBreakdown(data)
                        else Text(if (failed) stringResource(R.string.storage_unknown) else stringResource(R.string.storage_counting),
                            Modifier.padding(16.dp), style = DshType.s14, color = Dsh.colors.labelSecondary)
                    }
                } else if (!reading) {
                    Text(stringResource(R.string.storage_unknown), Modifier.padding(16.dp), color = Dsh.colors.labelSecondary)
                }
            }
        }
        item {
            SettingsCard {
                SettingsRow(stringResource(R.string.storage_cleanup), stringResource(R.string.storage_policy),
                    divider = false, stacked = true) {
                    val periods = listOf(7, 30, 90)
                    Segmented(periods.map { stringResource(R.string.storage_days, it) }, periods.indexOf(days), { index ->
                        days = periods[index]
                        prefs.edit().putInt("photoDays", days).apply()
                    })
                    DButton(stringResource(R.string.storage_clear, if (clearing || reading) "…" else size(available)), {
                        clearing = true
                        scope.launch {
                            val freed = withContext(Dispatchers.IO) { PhotoStore.clearUnused(context) }
                            feedback?.show(context.getString(R.string.storage_released, size(freed)))
                            refresh()
                            clearing = false
                        }
                    }, Modifier.fillMaxWidth(), variant = BtnVariant.Outline, enabled = !clearing && !reading && available > 0L)
                }
            }
        }
        item { HistoryLinks(rows, openHistory) }
    }
}

@Composable
internal fun StorageBreakdown(data: LinuxExtension.Storage) {
    val context = LocalContext.current
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    SizeLine(R.string.storage_linux, size(data.linux))
    SizeLine(R.string.storage_kit, size(data.kit))
    SizeLine(R.string.storage_media, size(data.attachments))
    SizeLine(R.string.storage_logs, size(data.logs))
}

@Composable
internal fun HistoryLinks(rows: List<SessionEntity>, openHistory: (Boolean) -> Unit) {
    val archived = rows.count { it.archived }
    Text(stringResource(R.string.storage_chats), Modifier.padding(start = 4.dp, top = 8.dp, bottom = 8.dp),
        style = DshType.s14, color = Dsh.colors.labelSecondary)
    SettingsCard {
        for (inArchive in listOf(false, true)) {
            SettingsRow(stringResource(if (inArchive) R.string.storage_archived else R.string.storage_current),
                onClick = { openHistory(inArchive) }, divider = inArchive) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text((if (inArchive) archived else rows.size - archived).toString(), style = DshType.base16, color = Dsh.colors.labelSecondary)
                    DIcon(R.drawable.dsw_chevron_right_outline, size = 16.dp, tint = Dsh.colors.labelSecondary)
                }
            }
        }
    }
}

internal fun availableHistory(rows: List<SessionEntity>, status: Map<String, RowStatus>) =
    rows.filter { it.canManageHistory(status[it.id] ?: RowStatus.Idle) }

@Composable
internal fun HistoryPage(rows: List<SessionEntity>, status: Map<String, RowStatus>, archived: Boolean,
                         onBack: () -> Unit, apply: (List<SessionEntity>, Boolean) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var pending by remember { mutableStateOf(emptyList<SessionEntity>()) }
    val matches = remember(rows, archived, query) { historyRows(rows, archived, query) }
    val eligible = remember(matches, status) { availableHistory(matches, status) }
    val chosen = eligible.filter { it.id in selected }
    fun finish() { selecting = false; selected = emptySet() }
    fun back() { if (selecting) finish() else onBack() }
    BackHandler(enabled = selecting) { finish() }
    val title = if (selecting) stringResource(R.string.history_selected, chosen.size)
        else stringResource(if (archived) R.string.storage_archived else R.string.storage_current)
    SettingsPage(title, ::back, scrollContent = false, actions = {
        DButton(stringResource(if (selecting) R.string.cancel else R.string.history_select), {
            if (selecting) finish() else selecting = true
        }, variant = BtnVariant.Ghost, enabled = selecting || eligible.isNotEmpty())
    }, footer = {
        if (selecting) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DButton(stringResource(if (archived) R.string.unarchive_session else R.string.archive_session), {
                apply(chosen, false)
                finish()
            }, Modifier.weight(1f), enabled = chosen.isNotEmpty())
            DButton(stringResource(R.string.delete), { pending = chosen }, Modifier.weight(1f),
                variant = BtnVariant.Danger, enabled = chosen.isNotEmpty())
        }
    }) {
        DInput(query, { query = it; selected = emptySet() }, placeholder = stringResource(R.string.search_sessions))
        if (selecting) {
            val all = eligible.isNotEmpty() && chosen.size == eligible.size
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(all, enabled = eligible.isNotEmpty(), role = Role.Checkbox) {
                selected = if (all) emptySet() else eligible.mapTo(mutableSetOf()) { it.id }
            }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ms_all_select), Modifier.weight(1f), style = DshType.s14, color = Dsh.colors.labelPrimary)
                DCheckbox(all, null)
            }
        }
        key(query) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (matches.isEmpty()) item { EmptyNote(stringResource(if (query.isBlank()) R.string.no_sessions else R.string.no_matching_sessions)) }
                items(matches, key = { it.id }) { session ->
                    HistoryItem(session, status[session.id] ?: RowStatus.Idle, selecting, session.id in selected,
                        toggle = { selected = if (it) selected + session.id else selected - session.id },
                        archive = { apply(listOf(session), false) }, delete = { apply(listOf(session), true) })
                }
            }
        }
    }
    val confirmed = pending
    if (confirmed.isNotEmpty()) {
        val ids = chosen.mapTo(mutableSetOf()) { it.id }
        DeleteHistoryDialog(confirmed.take(3).joinToString(", ", postfix = if (confirmed.size > 3) "…" else "") { it.title },
            confirmed.size, confirmed.all { it.id in ids }, { pending = emptyList() }, {
                apply(confirmed, true)
                finish()
            })
    }
}

@Composable
internal fun SizeLine(label: Int, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 7.dp)) {
        Text(stringResource(label), Modifier.weight(1f), style = DshType.s14, color = Dsh.colors.labelSecondary)
        Text(value, style = DshType.s14, color = Dsh.colors.labelPrimary)
    }
}

@Composable
internal fun HistoryItem(session: SessionEntity, status: RowStatus, selecting: Boolean, checked: Boolean,
                         toggle: (Boolean) -> Unit, archive: () -> Unit, delete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val idle = session.canManageHistory(status)
    val selection = if (selecting) Modifier.toggleable(checked && idle, enabled = idle, role = Role.Checkbox, onValueChange = toggle) else Modifier
    SettingsCard {
        Row(Modifier.fillMaxWidth().then(selection).padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(session.title, style = DshType.base16, color = Dsh.colors.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(if (selecting && !idle) stringResource(R.string.storage_busy) else Fmt.dateTime(session.updatedAt), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            }
            if (selecting) {
                if (idle) DCheckbox(checked, null, Modifier.padding(end = 10.dp))
            } else Box {
                IconBtn(R.drawable.dsw_ellipsis_outline, { menu = true }, size = 48.dp,
                    contentDescription = stringResource(R.string.more_actions))
                DMenu(menu, { menu = false }) {
                    SessionHistoryActions(session, status, { menu = false; archive() }, { menu = false; deleting = true })
                }
            }
        }
    }
    if (deleting) DeleteSessionDialog(session, status, { deleting = false }, delete)
}
