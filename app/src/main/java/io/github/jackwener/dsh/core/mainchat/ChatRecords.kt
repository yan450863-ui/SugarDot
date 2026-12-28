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
    suspend fun undo(context: Context, change: MemoryChange) = inChat(MainConversation.ID) {
        val restored = change.restore(read(context, true)) ?: return@inChat false
        write(context, restored, true)
        notice.compareAndSet(change, null)
        lastChange.compareAndSet(change, null)
        true
    }
    // The previous release had independent read and write permissions. Missing keys
    // on an upgrade meant "off", and read-only must stay read-only.
    private fun preferences(context: Context) = context.getSharedPreferences("dream-memory", 0)

    @Suppress("DEPRECATION")
    fun initializeAccess(context: Context) {
        if (preferences(context).all.isNotEmpty()) return
        val pkg = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        val fresh = pkg != null && pkg.firstInstallTime > 0 && pkg.firstInstallTime == pkg.lastUpdateTime
        initializeAccess(context, fresh)
    }

    internal fun initializeAccess(context: Context, fresh: Boolean) {
        if (preferences(context).all.isNotEmpty()) return
        setAutomatic(context, fresh && !File(context.noBackupFilesDir, "dream-memory").exists())
    }

    fun setAutomatic(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean("recall", enabled).putBoolean("write", enabled).apply()
    }
    fun readable(context: Context) = preferences(context).getBoolean("recall", false)
    fun writable(context: Context) = readable(context) && preferences(context).getBoolean("write", false)

    data class Saved(val record: ChatRecord, val inserted: Boolean, val reminder: ReminderState)

    private fun file(context: Context, memory: Boolean) = File(context.noBackupFilesDir,
        if (memory) "dream-memory/profiles-v2.json" else "main-chat/notes-and-plans.json")

    private fun read(context: Context, memory: Boolean = false): List<ChatRecord> {
        val target = file(context, memory)
        // The original entries file is an immutable pre-migration backup. Never merge it again.
        val legacy = memory && !target.exists()
        val source = when {
            legacy -> File(context.noBackupFilesDir, "dream-memory/entries.json")
            !memory && !target.exists() -> File(context.noBackupFilesDir, "main-chat/records-v1.json")
            else -> target
        }
        val text = try { Files.readAllBytes(source.toPath()).toString(Charsets.UTF_8) }
        catch (_: NoSuchFileException) { return emptyList() }
        val root = JSONObject(text)
        check(root.getInt("version") == if (memory && !legacy) 2 else 1)
        val records = root.getJSONArray("records")
        val result = (0 until records.length()).mapNotNull { i ->
            val item = records.getJSONObject(i)
            val kind = RecordKind.valueOf(item.getString("kind"))
            if ((kind == RecordKind.MEMORY) != memory) return@mapNotNull null
            val date = item.optString("date").takeIf(String::isNotEmpty)?.let { requireNotNull(recordDate(it)) }
            val time = item.optString("time").takeIf(String::isNotEmpty)?.let { requireNotNull(recordTime(it)) }
            val oldLayer = if (memory) MemoryLayer.valueOf(item.getString("layer")) else MemoryLayer.Deep
            val fixed = item.optBoolean("locked") || (memory && item.optBoolean("pinned"))
            val layer = when {
                memory && item.has("projectId") && item.optString("projectId").isBlank() -> MemoryLayer.Archive
                oldLayer == MemoryLayer.Archive -> MemoryLayer.Archive
                oldLayer == MemoryLayer.Temporary && !fixed -> MemoryLayer.Archive
                else -> MemoryLayer.Deep
            }
            ChatRecord(
                item.getString("id"),
                RecordDraft(kind, item.getString("text"), date, time,
                    ZoneId.of(item.getString("zone")), item.getBoolean("pinned"), item.getBoolean("done"),
                    item.optString("category", "偏好"), fixed,
                    layer,
                    if (memory) item.getString("folder") else "通用", item.optBoolean("fromChat"), item.optString("projectId").takeIf(String::isNotBlank),
                    item.optString("notebookSession").takeIf(String::isNotBlank),
                    item.optString("until").takeIf(String::isNotBlank)?.let { requireNotNull(recordDate(it)) }),
                item.getLong("created"), item.getLong("updated"),
                item.optString("original").takeIf(String::isNotEmpty),
                item.optLong("delivered").takeIf { it > 0 },
            )
        }
        if (legacy) {
            check(result.size == records.length() && result.distinctBy { it.id }.size == result.size)
            write(context, result, true)
        }
        return result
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
                .put("until", d.until?.toString()).put("date", d.date?.toString()).put("time", d.time?.toString()).put("zone", d.zone.id)
                .put("notebookSession", d.notebookSession).put("folder", d.folder).put("fromChat", d.fromChat).put("projectId", d.projectId).put("layer", d.layer.name).put("category", d.category).put("locked", d.locked)
                .put("pinned", d.pinned).put("done", d.done).put("created", row.createdAt)
                .put("updated", row.updatedAt).put("original", row.original).put("delivered", row.deliveredAt))
        }
        val bytes = JSONObject().put("version", if (memory) 2 else 1).put("records", array).toString().toByteArray(Charsets.UTF_8)
        val pending = File(parent, target.name + ".pending")
        try {
            FileOutputStream(pending).use { stream -> stream.write(bytes); stream.fd.sync() }
            // A single same-directory rename replaces the old file. If it fails, keep the old records.
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            runCatching { Files.deleteIfExists(pending.toPath()) }
        }
        if (memory) index = null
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
    private fun snapshot(context: Context, projectId: String?): MemoryIndex {
        require(projectId == null || projectId.isNotBlank())
        return index?.takeIf { indexedProject == projectId } ?: MemoryIndex(read(context, true), projectId)
            .also { index = it; indexedProject = projectId }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun prompt(context: Context, text: String, projectId: String? = null) = inChat(MainConversation.ID) {
        if (readable(context)) snapshot(context, projectId).prompt() else emptyList()
    }

    suspend fun searchMemory(context: Context, query: String, projectId: String?, offset: Int = 0) = inChat(MainConversation.ID) {
        require(readable(context))
        snapshot(context, projectId).search(query, offset)
    }

    suspend fun updateFromChat(context: Context, session: String, key: String, value: String,
        category: String, folder: String, projectId: String? = null, expectedUpdatedAt: Long? = null,
        until: String? = null): Unit = inChat(MainConversation.ID) {
        require(writable(context) && (projectId == null || projectId.isNotBlank()))
        require(key.length in 1..32 && key.none { it in "：:=\n\r" } && value.length in 1..500)
        require(category in memoryCategories && validFolder(folder))
        val text = "$key：$value"
        require(memoryStatement(value) && safeMemoryText(text) && safeMemoryText(folder))
        val deadline = until?.let { requireNotNull(recordDate(it)) }
        require(deadline == null || (projectId == null && deadline.year in 1970..9999 && !deadline.isBefore(java.time.LocalDate.now())))
        val draft = RecordDraft(RecordKind.MEMORY, text, category = category, folder = folder,
            fromChat = true, projectId = projectId, until = deadline)
        val rows = read(context, true)
        val scoped = rows.filter { it.draft.projectId == projectId }
        val matches = scoped.filter { it.draft.folder == folder && memoryKey(it.draft.text.substringBefore('：')) == memoryKey(key) }
        require(matches.size <= 1) { "memory_conflict" }
        val old = matches.singleOrNull()
        require(old == null || (old.draft.fromChat && !old.draft.locked && !old.draft.pinned && old.draft.layer != MemoryLayer.Archive))
        if (projectId != null || expectedUpdatedAt != null) require(old?.updatedAt == expectedUpdatedAt) { "memory_conflict" }
        require(scoped.none { it.id != old?.id && it.draft.layer != MemoryLayer.Archive &&
            memoryKey(it.draft.text.substringAfter('：')) == memoryKey(value) }) { "memory_conflict" }
        val now = maxOf(System.currentTimeMillis(), (old?.updatedAt ?: 0L) + 1)
        require(draft.valid(now))
        val rec = ChatRecord(old?.id ?: UUID.randomUUID().toString(), draft, old?.createdAt ?: now, now, null)
        write(context, rows.filterNot { it.id == rec.id } + rec, true)
        notice.value = MemoryChange(session, listOfNotNull(old), listOf(rec), if (old == null) "已记住 · $category" else "已更新 · $category")
            .also { lastChange.value = it }
    }

    suspend fun save(context: Context, sessionId: String, draft: RecordDraft,
                     id: String? = null, original: String? = null, expected: ChatRecord? = null): Saved = inChat(sessionId) {
        val now = System.currentTimeMillis()
        val rows = read(context, draft.kind == RecordKind.MEMORY)
        val old = id?.let { key -> checkNotNull(rows.firstOrNull { it.id == key }) }
        if (expected != null) require(old == expected) { "memory_conflict" }
        if (old?.draft?.locked == true && expected == null) require(draft == old.draft.copy(locked = false))
        if (draft.kind == RecordKind.MEMORY) {
            require(old == null || old.draft.projectId == draft.projectId)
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
            old?.id ?: UUID.randomUUID().toString(), draft, old?.createdAt ?: now, maxOf(now, (old?.updatedAt ?: 0L) + 1),
            old?.original ?: original, old?.deliveredAt?.takeIf { sameReminder },
        )
        val next = rows.filterNot { it.id == record.id } + record
        write(context, next, draft.kind == RecordKind.MEMORY)
        ChatReminder.cancel(context, record.id)
        Saved(record, old == null, ChatReminder.schedule(context, record))
    }

    suspend fun remove(context: Context, sessionId: String, id: String, expected: ChatRecord? = null): Boolean = inChat(sessionId) {
        val notes = read(context)
        val memory = notes.none { it.id == id }
        val rows = if (memory) read(context, true) else notes
        val record = rows.firstOrNull { it.id == id } ?: return@inChat false
        if (record.draft.locked && expected == null || expected != null && record != expected) return@inChat false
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
