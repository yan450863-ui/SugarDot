package io.github.jackwener.dsh.core.mainchat

// Surface and Temporary are legacy wire values only. Deep denotes a normal profile entry.
internal enum class MemoryLayer { Surface, Temporary, Deep, Archive }

internal fun ChatRecord.memoryExpired(now: Long = System.currentTimeMillis()): Boolean {
    if (draft.projectId != null || draft.locked || draft.pinned) return false
    draft.until?.let { return now >= it.plusDays(1).atStartOfDay(draft.zone).toInstant().toEpochMilli() }
    val days = when (draft.category) {
        "任务", "近期关注" -> 30L
        "偏好", "兴趣" -> 90L
        else -> return false
    }
    return now - updatedAt >= days * 86_400_000L
}

internal fun validFolder(name: String) = name.length in 1..32 && !containsSecret(name) &&
    name.none { it.isISOControl() || it in "/\\" }

private const val PROFILE_LIMIT = 1000
private const val PROJECT_NOTICE = "项目记忆（全局记忆独立，默认不读写）"

// Keep a single scoped snapshot, not a secondary keyword index. Expiry is checked on read.
internal class MemoryIndex(rows: List<ChatRecord>, private val projectId: String? = null) {
    private val entries = rows.filter {
        val d = it.draft
        d.kind == RecordKind.MEMORY && d.projectId == projectId && d.layer != MemoryLayer.Archive &&
            d.category in memoryCategories && validFolder(d.folder) && !containsSecret(d.text)
    }.sortedWith(compareByDescending<ChatRecord> { it.draft.locked || it.draft.pinned }
        .thenByDescending { it.draft.category == "决策" || it.draft.category == "个人信息" }
        .thenByDescending { it.updatedAt })

    fun prompt(now: Long = System.currentTimeMillis()): List<String> {
        val body = StringBuilder(if (projectId == null) "" else PROJECT_NOTICE)
        var left = PROFILE_LIMIT - body.length
        val seen = mutableSetOf<String>()
        for (row in entries) {
            if (left <= 0) break
            if (row.memoryExpired(now)) continue
            val d = row.draft
            val line = if (d.folder == "通用") d.text else "[${d.folder}] ${d.text}"
            val cost = line.codePointCount(0, line.length) + if (body.isEmpty()) 0 else 1
            if (cost > left || !seen.add(memoryKey(line))) continue
            if (body.isNotEmpty()) body.append('\n')
            body.append(line)
            left -= cost
        }
        return if (body.isEmpty()) emptyList() else listOf(body.toString())
    }

    fun search(query: String, offset: Int, now: Long = System.currentTimeMillis()): List<String> {
        require(offset >= 0 && query.length <= 128)
        val q = memoryKey(query)
        return entries.asSequence().filter {
            q in memoryKey(it.draft.text) || q in memoryKey(it.draft.folder) || q in it.draft.category
        }.drop(offset).take(5).map {
            val status = if (it.memoryExpired(now)) "历史·已过期" else "有效"
            "$status ${it.draft.category}/${it.draft.folder} updatedAt=${it.updatedAt} ${it.draft.text}"
        }.toList()
    }
}
