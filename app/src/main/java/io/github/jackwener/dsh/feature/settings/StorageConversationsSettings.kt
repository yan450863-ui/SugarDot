package io.github.jackwener.dsh.feature.settings

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Process
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.ui.state.ToggleableState
import ui.feice.mochi.basic.MochiTriStateCheckbox
import ui.feice.mochi.basic.MochiCheckboxDefaults
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import java.text.NumberFormat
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
import io.github.jackwener.dsh.core.platform.ShellFiles
import io.github.jackwener.dsh.feature.conversation.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

// Android includes cache in dataBytes. Directory estimates never contribute to this total.
internal data class AppSpace(val app: Long, val data: Long, val cache: Long) {
    val total get() = app + data
    val userData get() = (data - cache).coerceAtLeast(0)
}

// Android's cache total includes system-managed files and allocation overhead.
internal fun cacheBreakdown(root: File, codeCache: File, photos: Long, total: Long?, checkActive: () -> Unit = {}): Map<Int, Long> {
    val sizes = linkedMapOf(
        R.string.storage_cache_engine to 0L,
        R.string.storage_cache_install to 0L,
        R.string.storage_cache_temp to 0L,
        R.string.storage_cache_images to photos,
        R.string.storage_cache_files to 0L,
        R.string.storage_cache_code to ShellFiles.directoryStats(codeCache, checkActive).first,
    )
    for (file in root.listFiles().orEmpty()) {
        val category = when (file.name) {
            PhotoStore.DIRECTORY -> continue // Already measured with pinned previews by PhotoStore.usage.
            "node24-android-cache" -> R.string.storage_cache_engine
            "linux-v2-download", "android-kit-download", "update", "selected-update.apk" -> R.string.storage_cache_install
            "tmp", "linux-tools", "linux-proot" -> R.string.storage_cache_temp
            else -> R.string.storage_cache_files
        }
        sizes[category] = sizes.getValue(category) + ShellFiles.directoryStats(file, checkActive).first
    }
    if (total != null) sizes[R.string.storage_cache_other] = total - sizes.values.sum()
    return sizes.filterValues { it > 0 }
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

internal fun archivedHistory(rows: List<SessionEntity>, query: String): List<SessionEntity> {
    val term = query.trim()
    return rows.filter { it.archived && it.hostId == null && it.title.contains(term, ignoreCase = true) }
}

@Composable
internal fun StorageConversationsSettings(home: HomeViewModel, openHistory: () -> Unit) {
    val rows by home.archivedConversations.collectAsStateWithLifecycle(initialValue = emptyList())
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("visual-web", 0) }
    var days by remember { mutableIntStateOf(prefs.getInt("photoDays", 30)) }
    var clearing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val feedback = rememberFeedback()
    var space by remember { mutableStateOf<AppSpace?>(null) }
    var available by remember { mutableLongStateOf(0) }
    var cache by remember { mutableStateOf(emptyMap<Int, Long>()) }
    var reading by remember { mutableStateOf(true) }
    var details by remember { mutableStateOf<LinuxExtension.Storage?>(null) }
    var failed by remember { mutableStateOf(false) }
    var refreshId by remember { mutableIntStateOf(0) }
    var cleanupId by remember { mutableIntStateOf(0) }
    LaunchedEffect(context, refreshId, cleanupId) {
        reading = true
        space = withContext(Dispatchers.IO) { readSpace(context) }
        val photos = withContext(Dispatchers.IO) { PhotoStore.usage(context) { ensureActive() } }
        available = photos.reclaimable
        val total = space?.cache
        cache = withContext(Dispatchers.IO) {
            cacheBreakdown(context.cacheDir, context.codeCacheDir, photos.total, total) { ensureActive() }
        }
        reading = false
    }
    // Clearing previews only changes cacheDir. Keep the separate filesDir scan and its result.
    LaunchedEffect(context, refreshId) {
        failed = false
        details = null
        details = try {
            withContext(Dispatchers.IO) { LinuxExtension.storage(context.filesDir) }
        } catch (_: IOException) {
            failed = true
            null
        }
    }
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SettingsCard {
                SettingsRow(stringResource(R.string.storage_used), divider = false) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(space?.let { size(it.total) } ?: if (reading) "…" else "—",
                            style = DshType.l20, color = Dsh.colors.actionInk)
                        IconBtn(R.drawable.dsw_refresh_outline, { refreshId++ }, size = 48.dp,
                            contentDescription = stringResource(R.string.sd_refresh), enabled = !reading && !clearing && (details != null || failed))
                    }
                }
                val current = space
                if (current != null) {
                    val parts = listOf(
                        Triple(R.string.storage_app, current.app, Dsh.colors.selectionAccent),
                        Triple(R.string.storage_data, current.userData, Dsh.colors.success),
                        Triple(R.string.storage_cache, current.cache, Dsh.colors.amber),
                    )
                    val percent = NumberFormat.getPercentInstance().apply { maximumFractionDigits = 1 }
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                        Row(Modifier.fillMaxWidth().height(14.dp).clip(CircleShape).background(Dsh.colors.bgLayer3)) {
                            for ((_, bytes, color) in parts) if (bytes > 0) {
                                Spacer(Modifier.weight(bytes.toFloat()).fillMaxHeight().background(color))
                            }
                        }
                        for ((label, bytes, color) in parts) {
                            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(top = 10.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Spacer(Modifier.size(9.dp).background(color, CircleShape))
                                Text(stringResource(label), Modifier.weight(1f), style = DshType.s14, color = Dsh.colors.labelPrimary)
                                Text(percent.format(bytes.toDouble() / current.total.coerceAtLeast(1)), style = DshType.xs13, color = Dsh.colors.labelSecondary)
                                Text(size(bytes), style = DshType.s14m, color = Dsh.colors.labelPrimary)
                            }
                        }
                    }
                } else if (!reading) {
                    Text(stringResource(R.string.storage_unknown), Modifier.padding(16.dp), color = Dsh.colors.labelSecondary)
                }
                val files = details
                if (files == null) {
                    SettingsRow(stringResource(R.string.storage_details), stringResource(if (failed) R.string.storage_unknown else R.string.storage_counting))
                } else {
                    StorageGroup(R.string.storage_details, Dsh.colors.success, mapOf(
                        R.string.storage_linux to files.linux, R.string.storage_kit to files.kit,
                        R.string.storage_media to files.attachments, R.string.storage_logs to files.logs,
                    ))
                }
                if (cache.isNotEmpty()) StorageGroup(R.string.storage_cache_details, Dsh.colors.amber, cache)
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
                        val request = feedback.begin()
                        scope.launch {
                            try {
                                val freed = withContext(Dispatchers.IO) { PhotoStore.clearUnused(context) }
                                feedback.show(context.getString(R.string.storage_released, size(freed)), request = request)
                                cleanupId++
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                feedback.show(context.getString(R.string.module_failed), error = true, request = request)
                            } finally { clearing = false }
                        }
                    }, Modifier.fillMaxWidth(), variant = BtnVariant.Outline, enabled = !clearing && !reading && available > 0L)
                }
            }
        }
        item { ArchiveLink(rows.size, openHistory) }
    }
}

@Composable
private fun StorageGroup(title: Int, color: Color, items: Map<Int, Long>) {
    val context = LocalContext.current
    val total = items.values.sum().coerceAtLeast(1)
    HDivider(Modifier.padding(start = 18.dp, top = 10.dp))
    Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val label = stringResource(title)
        Text(label, Modifier.settingSearchTarget(label), style = DshType.base16m, color = Dsh.colors.labelPrimary)
        for ((name, bytes) in items.entries.sortedByDescending { it.value }) {
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(name), Modifier.weight(1.25f), style = DshType.xs13, color = Dsh.colors.labelSecondary)
                ShareBar(bytes.toFloat() / total, color, Modifier.weight(1f))
                Text(Formatter.formatShortFileSize(context, bytes), style = DshType.xs13m, color = Dsh.colors.labelPrimary)
            }
        }
    }
}

@Composable
internal fun ArchiveLink(count: Int, openHistory: () -> Unit) {
    SettingsCard {
        SettingsRow(stringResource(R.string.storage_archived), onClick = openHistory, divider = false) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(count.toString(), style = DshType.base16, color = Dsh.colors.labelSecondary)
                DIcon(R.drawable.dsw_chevron_right_outline, size = 16.dp, tint = Dsh.colors.labelSecondary)
            }
        }
    }
}

internal fun availableHistory(rows: List<SessionEntity>, status: Map<String, RowStatus>) =
    rows.filter { it.canManageHistory(status[it.id] ?: RowStatus.Idle) }

@Composable
internal fun HistoryPage(rows: List<SessionEntity>, status: Map<String, RowStatus>,
                         onBack: () -> Unit, apply: (List<SessionEntity>, Boolean) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var pending by remember { mutableStateOf(emptyList<SessionEntity>()) }
    val matches = remember(rows, query) { archivedHistory(rows, query) }
    val eligible = remember(matches, status) { availableHistory(matches, status) }
    val chosen = eligible.filter { it.id in selected }
    fun finish() { selecting = false; selected = emptySet() }
    fun back() { if (selecting) finish() else onBack() }
    BackHandler(enabled = selecting) { finish() }
    val title = if (selecting) stringResource(R.string.history_selected, chosen.size)
        else stringResource(R.string.storage_archived)
    SettingsPage(title, ::back, scrollContent = false, actions = {
        DButton(stringResource(if (selecting) R.string.cancel else R.string.history_select), {
            if (selecting) finish() else selecting = true
        }, variant = BtnVariant.Ghost, enabled = selecting || eligible.isNotEmpty())
    }, footer = {
        if (selecting) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DButton(stringResource(R.string.unarchive_session), {
                apply(chosen, false)
                finish()
            }, Modifier.weight(1f), enabled = chosen.isNotEmpty())
            DButton(stringResource(R.string.delete), { pending = chosen }, Modifier.weight(1f),
                variant = BtnVariant.Danger, enabled = chosen.isNotEmpty())
        }
    }) {
        SettingsSearch(query, hintId = R.string.search_sessions) { query = it; selected = emptySet() }
        if (selecting) {
            val selection = when {
                chosen.isEmpty() -> ToggleableState.Off
                chosen.size == eligible.size -> ToggleableState.On
                else -> ToggleableState.Indeterminate
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).triStateToggleable(selection, enabled = eligible.isNotEmpty(), role = Role.Checkbox) {
                selected = if (selection == ToggleableState.On) emptySet() else eligible.mapTo(mutableSetOf()) { it.id }
            }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ms_all_select), Modifier.weight(1f), style = DshType.s14, color = Dsh.colors.labelPrimary)
                val c = Dsh.colors
                MochiTriStateCheckbox(selection, null, enabled = eligible.isNotEmpty(),
                    colors = MochiCheckboxDefaults.colors(c.selectionAccent, c.onSelectionAccent, c.labelTertiary))
            }
        }
        key(query) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (matches.isEmpty()) item { EmptyNote(stringResource(if (query.isBlank()) R.string.no_sessions else R.string.no_matching_sessions)) }
                items(matches, key = { it.id }) { session ->
                    HistoryItem(session, status[session.id] ?: RowStatus.Idle, selecting, session.id in selected,
                        toggle = {
                            if (it) selecting = true
                            selected = if (it) selected + session.id else selected - session.id
                        },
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
internal fun HistoryItem(session: SessionEntity, status: RowStatus, selecting: Boolean, checked: Boolean,
                         toggle: (Boolean) -> Unit, archive: () -> Unit, delete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val idle = session.canManageHistory(status)
    val actions = stringResource(R.string.more_actions)
    val action = if (selecting) Modifier.toggleable(checked && idle, enabled = idle, role = Role.Checkbox, onValueChange = toggle)
        else Modifier.pressable(onClick = { menu = true }, onClickLabel = actions,
            onLongClick = if (idle) ({ toggle(true) }) else null)
    SettingsCard {
        Row(Modifier.fillMaxWidth().then(action).heightIn(min = 60.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(session.title, style = DshType.base16, color = Dsh.colors.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(if (selecting && !idle) stringResource(R.string.storage_busy) else Fmt.dateTime(session.updatedAt), style = DshType.xs13, color = Dsh.colors.labelSecondary)
            }
            if (selecting) {
                if (idle) DCheckbox(checked, null)
            } else Box {
                DIcon(R.drawable.dsw_ellipsis_outline, size = 20.dp, tint = Dsh.colors.labelSecondary)
                DMenu(menu, { menu = false }) {
                    SessionHistoryActions(session, status, { menu = false; archive() }, { menu = false; deleting = true })
                }
            }
        }
    }
    if (deleting) DeleteSessionDialog(session, status, { deleting = false }, delete)
}
