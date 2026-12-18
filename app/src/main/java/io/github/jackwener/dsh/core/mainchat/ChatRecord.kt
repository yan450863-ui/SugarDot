package io.github.jackwener.dsh.core.mainchat

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException
import java.time.temporal.TemporalAdjusters
import java.time.DayOfWeek

internal enum class RecordKind { NOTE, CAUTION, PLAN, MEMORY }

internal data class RecordDraft(
    val kind: RecordKind,
    val text: String,
    val date: LocalDate? = null,
    val time: LocalTime? = null,
    val zone: ZoneId = ZoneId.systemDefault(),
    val pinned: Boolean = kind == RecordKind.CAUTION,
    val done: Boolean = false,
    val category: String = "偏好",
    val locked: Boolean = false,
    val layer: MemoryLayer = MemoryLayer.Deep,
    val folder: String = "通用",
    val fromChat: Boolean = false,
) {
    fun reminderAt(): Long? {
        if (kind != RecordKind.PLAN || date == null || time == null || done) return null
        val local = date.atTime(time)
        val offset = zone.rules.getValidOffsets(local).firstOrNull() ?: return null
        return local.toInstant(offset).toEpochMilli()
    }

    fun valid(now: Long, allowPast: Boolean = false): Boolean =
        text.isNotBlank() && text.length <= 4000 && !containsSecret(text) &&
            if (kind != RecordKind.PLAN) date == null && time == null && !done
            else time == null || (date != null && (done || reminderAt()?.let { allowPast || it > now } == true))
}

internal data class ChatRecord(
    val id: String,
    val draft: RecordDraft,
    val createdAt: Long,
    val updatedAt: Long,
    val original: String?,
    val deliveredAt: Long? = null,
)

private val secret = Regex(
    """(?:\bBearer\s+\S+|\bsk-[\w-]{12,}|\bAKIA[A-Z\d]{16}|-----BEGIN [A-Z ]*PRIVATE KEY-----|(?:api[_ -]?key|password|authorization|cookie|access[_ -]?token|密码|口令|令牌|密钥)\s*(?:[:=：]|是)\s*\S+|https?://[^/\s]+:[^/\s]+@|[?&](?:token|key|signature|secret|password)=\S+)""",
    RegexOption.IGNORE_CASE,
)
internal fun containsSecret(text: String) = secret.containsMatchIn(text)

internal sealed interface RecordCommand {
    data class Save(val draft: RecordDraft, val original: String) : RecordCommand
    data class Find(val kind: RecordKind?, val query: String) : RecordCommand
    data object NeedTime : RecordCommand
    data object Invalid : RecordCommand
}

private val saveNote = Regex("""^(?:请)?(?:帮我)?(?:记个|记一条|记下|保存|新建)?(笔记|注意事项)\s*[:：，, ]\s*(.*)$""", RegexOption.DOT_MATCHES_ALL)
private val savePlan = Regex("""^(?:请)?(?:帮我)?(?:加个|记个|安排|添加|新建|保存)?(?:计划|待办)\s*[:：，, ]\s*(.*)$""", RegexOption.DOT_MATCHES_ALL)
private val find = Regex("""^(?:请)?(?:帮我)?(?:查看|查找|搜索|打开|看看)(?:我的)?(记录|笔记|注意事项|计划|待办|日历)\s*(?:[:：]\s*(.*))?[？?]?$""")
private val day = """(?:\d{4}-\d{2}-\d{2}|今天|明天|后天|(?:下)?周[一二三四五六日天])"""
private val timed = Regex("""^($day)\s*(上午|下午|晚上|早上|中午)?\s*(\d{1,2})(?:[:：](\d{2})|点(?:(\d{1,2})分?)?)\s*(?:提醒(?:我)?|通知我)\s*[:：，, ]*\s*(.*)$""")
private val deadline = Regex("""^($day)(?:之前|前)\s*[:：，, ]*\s*(.+)$""")
private val requestedTime = Regex("""^(?:提醒我|通知我)\s*($day)\s*(上午|下午|晚上|早上|中午)?\s*(\d{1,2}(?:[:：]\d{2}|点(?:\d{1,2}分?)?))\s*[:：，, ]*\s*(.+)$""")
private val dated = Regex("""^($day)(?:之前|前)?\s*[:：，, ]*\s*(.*)$""")
private val reminderRequest = Regex("""^(?:$day|(?:稍后|等下|今晚|明早|明晚)|提醒我|通知我).{0,55}(?:提醒我|通知我)|^(?:提醒我|通知我)""")

internal fun recordDate(raw: String): LocalDate? = try { LocalDate.parse(raw) } catch (_: DateTimeParseException) { null }
internal fun recordTime(raw: String): LocalTime? = try { LocalTime.parse(raw) } catch (_: DateTimeParseException) { null }

private fun resolveDay(value: String, today: LocalDate): LocalDate? = when (value) {
    "今天" -> today
    "明天" -> today.plusDays(1)
    "后天" -> today.plusDays(2)
    else -> if ("周" in value) {
        val dayOfWeek = DayOfWeek.of("一二三四五六日".indexOf(value.last().let { if (it == '天') '日' else it }) + 1)
        if (value.startsWith("下")) today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(1).plusDays(dayOfWeek.value - 1L)
        else today.with(TemporalAdjusters.nextOrSame(dayOfWeek))
    } else recordDate(value)
}

/** Runs only on the Android composer's actual user text, never on model or tool output. */
internal fun parseRecordCommand(text: String, now: ZonedDateTime): RecordCommand? {
    val line = text.trim()
    fun result(draft: RecordDraft) =
        if (draft.valid(now.toInstant().toEpochMilli()) && !containsSecret(line)) RecordCommand.Save(draft, line)
        else RecordCommand.Invalid

    find.matchEntire(line)?.let { m ->
        val kind = when (m.groupValues[1]) {
            "笔记" -> RecordKind.NOTE
            "注意事项" -> RecordKind.CAUTION
            "计划", "待办", "日历" -> RecordKind.PLAN
            else -> null
        }
        return RecordCommand.Find(kind, m.groupValues[2].trim().trimEnd('？', '?'))
    }
    saveNote.matchEntire(line)?.let { m ->
        return result(RecordDraft(if (m.groupValues[1] == "笔记") RecordKind.NOTE else RecordKind.CAUTION, m.groupValues[2].trim()))
    }
    val plan = savePlan.matchEntire(line)?.groupValues?.get(1)
    val body = plan ?: line.removePrefix("请").removePrefix("帮我").trim()
    val timeCommand = requestedTime.matchEntire(body)?.let {
        it.groupValues[1] + " " + it.groupValues[2] + it.groupValues[3] + " 提醒我 " + it.groupValues[4]
    } ?: body
    timed.matchEntire(timeCommand)?.let { m ->
        val date = resolveDay(m.groupValues[1], now.toLocalDate()) ?: return RecordCommand.Invalid
        val part = m.groupValues[2]
        val rawHour = m.groupValues[3].toInt()
        val minute = (m.groups[4]?.value ?: m.groups[5]?.value)?.toInt() ?: 0
        if (part.isNotEmpty() && rawHour !in 1..12 || rawHour !in 0..23 || minute !in 0..59) return RecordCommand.Invalid
        val hour = when (part) {
            "下午", "晚上", "中午" -> if (rawHour < 12) rawHour + 12 else rawHour
            "上午", "早上" -> if (rawHour == 12) 0 else rawHour
            else -> rawHour
        }
        return result(RecordDraft(RecordKind.PLAN, m.groupValues[6].trim(), date, LocalTime.of(hour, minute), now.zone))
    }
    if (reminderRequest.containsMatchIn(body)) return RecordCommand.NeedTime
    if (plan == null) deadline.matchEntire(body)?.let { m ->
        val date = resolveDay(m.groupValues[1], now.toLocalDate()) ?: return RecordCommand.Invalid
        return result(RecordDraft(RecordKind.PLAN, m.groupValues[2].trim(), date))
    }
    if (plan != null) {
        dated.matchEntire(body)?.let { m ->
            val date = resolveDay(m.groupValues[1], now.toLocalDate()) ?: return RecordCommand.Invalid
            return result(RecordDraft(RecordKind.PLAN, m.groupValues[2].trim(), date))
        }
        return result(RecordDraft(RecordKind.PLAN, body.trim()))
    }
    return null
}

internal val memoryCategories = listOf("个人信息", "偏好", "项目", "任务", "决策", "经验")
internal fun memoryKey(text: String) = text.lowercase().replace(Regex("\\s+"), "").trimEnd('。', '.')
internal fun memoryConflict(a: RecordDraft, b: RecordDraft): Boolean {
    if (a.kind != RecordKind.MEMORY || b.kind != a.kind || a.category != b.category || a.folder != b.folder || a.layer != b.layer) return false
    fun key(s: String) = memoryKey(s).split('：', ':', '=', limit = 2).takeIf { it.size == 2 }?.firstOrNull()?.takeIf { it.isNotBlank() }
    return key(a.text) != null && key(a.text) == key(b.text) && memoryKey(a.text) != memoryKey(b.text)
}
internal fun recallMemory(records: List<ChatRecord>, query: String): List<String> {
    val words = memoryKey(query.take(1600)).windowed(2).toSet()
    return records.asSequence().filter { it.draft.kind == RecordKind.MEMORY && !containsSecret(it.draft.text) }
        .map { it to memoryKey(it.draft.text.take(256)).windowed(2).distinct().count(words::contains) }
        .filter { it.second > 0 }.sortedWith(compareByDescending<Pair<ChatRecord,Int>> { it.second }.thenByDescending { it.first.updatedAt })
        .distinctBy { memoryKey(it.first.draft.text) }.take(3).map { (r, _) -> "${r.draft.category} · ${r.draft.text.take(240)}" }.toList()
}
