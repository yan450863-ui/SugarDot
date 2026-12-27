package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.mainchat.memoryCategories
import io.github.jackwener.dsh.core.mainchat.MemoryLayer
import io.github.jackwener.dsh.core.mainchat.DreamBudget
import io.github.jackwener.dsh.core.mainchat.memorySize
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
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.pressable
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
                              onModel: (() -> Unit)? = null, review: suspend () -> Unit = {},
                              onReceipt: (ChatRecordReceipt) -> Unit) {
    val context = LocalContext.current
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
        catch (_: Exception) { failed = true; rows = emptyList() }
    }
    LaunchedEffect(request, rows, failed) {
        val id = request.id ?: return@LaunchedEffect
        if (focusHandled || failed || rows == null) return@LaunchedEffect
        focusHandled = true
        val selected = rows?.firstOrNull { it.id == id && request.includes(it.draft.notebookSession) }
        if (selected != null) {
            edit = selected
        } else onReceipt(ChatRecordReceipt(R.string.chat_missing))
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (kindFilter == RecordKind.NOTE && request.notebookSession != null) {
                Text(stringResource(R.string.work_note_hint), style = DshType.xxs12, color = Dsh.colors.labelSecondary)
            }
            if (kindFilter == RecordKind.MEMORY) {
                val prefs = remember { context.getSharedPreferences("dream-memory", 0) }
                var recall by remember { mutableStateOf(prefs.getBoolean("recall", false)) }
                var write by remember { mutableStateOf(prefs.getBoolean("write", false)) }
                var model by remember { mutableStateOf(prefs.getBoolean("review", false)) }
                val status by ChatRecords.reviewStatus.collectAsStateWithLifecycle()
                @Composable fun toggle(title: String, value: Boolean, enabled: Boolean = true, action: (Boolean) -> Unit) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f), style = DshType.s14)
                        io.github.jackwener.dsh.core.designsystem.DSwitch(value, action, enabled)
                    }
                }
                toggle("读取分层记忆", recall) { recall = it; prefs.edit().putBoolean("recall", it).apply() }
                toggle("允许对话写入", recall && write, recall) { write = it; prefs.edit().putBoolean("write", it).apply() }
                toggle("模型提取与整理", recall && write && model, recall && write) { model = it; prefs.edit().putBoolean("review", it).apply() }
                Text("普通对话读取全局和当前项目的表层记忆及最多 3 条相关记忆。项目对话写入仅供该项目调用。临时对话除外。", style = DshType.xxs12, color = Dsh.colors.labelSecondary)
                Text("模型整理会将筛选后的用户原话或临时笔记发给记忆管理模型，可能额外计费。", style = DshType.xxs12, color = Dsh.colors.labelSecondary)
                if (onModel != null) Text("记忆管理模型    〉", Modifier.fillMaxWidth()
                    .pressable(onModel, onClickLabel = "记忆管理模型").padding(vertical = 6.dp), style = DshType.s14)
                if (status.isNotBlank()) Text(status, style = DshType.xxs12)
                var settings by remember { mutableStateOf(false) }
                val budget = ChatRecords.budget(context)
                val usage = remember(rows) { rows.orEmpty().memorySize() to rows.orEmpty().memorySize(MemoryLayer.Surface) }
                Column(Modifier.fillMaxWidth().clickable { settings = true }.padding(vertical = 6.dp)) {
                    Text("做梦与容量  ·  ${budget.percent}% 自动整理    〉", style = DshType.s14)
                    Text("总量 ${usage.first}/${budget.total}   表层 ${usage.second}/${budget.surface}  估算 Token", style = DshType.xxs12)
                }
                val latest by ChatRecords.undoable.collectAsStateWithLifecycle()
                val undoScope = rememberCoroutineScope()
                latest?.takeIf { allProjects || it.after.all { row -> row.draft.projectId == null || row.draft.projectId == projectId } }?.let { change ->
                    TextButton({ undoScope.launch {
                        val result = runCatching { ChatRecords.undo(context, change) }.getOrDefault(false)
                        android.widget.Toast.makeText(context, if (result) "已撤销" else "记录已变更或超出容量，无法撤销", android.widget.Toast.LENGTH_SHORT).show()
                    } }) { Text(change.label + " · 撤销上次变更") }
                }
                if (settings) DreamSettings(budget, review) { settings = false }
            }
            DInput(query, { query = it }, placeholder = stringResource(R.string.chat_search))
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
                    (allProjects || d.projectId == null || d.projectId == projectId) &&
                    (d.kind == kindFilter || kindFilter == RecordKind.NOTE && d.kind == RecordKind.CAUTION) &&
                    (dateFilter == null || d.date == dateFilter) && (d.text.contains(query.trim(), ignoreCase = true) ||
                        memory && "${d.category}/${d.folder}".contains(query.trim(), ignoreCase = true))
            }.let { if (plan) it.sortedWith(compareBy<ChatRecord> { row -> row.draft.done }
                .thenBy { row -> row.draft.date ?: LocalDate.MAX }.thenBy { row -> row.draft.time })
                else if (memory) it.sortedWith(compareBy<ChatRecord> { row -> memoryCategories.indexOf(row.draft.category) }
                    .thenBy { row -> row.draft.folder.lowercase() }.thenByDescending { row -> row.updatedAt }) else it } }
            val groups = remember(shown, memory) { shown.groupBy { if (memory) (it.draft.projectId?.let { id -> "项目 ${projectName(id) ?: id.take(8)} · " } ?: "全局 · ") + "${it.draft.category} / ${it.draft.folder}" else "" } }
            var collapsed by remember(query) { mutableStateOf(emptySet<String>()) }
            if (failed) Text(stringResource(R.string.chat_read_error))
            else if (rows != null && shown.isEmpty()) Text(stringResource(R.string.chat_empty))
            LazyColumn(Modifier.weight(1f)) {
                groups.forEach { (path, records) ->
                    if (memory) item(key = "path:$path") {
                        Text((if (path in collapsed) "▸  " else "▾  ") + "$path  ·  ${records.size}", style = DshType.s14,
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
                            val source = if (row.draft.fromChat) "对话" else "手动添加"
                            Text("${row.draft.layer.label} · $source · $date" + if (row.draft.locked) " · 已锁定" else "", style = DshType.xxs12)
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
        RecordEditor(kind, current, dateFilter, projectId, request.notebookSession, onClose = { edit = null; create = null }, onReceipt = onReceipt)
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
                         onReceipt: (ChatRecordReceipt) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember(record) { mutableStateOf(record?.draft?.text.orEmpty()) }
    var category by remember(record) { mutableStateOf(record?.draft?.category ?: "偏好") }
    var folder by remember(record) { mutableStateOf(record?.draft?.folder ?: "通用") }
    var layer by remember(record) { mutableStateOf(record?.draft?.layer ?: MemoryLayer.Deep) }
    var locked by remember(record) { mutableStateOf(record?.draft?.locked == true) }
    var full by remember { mutableStateOf(false) }
    var conflict by remember(record) { mutableStateOf(false) }
    val lockedAtOpen = record?.draft?.locked == true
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
                        val actualKind = if (kind == RecordKind.PLAN || kind == RecordKind.MEMORY) kind else if (caution) RecordKind.CAUTION else RecordKind.NOTE
                        val saved = ChatRecords.save(context, MainConversation.ID, RecordDraft(actualKind, text.trim(),
                            d.takeIf { actualKind == RecordKind.PLAN }, t.takeIf { actualKind == RecordKind.PLAN },
                            record?.draft?.zone ?: ZoneId.systemDefault(), pinned, done, category, locked, layer, folder.trim().ifBlank { "通用" }, record?.draft?.fromChat == true, if (record == null && actualKind == RecordKind.MEMORY) projectId else record?.draft?.projectId,
                            if (record == null) notebookSession else record.draft.notebookSession), id = record?.id)
                        onReceipt(if (record == null && !saved.inserted) saved.receipt().copy(label = R.string.chat_duplicate) else saved.receipt())
                        onClose()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (e: Exception) { full = e.message == "memory_full"; conflict = e.message == "memory_conflict"; error = true }
                    finally { busy = false }
                }
            }
        }, enabled = !busy && text.isNotBlank() && (!lockedAtOpen || !locked))
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            DInput(text, { if (it.length <= 4000) { text = it; error = false } }, singleLine = false, enabled = !busy && !lockedAtOpen)
            if (kind == RecordKind.MEMORY) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    memoryCategories.forEach { name -> FilterChip(category == name, { category = name }, enabled = !lockedAtOpen && !busy, label = { Text(name) }) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MemoryLayer.entries.forEach { l -> FilterChip(layer == l, { layer = l }, enabled = !lockedAtOpen && !busy, label = { Text(l.label) }) }
                }
                DInput(folder, { folder = it.take(32) }, placeholder = "目录，例如 SugarDot", enabled = !busy && !lockedAtOpen)
                FilterChip(locked, { locked = !locked }, enabled = !busy, label = { Text(if (locked) "已锁定" else "锁定记忆") })
                if (lockedAtOpen) Text("先解除锁定并保存，再编辑或删除。", style = DshType.xxs12)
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
            if (record != null && !lockedAtOpen) TextButton({ confirmDelete = true }, enabled = !busy) {
                Text(stringResource(R.string.delete))
            }
            if (error) Text(if (full) "记忆空间不足，请调高容量或整理已有记录。" else if (conflict) "内容重复或同名记忆冲突，请编辑已有记忆。" else stringResource(R.string.chat_invalid), color = Dsh.colors.labelSecondary)
        }
    }
    if (pickDay) RecordDatePicker(recordDate(date), { date = it.toString(); pickDay = false }, { pickDay = false })
    if (confirmDelete && record != null) DDialog({ confirmDelete = false }, stringResource(R.string.chat_delete_confirm), buttons = {
        DButton(stringResource(R.string.cancel), { confirmDelete = false }, variant = BtnVariant.Outline, enabled = !busy)
        DButton(stringResource(R.string.delete), {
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

@StringRes private fun addRecordLabel(kind: RecordKind) = when (kind) {
    RecordKind.MEMORY -> R.string.chat_add_memory
    RecordKind.PLAN -> R.string.chat_add_plan
    else -> R.string.chat_add_note
}

@Composable
private fun DreamSettings(initial: DreamBudget, review: suspend () -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("dream-memory", 0) }
    val scope = rememberCoroutineScope()
    var total by remember { mutableStateOf(initial.total.toString()) }
    var surface by remember { mutableStateOf(initial.surface.toString()) }
    var percent by remember { mutableStateOf(initial.percent.toString()) }
    val writable = prefs.getBoolean("write", false)
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf(prefs.getString("lastDream", "").orEmpty()) }
    val budget = runCatching { DreamBudget(total.toInt(), surface.toInt(), percent.toInt()) }.getOrNull()
    fun applySettings(force: Boolean) {
        if (busy || budget == null) return
        busy = true
        scope.launch {
            try {
                if (force && ChatRecords.reviewEnabled(context)) {
                    review()
                    message = ChatRecords.reviewStatus.value
                    if (message.contains("失败")) return@launch
                }
                if (force) ChatRecords.dream(context, true) else ChatRecords.configure(context, budget, writable)
                message = listOfNotNull(if (force && ChatRecords.reviewEnabled(context)) ChatRecords.reviewStatus.value else null, prefs.getString("lastDream", "")).joinToString(" · ")
                if (!force) close()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "无法完成，请检查容量、锁定记忆及存储空间。" }
            finally { busy = false }
        }
    }
    DDialog({ if (!busy) close() }, "做梦与容量", buttons = {
        DButton("取消", close, variant = BtnVariant.Outline, enabled = !busy)
        DButton("保存", { applySettings(false) }, enabled = budget != null && !busy)
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("记忆总量 · 10,000–200,000 Token", style = DshType.xxs12)
            DInput(total, { total = it.filter(Char::isDigit).take(6) }, enabled = !busy)
            Text("表层容量 · 250–4,000 Token", style = DshType.xxs12)
            DInput(surface, { surface = it.filter(Char::isDigit).take(4) }, enabled = !busy)
            Text("自动做梦阈值 · 60–95%", style = DshType.xxs12)
            DInput(percent, { percent = it.filter(Char::isDigit).take(3) }, enabled = !busy)
            Text(budget?.let { "约 ${it.trigger} Token 触发。表层溢出转深层。临时记忆满 5 条自动整理，达到总量阈值后压缩、归档。锁定条目不变。" } ?: "请填写范围内的数值。", style = DshType.xxs12)
            if (message.isNotBlank()) Text(message, style = DshType.xxs12)
            TextButton({ applySettings(true) }, enabled = !busy && budget == initial) { Text("立即做梦") }
        }
    }
}
