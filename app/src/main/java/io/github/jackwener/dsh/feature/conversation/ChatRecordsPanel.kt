package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.mainchat.memoryCategories
import io.github.jackwener.dsh.core.mainchat.MemoryLayer
import io.github.jackwener.dsh.core.mainchat.memoryExpired
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.LocalSugarSettings
import io.github.jackwener.dsh.core.designsystem.rememberFeedback
import io.github.jackwener.dsh.feature.settings.SettingsSearch
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.mainchat.ChatRecord
import io.github.jackwener.dsh.core.mainchat.ChatRecords
import io.github.jackwener.dsh.core.mainchat.ChatReminder
import io.github.jackwener.dsh.core.mainchat.RecordDraft
import io.github.jackwener.dsh.core.mainchat.RecordKind
import io.github.jackwener.dsh.core.mainchat.ReminderState
import io.github.jackwener.dsh.core.mainchat.recordDate
import io.github.jackwener.dsh.core.mainchat.recordTime
import io.github.jackwener.dsh.core.session.MainConversation
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal data class ChatRecordsRequest(val kind: RecordKind? = null, val query: String = "", val id: String? = null, val notebookSession: String? = null,
    val includeLegacy: Boolean = true) {
    fun includes(session: String?) = session == notebookSession || (includeLegacy && session == null)
}
internal data class ChatRecordReceipt(@StringRes val label: Int, val record: ChatRecord? = null,
                                      @StringRes val detail: Int? = null, val undo: Boolean = false)

@StringRes
private fun ReminderState.label(): Int? = when (this) {
    ReminderState.NONE -> null
    ReminderState.SCHEDULED -> R.string.chat_scheduled
    ReminderState.APPROXIMATE -> R.string.chat_approximate
    ReminderState.BLOCKED -> R.string.chat_blocked
    ReminderState.PAST -> R.string.chat_past
    ReminderState.DELIVERED -> R.string.chat_delivered
}

internal fun ChatRecords.Saved.receipt() = ChatRecordReceipt(
    R.string.chat_saved, record, reminder.label(), undo = inserted,
)

private fun formatRecordDate(d: RecordDraft): String? = d.date?.let {
    if (d.time == null) it.toString() else "$it ${d.time} ${d.zone.id}"
}

@Composable
internal fun ChatRecordsPanel(request: ChatRecordsRequest,
                              projectId: String? = null, allProjects: Boolean = false, projectName: (String) -> String? = { null },
                              projectIds: List<String> = listOfNotNull(projectId),
                              onReceipt: (ChatRecordReceipt) -> Unit) {
    val context = LocalContext.current
    val feedback = if (LocalSugarSettings.current) rememberFeedback() else null
    val change by ChatRecords.changes.collectAsStateWithLifecycle()
    var rows by remember { mutableStateOf<List<ChatRecord>?>(null) }
    var failed by remember { mutableStateOf(false) }
    val kindFilter = request.kind ?: RecordKind.NOTE
    val plan = kindFilter == RecordKind.PLAN
    var query by remember(request) { mutableStateOf(request.query) }
    var dateFilter by remember(request) { mutableStateOf<LocalDate?>(null) }
    var pickDay by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<ChatRecord?>(null) }
    var create by remember { mutableStateOf<RecordKind?>(null) }
    var focusHandled by remember(request) { mutableStateOf(false) }
    LaunchedEffect(change) {
        try {
            rows = ChatRecords.list(context, MainConversation.ID)
            failed = false
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) {
            failed = true
            rows = emptyList()
            feedback?.show(context.getString(R.string.chat_read_error), error = true)
        }
    }
    LaunchedEffect(request, rows, failed) {
        val id = request.id ?: return@LaunchedEffect
        if (focusHandled || failed || rows == null) return@LaunchedEffect
        focusHandled = true
        val selected = rows?.firstOrNull { it.id == id && (it.draft.kind != RecordKind.MEMORY || allProjects || it.draft.projectId == projectId) && request.includes(it.draft.notebookSession) }
        if (selected != null) {
            edit = selected
        } else onReceipt(ChatRecordReceipt(R.string.chat_missing))
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (kindFilter == RecordKind.NOTE && request.notebookSession != null) {
                Text(stringResource(R.string.work_note_hint), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
            }
            if (kindFilter == RecordKind.MEMORY) {
                var enabled by remember { mutableStateOf(ChatRecords.writable(context)) }
                var readOnly by remember { mutableStateOf(ChatRecords.readable(context) && !enabled) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("自动记忆", Modifier.weight(1f), style = DshType.s14)
                    io.github.jackwener.dsh.core.designsystem.DSwitch(enabled, { value ->
                        ChatRecords.setAutomatic(context, value)
                        enabled = value
                        readOnly = false
                    }, true)
                }
                if (readOnly) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("仅读取已有记忆", Modifier.weight(1f), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
                        TextButton(onClick = { ChatRecords.setAutomatic(context, false); readOnly = false }) { Text("停止读取") }
                    }
                } else Text(if (enabled) "普通对话用全局记忆，项目内共享，临时对话除外。" else "不自动读取或写入记忆", style = DshType.xxs12, color = Dsh.colors.labelSecondary)
                val latest by ChatRecords.undoable.collectAsStateWithLifecycle()
                val undoScope = rememberCoroutineScope()
                latest?.takeIf { allProjects || it.after.all { row -> row.draft.projectId == projectId } }?.let { change ->
                    var undoError by remember(change) { mutableStateOf<String?>(null) }
                    TextButton({ undoScope.launch {
                        val result = try {
                            if (ChatRecords.undo(context, change)) R.string.settings_undo_ok else R.string.settings_undo_conflict
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { R.string.settings_undo_failed }
                        val message = context.getString(result)
                        if (feedback != null) {
                            undoError = message.takeUnless { result == R.string.settings_undo_ok }
                            feedback.show(message, error = undoError != null)
                        } else android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
                    } }) { Text(change.label + " · 撤销上次变更") }
                    undoError?.let { Text(it, color = Dsh.colors.error) }
                }
            }
            if (feedback != null) SettingsSearch(query, hintId = R.string.chat_search) { query = it }
            else DInput(query, { query = it }, placeholder = stringResource(R.string.chat_search))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ create = kindFilter }) {
                    Text(stringResource(addRecordLabel(kindFilter)))
                }
                if (plan) {
                    TextButton({ pickDay = true }) { Text(dateFilter?.toString() ?: stringResource(R.string.chat_calendar)) }
                    if (dateFilter != null) TextButton({ dateFilter = null }) { Text(stringResource(R.string.chat_all_dates)) }
                }
            }
            val memory = kindFilter == RecordKind.MEMORY
            val shown = remember(rows, query, dateFilter, request, projectId, allProjects) { rows.orEmpty().filter { rec ->
                val d = rec.draft
                request.includes(d.notebookSession) &&
                    (!memory || allProjects || d.projectId == projectId) &&
                    (d.kind == kindFilter || kindFilter == RecordKind.NOTE && d.kind == RecordKind.CAUTION) &&
                    (dateFilter == null || d.date == dateFilter) && (d.text.contains(query.trim(), ignoreCase = true) ||
                        memory && "${d.category}/${d.folder}".contains(query.trim(), ignoreCase = true))
            }.let { if (plan) it.sortedWith(compareBy<ChatRecord> { row -> row.draft.done }
                .thenBy { row -> row.draft.date ?: LocalDate.MAX }.thenBy { row -> row.draft.time })
                else if (memory) it.sortedWith(compareBy<ChatRecord> { row -> row.draft.projectId.orEmpty() }
                    .thenBy { row -> row.draft.layer == MemoryLayer.Archive }.thenByDescending { row -> row.draft.locked }
                    .thenByDescending { row -> row.updatedAt }) else it } }
            val groups = remember(shown, memory) { shown.groupBy { if (memory) it.draft.projectId.orEmpty() else "" } }
            var collapsed by remember(query) { mutableStateOf(emptySet<String>()) }
            if (failed) Text(stringResource(R.string.chat_read_error))
            else if (rows != null && shown.isEmpty()) Text(stringResource(R.string.chat_empty))
            LazyColumn(Modifier.weight(1f)) {
                groups.forEach { (path, records) ->
                    val title = if (path.isEmpty()) "全局记忆" else "项目记忆 · ${projectName(path) ?: path.take(8)}"
                    if (memory) item(key = "path:$path") {
                        Text((if (path in collapsed) "▸  " else "▾  ") + "$title  ·  ${records.size}", style = DshType.s14,
                            modifier = Modifier.fillMaxWidth().clickable {
                                collapsed = if (path in collapsed) collapsed - path else collapsed + path
                            }.padding(vertical = 10.dp))
                    }
                    if (path !in collapsed) items(records, key = { it.id }) { row ->
                    Column(Modifier.fillMaxWidth().clickable { edit = row }.padding(vertical = 10.dp)) {
                        if (kindFilter == RecordKind.NOTE) {
                            Text(stringResource(when {
                                row.draft.notebookSession == null -> R.string.work_legacy_note
                                row.draft.fromChat -> R.string.work_model_note
                                else -> R.string.work_user_note
                            }), style = DshType.xxs12m, color = Dsh.colors.link)
                        }
                        if (row.draft.kind == RecordKind.MEMORY) {
                            val date = java.text.DateFormat.getDateTimeInstance(3, 3).format(java.util.Date(row.updatedAt))
                            val status = when {
                                row.draft.layer == MemoryLayer.Archive -> " · 不再适用"
                                row.draft.locked -> " · 已固定"
                                row.memoryExpired() -> " · 已过期"
                                else -> ""
                            }
                            Text("${row.draft.category} · $date$status", style = DshType.xxs12, color = Dsh.colors.labelSecondary)
                        }
                        Text(row.draft.text, style = DshType.s14, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        val status = ChatReminder.state(context, row).label()
                        val caption = listOfNotNull(formatRecordDate(row.draft), when {
                            row.draft.done -> stringResource(R.string.chat_done)
                            row.draft.pinned -> stringResource(R.string.chat_pin)
                            row.draft.kind == RecordKind.CAUTION -> stringResource(R.string.chat_caution)
                            else -> null
                        }, status?.let { stringResource(it) }).joinToString(" · ")
                        if (caption.isNotBlank()) Text(caption, style = DshType.xxs12, color = Dsh.colors.labelSecondary)
                    }
                    HorizontalDivider(color = Dsh.colors.borderL4)
                    }
                }
            }
    }
    if (pickDay) RecordDatePicker(dateFilter, { dateFilter = it; pickDay = false }, { pickDay = false })
    val current = edit
    val kind = current?.draft?.kind ?: create
    if (kind != null) {
        RecordEditor(kind, current, dateFilter, projectId, request.notebookSession, onClose = { edit = null; create = null }, projectIds = projectIds, projectName = projectName, onReceipt = onReceipt)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordDatePicker(date: LocalDate?, onSelect: (LocalDate) -> Unit, onClose: () -> Unit) {
    val picker = rememberDatePickerState(initialSelectedDateMillis =
        (date ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(onClose, confirmButton = {
        TextButton({
            picker.selectedDateMillis?.let { onSelect(Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate()) }
        }, enabled = picker.selectedDateMillis != null) { Text(stringResource(android.R.string.ok)) }
    }, dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } }) { DatePicker(picker) }
}

@Composable
private fun RecordEditor(kind: RecordKind, record: ChatRecord?, defaultDate: LocalDate?, projectId: String?, notebookSession: String?, onClose: () -> Unit,
                         projectIds: List<String>, projectName: (String) -> String?,
                         onReceipt: (ChatRecordReceipt) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember(record) { mutableStateOf(record?.draft?.text.orEmpty()) }
    var category by remember(record) { mutableStateOf(record?.draft?.category ?: "偏好") }
    val folder by remember(record) { mutableStateOf(record?.draft?.folder ?: "通用") }
    var layer by remember(record) { mutableStateOf(record?.draft?.layer ?: MemoryLayer.Deep) }
    var locked by remember(record) { mutableStateOf(record?.draft?.locked == true) }
    var space by remember(record, projectId) { mutableStateOf(if (record == null) projectId else record.draft.projectId) }
    var deadline by remember(record) { mutableStateOf(record?.draft?.until?.toString().orEmpty()) }
    var errorLabel by remember(record) { mutableStateOf(R.string.chat_invalid) }
    var caution by remember(record, kind) { mutableStateOf(kind == RecordKind.CAUTION) }
    var pinned by remember(record) { mutableStateOf(record?.draft?.pinned ?: (kind == RecordKind.CAUTION)) }
    var done by remember(record) { mutableStateOf(record?.draft?.done == true) }
    var date by remember(record) { mutableStateOf((record?.draft?.date ?: defaultDate)?.toString().orEmpty()) }
    var time by remember(record) { mutableStateOf(record?.draft?.time?.toString().orEmpty()) }
    var pickDay by remember { mutableStateOf(false) }
    var original by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val dismiss: () -> Unit = { if (!busy) onClose() }
    DDialog(dismiss, stringResource(if (record != null) R.string.chat_edit else addRecordLabel(kind)), buttons = {
        val feedback = if (LocalSugarSettings.current) rememberFeedback() else null
        DButton(stringResource(R.string.cancel), dismiss, variant = BtnVariant.Outline, enabled = !busy)
        DButton(stringResource(R.string.save), {
            val d = recordDate(date.trim())
            val t = recordTime(time.trim())
            if (kind == RecordKind.PLAN && (date.isNotBlank() && d == null || time.isNotBlank() && t == null)) {
                errorLabel = R.string.chat_invalid
                error = true
            } else {
                busy = true
                scope.launch {
                    try {
                        val actualKind = if (kind == RecordKind.PLAN || kind == RecordKind.MEMORY) kind else if (caution) RecordKind.CAUTION else RecordKind.NOTE
                        val saved = ChatRecords.save(context, MainConversation.ID, RecordDraft(actualKind, text.trim(),
                            d.takeIf { actualKind == RecordKind.PLAN }, t.takeIf { actualKind == RecordKind.PLAN },
                            record?.draft?.zone ?: ZoneId.systemDefault(), if (actualKind == RecordKind.MEMORY) false else pinned,
                            done, category, locked, layer, folder.trim().ifBlank { "通用" }, record?.draft?.fromChat == true,
                            space.takeIf { actualKind == RecordKind.MEMORY },
                            if (record == null) notebookSession else record.draft.notebookSession,
                            until = if (actualKind == RecordKind.MEMORY && space == null && deadline.isNotBlank())
                                requireNotNull(recordDate(deadline.trim())).also { require(it.year in 1970..9999) } else null),
                            id = record?.id, expected = record)
                        onReceipt(if (record == null && !saved.inserted) saved.receipt().copy(label = R.string.chat_duplicate) else saved.receipt())
                        onClose()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (e: Exception) {
                        errorLabel = if (e.message == "memory_conflict") R.string.settings_memory_conflict else R.string.chat_invalid
                        error = true
                        feedback?.show(context.getString(R.string.sugar_settings_save_failed), error = true)
                    }
                    finally { busy = false }
                }
            }
        }, enabled = !busy && text.isNotBlank())
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            DInput(text, { if (it.length <= 4000) { text = it; error = false } }, singleLine = false, enabled = !busy)
            if (kind == RecordKind.MEMORY) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    memoryCategories.forEach { name -> FilterChip(category == name, { category = name }, enabled = !busy, label = { Text(name) }) }
                }
                if (record == null && projectIds.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(space == null, { space = null }, enabled = !busy, label = { Text("全局记忆") })
                        projectIds.forEach { id ->
                            FilterChip(space == id, { space = id }, enabled = !busy, label = { Text(projectName(id) ?: id.take(8)) })
                        }
                    }
                } else Text(space?.let { "项目记忆 · ${projectName(it) ?: it.take(8)}" } ?: "全局记忆", style = DshType.xxs12)
                if (folder != "通用") Text("主题 · $folder", style = DshType.xxs12)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(locked, { locked = !locked }, enabled = !busy, label = { Text(if (locked) "已固定" else "固定") })
                    if (record != null) FilterChip(layer == MemoryLayer.Archive, {
                        layer = if (layer == MemoryLayer.Archive) MemoryLayer.Deep else MemoryLayer.Archive
                    }, enabled = !busy, label = { Text(if (layer == MemoryLayer.Archive) "恢复使用" else "不再适用") })
                }
                if (space == null && !locked) DInput(deadline, { deadline = it.take(10) }, placeholder = "可选截止日期 YYYY-MM-DD", enabled = !busy)
            }
            if (kind == RecordKind.PLAN) {
                DInput(date, { date = it; error = false }, placeholder = stringResource(R.string.chat_date), enabled = !busy)
                TextButton({ pickDay = true }, enabled = !busy) { Text(stringResource(R.string.chat_choose_date)) }
                DInput(time, { time = it; error = false }, placeholder = stringResource(R.string.chat_time), enabled = !busy)
                FilterChip(done, { done = !done }, label = { Text(stringResource(R.string.chat_done)) }, enabled = !busy)
                if (record != null && ChatReminder.state(context, record) == ReminderState.BLOCKED) {
                    TextButton({
                        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                    }) { Text(stringResource(R.string.chat_notification_settings)) }
                }
            } else if (kind != RecordKind.MEMORY) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(caution, { caution = !caution; if (caution) pinned = true }, label = { Text(stringResource(R.string.chat_caution)) }, enabled = !busy)
                FilterChip(pinned, { pinned = !pinned }, label = { Text(stringResource(R.string.chat_pin)) }, enabled = !busy)
            }
            if (record?.original != null) {
                TextButton({ original = !original }) { Text(stringResource(R.string.chat_original)) }
                if (original) Text(record.original, style = DshType.xxs12)
            }
            if (record != null) TextButton({ error = false; confirmDelete = true }, enabled = !busy) {
                Text(stringResource(R.string.delete))
            }
            if (error) {
                val detail = stringResource(errorLabel)
                Text(detail, color = Dsh.colors.error)
                if (LocalSugarSettings.current && (errorLabel == R.string.settings_delete_failed || errorLabel == R.string.memory_changed)) {
                    val feedback = rememberFeedback()
                    LaunchedEffect(error, confirmDelete) { if (!confirmDelete) feedback.show(detail, error = true) }
                }
            }
        }
    }
    if (pickDay) RecordDatePicker(recordDate(date), { date = it.toString(); pickDay = false }, { pickDay = false })
    if (confirmDelete && record != null) DDialog({ if (!busy) confirmDelete = false }, stringResource(R.string.chat_delete_confirm), buttons = {
        DButton(stringResource(R.string.cancel), { confirmDelete = false }, variant = BtnVariant.Outline, enabled = !busy)
        DButton(stringResource(R.string.delete), {
            busy = true
            scope.launch {
                try {
                    val removed = ChatRecords.remove(context, MainConversation.ID, record.id, expected = record)
                    confirmDelete = false
                    if (!removed && kind == RecordKind.MEMORY) {
                        errorLabel = R.string.memory_changed
                        error = true
                    } else {
                        onReceipt(ChatRecordReceipt(if (removed) R.string.chat_deleted else R.string.chat_missing))
                        onClose()
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    errorLabel = R.string.settings_delete_failed
                    error = true
                    confirmDelete = false
                }
                finally { busy = false }
            }
        }, enabled = !busy)
    }) {}
}

@StringRes private fun addRecordLabel(kind: RecordKind) = when (kind) {
    RecordKind.MEMORY -> R.string.chat_add_memory
    RecordKind.PLAN -> R.string.chat_add_plan
    else -> R.string.chat_add_note
}
