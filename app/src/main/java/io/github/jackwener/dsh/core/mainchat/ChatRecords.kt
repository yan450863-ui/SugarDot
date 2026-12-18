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

    data class Saved(val record: ChatRecord, val inserted: Boolean, val reminder: ReminderState)

    private fun file(context: Context) = File(context.noBackupFilesDir, "main-chat/records-v1.json")

    private fun read(context: Context): List<ChatRecord> {
        val text = try { Files.readAllBytes(file(context).toPath()).toString(Charsets.UTF_8) }
        catch (_: NoSuchFileException) { return emptyList() }
        val root = JSONObject(text)
        check(root.getInt("version") == 1)
        val records = root.getJSONArray("records")
        return List(records.length()) { i ->
            val item = records.getJSONObject(i)
            val kind = RecordKind.valueOf(item.getString("kind"))
            val date = item.optString("date").takeIf(String::isNotEmpty)?.let { requireNotNull(recordDate(it)) }
            val time = item.optString("time").takeIf(String::isNotEmpty)?.let { requireNotNull(recordTime(it)) }
            ChatRecord(
                item.getString("id"),
                RecordDraft(kind, item.getString("text"), date, time,
                    ZoneId.of(item.getString("zone")), item.getBoolean("pinned"), item.getBoolean("done"),
                    item.optString("category", "偏好"), item.optBoolean("locked")),
                item.getLong("created"), item.getLong("updated"),
                item.optString("original").takeIf(String::isNotEmpty),
                item.optLong("delivered").takeIf { it > 0 },
            )
        }
    }

    private fun write(context: Context, records: List<ChatRecord>) {
        val target = file(context)
        val parent = checkNotNull(target.parentFile)
        Files.createDirectories(parent.toPath())
        val array = JSONArray()
        records.forEach { row ->
            val d = row.draft
            array.put(JSONObject().put("id", row.id).put("kind", d.kind.name).put("text", d.text)
                .put("date", d.date?.toString()).put("time", d.time?.toString()).put("zone", d.zone.id)
                .put("category", d.category).put("locked", d.locked)
                .put("pinned", d.pinned).put("done", d.done).put("created", row.createdAt)
                .put("updated", row.updatedAt).put("original", row.original).put("delivered", row.deliveredAt))
        }
        val bytes = JSONObject().put("version", 1).put("records", array).toString().toByteArray(Charsets.UTF_8)
        val pending = File(parent, "records-v1.pending")
        try {
            FileOutputStream(pending).use { stream -> stream.write(bytes); stream.fd.sync() }
            // A single same-directory rename replaces the old file. If it fails, keep the old records.
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            runCatching { Files.deleteIfExists(pending.toPath()) }
        }
        refresh.value++
    }

    private suspend fun <T> inChat(sessionId: String, block: () -> T): T =
        withContext(Dispatchers.IO) {
            require(MainConversation.isMain(sessionId))
            synchronized(lock) { block() }
        }

    suspend fun list(context: Context, sessionId: String): List<ChatRecord> = inChat(sessionId) {
        read(context).sortedWith(compareByDescending<ChatRecord> { it.draft.pinned }.thenByDescending { it.updatedAt })
    }

    suspend fun save(context: Context, sessionId: String, draft: RecordDraft,
                     id: String? = null, original: String? = null): Saved = inChat(sessionId) {
        val now = System.currentTimeMillis()
        val rows = read(context)
        val old = id?.let { key -> checkNotNull(rows.firstOrNull { it.id == key }) }
        if (old?.draft?.locked == true) require(draft == old.draft.copy(locked = false))
        if (draft.kind == RecordKind.MEMORY && old?.draft?.locked != true) {
            require(draft.category in memoryCategories)
            val others = rows.filter { it.id != id && it.draft.kind == RecordKind.MEMORY }
            val duplicate = others.firstOrNull { memoryKey(it.draft.text) == memoryKey(draft.text) }
            if (duplicate != null && id == null) return@inChat Saved(duplicate, false, ChatReminder.state(context, duplicate))
            require(duplicate == null && others.none { memoryConflict(it.draft, draft) }) { "memory_conflict" }
        }
        val sameReminder = old != null && old.draft.date == draft.date && old.draft.time == draft.time && old.draft.zone == draft.zone
        require(draft.valid(now, allowPast = sameReminder && old.draft.done == draft.done) && (original == null || !containsSecret(original)))
        if (id == null) {
            val matching = rows.firstOrNull { it.draft.kind == draft.kind && it.draft.text == draft.text &&
                it.draft.date == draft.date && it.draft.time == draft.time &&
                (draft.time == null || it.draft.zone == draft.zone) && !it.draft.done }
            if (matching != null) return@inChat Saved(matching, false, ChatReminder.schedule(context, matching))
        }
        val record = ChatRecord(
            old?.id ?: UUID.randomUUID().toString(), draft, old?.createdAt ?: now, now,
            old?.original ?: original, old?.deliveredAt?.takeIf { sameReminder },
        )
        write(context, rows.filterNot { it.id == record.id } + record)
        ChatReminder.cancel(context, record.id)
        Saved(record, old == null, ChatReminder.schedule(context, record))
    }

    suspend fun remove(context: Context, sessionId: String, id: String, expected: ChatRecord? = null): Boolean = inChat(sessionId) {
        val rows = read(context)
        val record = rows.firstOrNull { it.id == id } ?: return@inChat false
        if (record.draft.locked || expected != null && record != expected) return@inChat false
        write(context, rows.filterNot { it.id == id })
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
