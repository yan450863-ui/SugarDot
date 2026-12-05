package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.engine.MainMemory
import io.github.jackwener.dsh.core.mainchat.ChatRecord
import io.github.jackwener.dsh.core.mainchat.ChatRecords
import io.github.jackwener.dsh.core.mainchat.ChatReminder
import io.github.jackwener.dsh.core.mainchat.RecordCommand
import io.github.jackwener.dsh.core.mainchat.RecordDraft
import io.github.jackwener.dsh.core.mainchat.RecordKind
import io.github.jackwener.dsh.core.mainchat.ReminderState
import io.github.jackwener.dsh.core.mainchat.parseRecordCommand
import io.github.jackwener.dsh.core.mainchat.recordDate
import io.github.jackwener.dsh.core.mainchat.recordTime
import io.github.jackwener.dsh.core.session.MainConversation
import io.github.jackwener.dsh.feature.settings.SurfaceMemoryNotes
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal data class ChatRecordsRequest(val kind: RecordKind? = null, val query: String = "", val id: String? = null)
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

internal class ChatRecordsController(private val receiptSink: (ChatRecordReceipt) -> Unit) {
    private var saving = false

    fun submit(
        context: Context, sessionId: String, composerSessionId: String, text: String,
        attachments: Boolean, scope: kotlinx.coroutines.CoroutineScope, display: (ChatRecordsRequest) -> Unit,
        clear: () -> Unit,
    ): Boolean {
        if (!MainConversation.isMain(sessionId) || composerSessionId != sessionId) return false
        val command = parseRecordCommand(text, ZonedDateTime.now()) ?: return false
        if (attachments) {
            receiptSink(ChatRecordReceipt(R.string.chat_attachments)); return true
        }
        when (command) {
            RecordCommand.Invalid -> receiptSink(ChatRecordReceipt(R.string.chat_invalid))
            RecordCommand.NeedTime -> receiptSink(ChatRecordReceipt(R.string.chat_need_time))
            is RecordCommand.Find -> {
                display(ChatRecordsRequest(command.kind, command.query))
                clear()
            }
            is RecordCommand.Save -> if (!saving) {
                saving = true
                scope.launch {
                    try {
                        val saved = ChatRecords.save(context, sessionId, command.draft, original = command.original)
                        receiptSink(if (saved.inserted) saved.receipt() else saved.receipt().copy(label = R.string.chat_duplicate))
                        clear()
                    } catch (error: CancellationException) { throw error }
                    catch (_: Exception) { receiptSink(ChatRecordReceipt(R.string.chat_invalid)) }
                    finally { saving = false }
                }
            }
        }
        return true
    }
}

@Composable
internal fun ChatReceiptView(receipt: ChatRecordReceipt, locate: (ChatRecordsRequest) -> Unit,
                             onUndo: (() -> Unit)?, onDismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
        .background(Dsh.colors.selector, RoundedCornerShape(14.dp)).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).then(if (receipt.record != null) Modifier.clickable {
            locate(ChatRecordsRequest(receipt.record.draft.kind, id = receipt.record.id))
        } else Modifier).padding(vertical = 8.dp)) {
            Text(stringResource(receipt.label), style = DshType.s14)
            receipt.record?.let {
                Text(listOfNotNull(it.draft.text.lineSequence().firstOrNull(), formatRecordDate(it.draft))
                    .joinToString(" · "), style = DshType.xxs12, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            receipt.detail?.let { Text(stringResource(it), style = DshType.xxs12) }
        }
        if (onUndo != null) TextButton(onUndo) { Text(stringResource(R.string.chat_undo)) }
        TextButton(onDismiss) { Text(stringResource(R.string.close)) }
    }
}

private fun formatRecordDate(d: RecordDraft): String? = d.date?.let {
    if (d.time == null) it.toString() else "$it ${d.time} ${d.zone.id}"
}

@Composable
internal fun ChatRecordsPanel(request: ChatRecordsRequest, onClose: () -> Unit,
                              onReceipt: (ChatRecordReceipt) -> Unit) {
    val context = LocalContext.current
    val change by ChatRecords.changes.collectAsStateWithLifecycle()
    var rows by remember { mutableStateOf<List<ChatRecord>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var tab by remember(request) { mutableStateOf(if (request.kind == RecordKind.PLAN) 2 else 0) }
    var query by remember(request) { mutableStateOf(request.query) }
    var filter by remember(request) { mutableStateOf(request.kind) }
    var dateFilter by remember(request) { mutableStateOf<LocalDate?>(null) }
    var pickDay by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<ChatRecord?>(null) }
    var create by remember { mutableStateOf<RecordKind?>(null) }
    var memory by remember { mutableStateOf(false) }
    var focusHandled by remember(request) { mutableStateOf(false) }
    LaunchedEffect(change) {
        try {
            rows = ChatRecords.list(context, MainConversation.ID)
            failed = false
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { failed = true; rows = emptyList() }
    }
    LaunchedEffect(request, rows, failed) {
        val id = request.id ?: return@LaunchedEffect
        if (focusHandled || failed || rows == null) return@LaunchedEffect
        focusHandled = true
        val selected = rows?.firstOrNull { it.id == id }
        if (selected != null) {
            tab = if (selected.draft.kind == RecordKind.PLAN) 2 else 0
            filter = null
            edit = selected
        } else onReceipt(ChatRecordReceipt(R.string.chat_missing))
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.chat_records), Modifier.weight(1f), style = DshType.s14)
            TextButton(onClose) { Text(stringResource(R.string.close)) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            listOf(R.string.chat_note, R.string.chat_memory, R.string.chat_plan).forEachIndexed { i, title ->
                FilterChip(tab == i, { tab = i; filter = null; query = ""; dateFilter = null },
                    label = { Text(stringResource(title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.weight(1f))
            }
        }
        if (tab == 1) {
            if (!MainMemory.enabled(context)) Text(stringResource(R.string.chat_memory_off), style = DshType.s14)
            TextButton({ memory = true }, enabled = MainMemory.available(context)) {
                Text(stringResource(R.string.surface_memory_manage))
            }
        } else {
            DInput(query, { query = it }, placeholder = stringResource(R.string.chat_search))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ create = if (tab == 0) RecordKind.NOTE else RecordKind.PLAN }) {
                    Text(stringResource(if (tab == 0) R.string.chat_add_note else R.string.chat_add_plan))
                }
                if (tab == 2) {
                    TextButton({ pickDay = true }) { Text(dateFilter?.toString() ?: stringResource(R.string.chat_calendar)) }
                    if (dateFilter != null) TextButton({ dateFilter = null }) { Text(stringResource(R.string.chat_all_dates)) }
                }
            }
            val shown = rows.orEmpty().filter { rec ->
                val d = rec.draft
                (if (tab == 2) d.kind == RecordKind.PLAN else d.kind != RecordKind.PLAN) &&
                    (filter == null || d.kind == filter || filter == RecordKind.NOTE && d.kind == RecordKind.CAUTION) &&
                    (dateFilter == null || d.date == dateFilter) && d.text.contains(query.trim(), ignoreCase = true)
            }.let { if (tab == 2) it.sortedWith(compareBy<ChatRecord> { row -> row.draft.done }
                .thenBy { row -> row.draft.date ?: LocalDate.MAX }.thenBy { row -> row.draft.time }) else it }
            if (failed) Text(stringResource(R.string.chat_read_error))
            else if (rows != null && shown.isEmpty()) Text(stringResource(R.string.chat_empty))
            LazyColumn(Modifier.weight(1f)) {
                items(shown, key = { it.id }) { row ->
                    Column(Modifier.fillMaxWidth().clickable { edit = row }.padding(vertical = 10.dp)) {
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
    if (memory) SurfaceMemoryNotes { memory = false }
    if (pickDay) RecordDatePicker(dateFilter, { dateFilter = it; pickDay = false }, { pickDay = false })
    val current = edit
    val kind = current?.draft?.kind ?: create
    if (kind != null) {
        RecordEditor(kind, current, dateFilter, onClose = { edit = null; create = null }, onReceipt = onReceipt)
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
private fun RecordEditor(kind: RecordKind, record: ChatRecord?, defaultDate: LocalDate?, onClose: () -> Unit,
                         onReceipt: (ChatRecordReceipt) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember(record) { mutableStateOf(record?.draft?.text.orEmpty()) }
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
    DDialog(dismiss, stringResource(if (record != null) R.string.chat_edit else if (kind == RecordKind.PLAN)
        R.string.chat_add_plan else R.string.chat_add_note), buttons = {
        DButton(stringResource(R.string.cancel), dismiss, variant = BtnVariant.Outline, enabled = !busy)
        DButton(stringResource(R.string.save), {
            val d = recordDate(date.trim())
            val t = recordTime(time.trim())
            if (kind == RecordKind.PLAN && (date.isNotBlank() && d == null || time.isNotBlank() && t == null)) {
                error = true
            } else {
                busy = true
                scope.launch {
                    try {
                        val actualKind = if (kind == RecordKind.PLAN) kind else if (caution) RecordKind.CAUTION else RecordKind.NOTE
                        val saved = ChatRecords.save(context, MainConversation.ID, RecordDraft(actualKind, text.trim(),
                            d.takeIf { actualKind == RecordKind.PLAN }, t.takeIf { actualKind == RecordKind.PLAN },
                            record?.draft?.zone ?: ZoneId.systemDefault(), pinned, done), id = record?.id)
                        onReceipt(if (record == null && !saved.inserted) saved.receipt().copy(label = R.string.chat_duplicate) else saved.receipt())
                        onClose()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { error = true }
                    finally { busy = false }
                }
            }
        }, enabled = !busy && text.isNotBlank())
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            DInput(text, { if (it.length <= 4000) { text = it; error = false } }, singleLine = false, enabled = !busy)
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
            } else Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(caution, { caution = !caution; if (caution) pinned = true }, label = { Text(stringResource(R.string.chat_caution)) }, enabled = !busy)
                FilterChip(pinned, { pinned = !pinned }, label = { Text(stringResource(R.string.chat_pin)) }, enabled = !busy)
            }
            if (record?.original != null) {
                TextButton({ original = !original }) { Text(stringResource(R.string.chat_original)) }
                if (original) Text(record.original, style = DshType.xxs12)
            }
            if (record != null) TextButton({ confirmDelete = true }, enabled = !busy) {
                Text(stringResource(R.string.surface_memory_delete))
            }
            if (error) Text(stringResource(R.string.chat_invalid), color = Dsh.colors.labelSecondary)
        }
    }
    if (pickDay) RecordDatePicker(recordDate(date), { date = it.toString(); pickDay = false }, { pickDay = false })
    if (confirmDelete && record != null) DDialog({ confirmDelete = false }, stringResource(R.string.chat_delete_confirm), buttons = {
        DButton(stringResource(R.string.cancel), { confirmDelete = false }, variant = BtnVariant.Outline, enabled = !busy)
        DButton(stringResource(R.string.surface_memory_delete), {
            busy = true
            scope.launch {
                try {
                    val removed = ChatRecords.remove(context, MainConversation.ID, record.id)
                    onReceipt(ChatRecordReceipt(if (removed) R.string.chat_deleted else R.string.chat_missing))
                    confirmDelete = false
                    onClose()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = true; confirmDelete = false }
                finally { busy = false }
            }
        }, enabled = !busy)
    }) {}
}
