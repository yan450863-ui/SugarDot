package io.github.jackwener.dsh.core.mainchat

import android.content.Context
import io.github.jackwener.dsh.core.session.MainConversation
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object ChatRecords {
    private val lock = Any()
    private val refresh = MutableStateFlow(0L)
    val changes = refresh.asStateFlow()

    val notice = MutableStateFlow<MemoryChange?>(null)
    private val lastChange = MutableStateFlow<MemoryChange?>(null)
    val undoable = lastChange.asStateFlow()
    val reviewStatus = MutableStateFlow("")
    private fun recordChange(session: String, rows: List<ChatRecord>, result: DreamResult, title: String) {
        val old = rows.associateBy { it.id }
        val changed = result.rows.filter { it != old[it.id] }
        if (changed.isEmpty()) return
        val label = if (result.compressed > 0) "$title · 整理 ${result.compressed} 条" else title
        notice.value = MemoryChange(session, changed.mapNotNull { old[it.id] }, changed, label).also { lastChange.value = it }
    }
    suspend fun undo(context: Context, change: MemoryChange) = inChat(MainConversation.ID) {
        val restored = change.restore(read(context, true)) ?: return@inChat false
        val budget = budget(context)
        if (restored.memorySize() > budget.total || restored.memorySize(MemoryLayer.Surface) > budget.surface) return@inChat false
        write(context, restored, true)
        notice.compareAndSet(change, null)
        lastChange.compareAndSet(change, null)
        true
    }
    fun writable(context: Context) = context.getSharedPreferences("dream-memory", 0).let {
        it.getBoolean("recall", false) && it.getBoolean("write", false)
    }
    fun reviewEnabled(context: Context) = writable(context) && context.getSharedPreferences("dream-memory", 0).getBoolean("review", false)

    suspend fun capture(context: Context, session: String, facts: List<MemoryFact>, model: Boolean = false, projectId: String? = null) = inChat(MainConversation.ID) {
        if (!writable(context) || (model && !reviewEnabled(context))) return@inChat 0
        val rows = read(context, true)
        val next = rows.toMutableList()
        val now = System.currentTimeMillis()
        var updates = 0
        for (fact in facts) {
            if (!memoryStatement(fact.text) || fact.category !in memoryCategories || fact.text.length !in 3..240) continue
            val key = memoryKey(fact.text)
            val scoped = next.filter { it.draft.projectId == projectId && it.draft.layer != MemoryLayer.Archive }
            if (fact.category == "偏好") {
                val previous = scoped.filter { it.draft.category == "偏好" && preferenceReversal(it.draft.text, fact.text) }
                if (previous.isNotEmpty()) {
                    val row = previous.singleOrNull() ?: continue
                    if (model || row.draft.locked || !row.draft.fromChat || row.draft.folder != "通用") continue
                    next[next.indexOf(row)] = row.copy(draft = row.draft.copy(text = fact.text), updatedAt = now)
                    updates++
                    continue
                }
            }
            if (scoped.any { val value = memoryKey(it.draft.text.substringAfter('：'))
                    value == key || (minOf(key.length, value.length) >= 6 && (key in value || value in key)) }) continue
            val draft = RecordDraft(RecordKind.MEMORY, fact.text, category = fact.category, layer = fact.layer, fromChat = true, projectId = projectId)
            if (!draft.valid(now) || next.any { memoryConflict(it.draft, draft) }) continue
            next += ChatRecord(UUID.randomUUID().toString(), draft, now, now, null)
        }
        if (updates > 0 || next.size > rows.size) {
            val result = storeMemory(context, next, rows)
            recordChange(session, rows, result, if (updates > 0) "已更新偏好" else if (next.size == rows.size + 1) "已记住 · ${next.last().draft.category}" else "已记住 ${next.size - rows.size} 条")
        }
        next.size - rows.size + updates
    }

    suspend fun pendingDream(context: Context, projectId: String? = null) = inChat(MainConversation.ID) {
        read(context, true).filter { it.draft.projectId == projectId && !it.draft.locked && it.draft.fromChat && it.draft.layer == MemoryLayer.Temporary &&
            it.draft.text.length <= 500 && memoryStatement(it.draft.text) }.take(8)
    }
    suspend fun applyDream(context: Context, session: String, source: List<ChatRecord>, quotes: Map<Int, String>) = inChat(MainConversation.ID) {
        if (!reviewEnabled(context)) return@inChat 0
        val rows = read(context, true)
        // Compare against earlier changes in this same batch as well as existing deep memories.
        val next = rows.toMutableList()
        for ((index, row) in rows.withIndex()) {
            val sourceIndex = source.indexOf(row)
            if (sourceIndex < 0 || row.draft.locked || !row.draft.fromChat || row.draft.layer != MemoryLayer.Temporary) continue
            val quote = quotes[sourceIndex] ?: continue
            if (!row.draft.text.contains(quote) || !memoryStatement(quote)) continue
            val draft = row.draft.copy(text = quote, layer = MemoryLayer.Deep)
            val duplicate = next.any { it.draft.projectId == draft.projectId && it.draft.layer == MemoryLayer.Deep &&
                it.draft.folder == draft.folder && it.draft.category == draft.category && memoryKey(it.draft.text) == memoryKey(quote) }
            if (next.any { memoryConflict(it.draft, draft) }) continue
            next[index] = row.copy(draft = if (duplicate) row.draft.copy(layer = MemoryLayer.Archive) else draft,
                original = row.original ?: row.draft.text.takeIf { !duplicate && it != quote })
        }
        val count = next.zip(rows).count { (a,b) -> a != b }
        if (count > 0) recordChange(session, rows, storeMemory(context, next, rows), "已整理 $count 条记忆")
        count
    }

    data class Saved(val record: ChatRecord, val inserted: Boolean, val reminder: ReminderState)

    private fun file(context: Context, memory: Boolean) = File(context.noBackupFilesDir,
        if (memory) "dream-memory/entries.json" else "main-chat/notes-and-plans.json")

    private fun read(context: Context, memory: Boolean = false): List<ChatRecord> {
        val target = file(context, memory)
        // The previous shared file stays untouched. Only notes and plans use it on first open.
        val source = if (!memory && !target.exists()) File(context.noBackupFilesDir, "main-chat/records-v1.json") else target
        val text = try { Files.readAllBytes(source.toPath()).toString(Charsets.UTF_8) }
        catch (_: NoSuchFileException) { return emptyList() }
        val root = JSONObject(text)
        check(root.getInt("version") == 1)
        val records = root.getJSONArray("records")
        return (0 until records.length()).mapNotNull { i ->
            val item = records.getJSONObject(i)
            val kind = RecordKind.valueOf(item.getString("kind"))
            if ((kind == RecordKind.MEMORY) != memory) return@mapNotNull null
            val date = item.optString("date").takeIf(String::isNotEmpty)?.let { requireNotNull(recordDate(it)) }
            val time = item.optString("time").takeIf(String::isNotEmpty)?.let { requireNotNull(recordTime(it)) }
            ChatRecord(
                item.getString("id"),
                RecordDraft(kind, item.getString("text"), date, time,
                    ZoneId.of(item.getString("zone")), item.getBoolean("pinned"), item.getBoolean("done"),
                    item.optString("category", "偏好"), item.optBoolean("locked"),
                    if (memory) MemoryLayer.valueOf(item.getString("layer")) else MemoryLayer.Deep,
                    if (memory) item.getString("folder") else "通用", item.optBoolean("fromChat"), item.optString("projectId").takeIf(String::isNotBlank),
                    item.optString("notebookSession").takeIf(String::isNotBlank)),
                item.getLong("created"), item.getLong("updated"),
                item.optString("original").takeIf(String::isNotEmpty),
                item.optLong("delivered").takeIf { it > 0 },
            )
        }
    }

    private fun write(context: Context, records: List<ChatRecord>, memory: Boolean = false) {
        check(records.all { (it.draft.kind == RecordKind.MEMORY) == memory })
        val target = file(context, memory)
        val parent = checkNotNull(target.parentFile)
        Files.createDirectories(parent.toPath())
        val array = JSONArray()
        records.forEach { row ->
            val d = row.draft
            array.put(JSONObject().put("id", row.id).put("kind", d.kind.name).put("text", d.text)
                .put("date", d.date?.toString()).put("time", d.time?.toString()).put("zone", d.zone.id)
                .put("notebookSession", d.notebookSession).put("folder", d.folder).put("fromChat", d.fromChat).put("projectId", d.projectId).put("layer", d.layer.name).put("category", d.category).put("locked", d.locked)
                .put("pinned", d.pinned).put("done", d.done).put("created", row.createdAt)
                .put("updated", row.updatedAt).put("original", row.original).put("delivered", row.deliveredAt))
        }
        val bytes = JSONObject().put("version", 1).put("records", array).toString().toByteArray(Charsets.UTF_8)
        val pending = File(parent, target.name + ".pending")
        try {
            FileOutputStream(pending).use { stream -> stream.write(bytes); stream.fd.sync() }
            // A single same-directory rename replaces the old file. If it fails, keep the old records.
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            runCatching { Files.deleteIfExists(pending.toPath()) }
        }
        index = null
        refresh.value++
    }

    private suspend fun <T> inChat(sessionId: String, block: () -> T): T =
        withContext(Dispatchers.IO) {
            require(MainConversation.isMain(sessionId))
            synchronized(lock) { block() }
        }

    suspend fun list(context: Context, sessionId: String): List<ChatRecord> = inChat(sessionId) {
        (read(context) + read(context, true)).sortedWith(compareByDescending<ChatRecord> { it.draft.pinned }.thenByDescending { it.updatedAt })
    }

    suspend fun notebookPage(context: Context, session: String, offset: Int) = inChat(MainConversation.ID) {
        require(session.isNotBlank() && offset >= 0)
        read(context).notebookEntries(session).drop(offset).take(6)
    }

    private var index: MemoryIndex? = null
    private var indexedProject: String? = null
    suspend fun prompt(context: Context, text: String, projectId: String? = null) = inChat(MainConversation.ID) {
        val snapshot = index?.takeIf { indexedProject == projectId } ?: MemoryIndex(read(context, true).filter {
            it.draft.projectId == null || it.draft.projectId == projectId
        }).also { index = it; indexedProject = projectId }
        snapshot.prompt(text, budget(context))
    }

    fun budget(context: Context): DreamBudget {
        val prefs = context.getSharedPreferences("dream-memory", 0)
        val defaults = DreamBudget()
        return DreamBudget(prefs.getInt("total", defaults.total), prefs.getInt("surface", defaults.surface), prefs.getInt("threshold", defaults.percent))
    }

    private fun storeMemory(context: Context, rows: List<ChatRecord>, previous: List<ChatRecord>, force: Boolean = false, budget: DreamBudget = budget(context)): DreamResult {
        val result = balanceMemory(rows, budget, force)
        require(result.after <= maxOf(budget.total, previous.memorySize()) &&
            result.rows.memorySize(MemoryLayer.Surface) <= maxOf(budget.surface, previous.memorySize(MemoryLayer.Surface))) { "memory_full" }
        write(context, result.rows, true)
        if (force || result.compressed > 0 || result.before >= budget.trigger) {
            context.getSharedPreferences("dream-memory", 0).edit().putString("lastDream",
                "上次整理  ${result.before} → ${result.after} · 处理记忆 ${result.compressed} 条").apply()
        }
        return result
    }

    suspend fun configure(context: Context, budget: DreamBudget, writable: Boolean) = inChat(MainConversation.ID) {
        val rows = read(context, true)
        val locked = rows.filter { it.draft.locked }
        require(locked.memorySize() <= budget.total && locked.memorySize(MemoryLayer.Surface) <= budget.surface)
        storeMemory(context, rows, emptyList(), budget = budget)
        context.getSharedPreferences("dream-memory", 0).edit().putInt("total", budget.total)
            .putInt("surface", budget.surface).putInt("threshold", budget.percent).putBoolean("write", writable).apply()
    }

    suspend fun dream(context: Context, force: Boolean) = inChat(MainConversation.ID) {
        val rows = read(context, true)
        storeMemory(context, rows, rows, force).also { recordChange(MainConversation.ID, rows, it, "做梦完成") }
    }

    suspend fun updateFromChat(context: Context, session: String, key: String, value: String, layer: MemoryLayer, category: String, folder: String, projectId: String? = null): MemoryLayer = inChat(MainConversation.ID) {
        val prefs = context.getSharedPreferences("dream-memory", 0)
        require(prefs.getBoolean("recall", false) && prefs.getBoolean("write", false))
        require(layer == MemoryLayer.Surface || layer == MemoryLayer.Temporary)
        require(key.length in 1..32 && key.none { it in "：:=\n\r" } && value.length in 1..500)
        require(category in memoryCategories && validFolder(folder))
        val text = "$key：$value"
        require(memoryStatement(value) && safeMemoryText(text) && safeMemoryText(folder))
        val draft = RecordDraft(RecordKind.MEMORY, text, category = category, layer = layer, folder = folder, fromChat = true, projectId = projectId)
        val now = System.currentTimeMillis()
        require(draft.valid(now))
        val rows = read(context, true)
        val old = rows.firstOrNull { it.draft.projectId == projectId && it.draft.kind == RecordKind.MEMORY && it.draft.layer == layer && it.draft.category == category && it.draft.folder == folder &&
            memoryKey(it.draft.text.substringBefore('：')) == memoryKey(key) }
        require(old == null || (old.draft.fromChat && !old.draft.locked))
        if (old?.draft == draft) return@inChat layer
        val rec = ChatRecord(old?.id ?: UUID.randomUUID().toString(), draft, old?.createdAt ?: now, now, null)
        val result = storeMemory(context, rows.filterNot { it.id == rec.id } + rec, rows)
        recordChange(session, rows, result, if (old == null) "已记住 · $category" else "已更新 · $category")
        result.rows.first { it.id == rec.id }.draft.layer
    }

    suspend fun save(context: Context, sessionId: String, draft: RecordDraft,
                     id: String? = null, original: String? = null): Saved = inChat(sessionId) {
        val now = System.currentTimeMillis()
        val rows = read(context, draft.kind == RecordKind.MEMORY)
        val old = id?.let { key -> checkNotNull(rows.firstOrNull { it.id == key }) }
        if (old?.draft?.locked == true) require(draft == old.draft.copy(locked = false))
        if (draft.kind == RecordKind.MEMORY && old?.draft?.locked != true) {
            require(draft.category in memoryCategories && validFolder(draft.folder))
            val others = rows.filter { it.draft.projectId == draft.projectId && it.id != id && it.draft.kind == RecordKind.MEMORY }
            val duplicate = others.firstOrNull { it.draft.folder == draft.folder && it.draft.category == draft.category && it.draft.layer == draft.layer && memoryKey(it.draft.text) == memoryKey(draft.text) }
            if (duplicate != null && id == null) return@inChat Saved(duplicate, false, ChatReminder.state(context, duplicate))
            require(duplicate == null && others.none { memoryConflict(it.draft, draft) }) { "memory_conflict" }
        }
        val sameReminder = old != null && old.draft.date == draft.date && old.draft.time == draft.time && old.draft.zone == draft.zone
        require(draft.valid(now, allowPast = sameReminder && old.draft.done == draft.done) && (original == null || !containsSecret(original)))
        if (id == null) {
            val matching = rows.firstOrNull { it.draft.kind == draft.kind && it.draft.text == draft.text && it.draft.notebookSession == draft.notebookSession &&
                (draft.kind != RecordKind.MEMORY || it.draft == draft) &&
                it.draft.date == draft.date && it.draft.time == draft.time &&
                (draft.time == null || it.draft.zone == draft.zone) && !it.draft.done }
            if (matching != null) return@inChat Saved(matching, false, ChatReminder.schedule(context, matching))
        }
        val record = ChatRecord(
            old?.id ?: UUID.randomUUID().toString(), draft, old?.createdAt ?: now, now,
            old?.original ?: original, old?.deliveredAt?.takeIf { sameReminder },
        )
        val next = rows.filterNot { it.id == record.id } + record
        if (draft.kind == RecordKind.MEMORY) storeMemory(context, next, rows) else write(context, next)
        ChatReminder.cancel(context, record.id)
        Saved(record, old == null, ChatReminder.schedule(context, record))
    }

    suspend fun remove(context: Context, sessionId: String, id: String, expected: ChatRecord? = null): Boolean = inChat(sessionId) {
        val notes = read(context)
        val memory = notes.none { it.id == id }
        val rows = if (memory) read(context, true) else notes
        val record = rows.firstOrNull { it.id == id } ?: return@inChat false
        if (record.draft.locked || expected != null && record != expected) return@inChat false
        write(context, rows.filterNot { it.id == id }, memory)
        ChatReminder.cancel(context, id)
        true
    }

    // Receiver is not exported. It accepts only the record identity, never payload content.
    suspend fun alarm(context: Context, id: String?, expectedTime: Long?,
                      now: Long = System.currentTimeMillis()) = inChat(MainConversation.ID) {
        val rows = read(context)
        val delivered = mutableSetOf<String>()
        for (record in rows) {
            if (id != null && id != record.id) continue
            val at = record.draft.reminderAt() ?: continue
            if (record.deliveredAt != null || (id != null && at != expectedTime)) continue
            if (at > now) ChatReminder.schedule(context, record)
            else if (now - at <= 24 * 60 * 60 * 1000L && ChatReminder.deliver(context, record.id)) delivered.add(record.id)
        }
        if (delivered.isNotEmpty()) write(context, rows.map {
            if (it.id in delivered) it.copy(deliveredAt = now) else it
        })
    }
}
