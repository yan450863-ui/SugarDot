package io.github.jackwener.dsh.core.mainchat

internal enum class MemoryLayer(val label: String) { Surface("表层"), Temporary("临时"), Deep("深层"), Archive("归档") }

internal data class DreamBudget(val total: Int = 50_000, val surface: Int = 1_000, val percent: Int = 80) {
    init { require(total in 10_000..200_000 && surface in 250..4000 && percent in 60..95) }
    val trigger get() = total * percent / 100
}

// Estimate only. Include a small allowance for the label and record boundary.
internal fun memoryCost(text: String): Int = 8 + (text.sumOf { if (it.code < 128) 1L else 3L } + 2).toInt() / 3
internal fun List<ChatRecord>.memorySize(layer: MemoryLayer? = null) = sumOf {
    if (it.draft.kind == RecordKind.MEMORY && it.draft.layer != MemoryLayer.Archive && (layer == null || layer == it.draft.layer)) memoryCost(it.draft.text) else 0
}

internal data class DreamResult(val rows: List<ChatRecord>, val before: Int, val after: Int, val compressed: Int)

internal fun balanceMemory(input: List<ChatRecord>, budget: DreamBudget, force: Boolean = false): DreamResult {
    val before = input.memorySize()
    var surface = input.memorySize(MemoryLayer.Surface)
    var used = before
    val consolidate = force || input.count { !it.draft.locked && it.draft.layer == MemoryLayer.Temporary } >= 5
    val changes = mutableMapOf<String, ChatRecord>()
    val editable = input.filter { it.draft.kind == RecordKind.MEMORY && !it.draft.locked }.sortedBy { it.updatedAt }
    // Move overflow out of the default prompt without discarding its text.
    for (r in editable) {
        if (surface <= budget.surface) break
        if (r.draft.layer != MemoryLayer.Surface) continue
        changes[r.id] = r.copy(draft = r.draft.copy(layer = MemoryLayer.Deep))
        surface -= memoryCost(r.draft.text)
    }
    var count = 0
    if (consolidate || used >= budget.trigger) {
        // Process scratch notes first. Long deep entries keep their topic and latest details.
        for (layer in listOf(MemoryLayer.Temporary, MemoryLayer.Deep)) {
            for (r in editable) {
                if (used <= budget.trigger * 3 / 4 && !(consolidate && layer == MemoryLayer.Temporary)) break
                if (r.draft.layer != layer || r.id in changes) continue
                val text = r.draft.text
                val limit = if (layer == MemoryLayer.Temporary) 96 else 210
                val clauses = text.split(Regex("(?<=[。！？；])|\\n+")).map(String::trim).filter(String::isNotEmpty).distinct()
                val summary = clauses.joinToString(" ").ifBlank { text }
                val compact = if (summary.length <= limit) summary else {
                    val start = summary.take(limit / 2).dropLastWhile { it.isHighSurrogate() }
                    val end = summary.takeLast(limit / 2 - 1).dropWhile { it.isLowSurrogate() }
                    "$start…$end"
                }
                val result = if (before < budget.trigger) text else if (memoryCost(compact) < memoryCost(text)) compact else text
                if (result == text && layer == MemoryLayer.Deep) continue
                changes[r.id] = r.copy(draft = r.draft.copy(text = result, layer = MemoryLayer.Deep),
                    original = r.original ?: text.takeIf { result != text })
                used += memoryCost(result) - memoryCost(text)
                count++
            }
        }
    }
    if (used >= budget.trigger) {
        for (r in editable) {
            if (used <= budget.trigger * 3 / 4) break
            val current = changes[r.id] ?: r
            if (current.draft.layer != MemoryLayer.Deep) continue
            changes[r.id] = current.copy(draft = current.draft.copy(layer = MemoryLayer.Archive))
            used -= memoryCost(current.draft.text)
        }
    }
    return DreamResult(input.map { changes[it.id] ?: it }, before, used, count)
}

internal fun validFolder(name: String) = name.length in 1..32 && !containsSecret(name) &&
    name.none { it.isISOControl() || it in "/\\" }

// Each posting points to a record in this snapshot, never to the disk file or a model.
internal class MemoryIndex(rows: List<ChatRecord>) {
    private val active = rows.filter { it.draft.kind == RecordKind.MEMORY &&
        it.draft.layer != MemoryLayer.Archive &&
        !containsSecret(it.draft.text) && validFolder(it.draft.folder) }.sortedByDescending { it.updatedAt }
    private val surface = active.filter { it.draft.layer == MemoryLayer.Surface }
        .sortedWith(compareByDescending<ChatRecord> { it.draft.locked }.thenBy { it.draft.fromChat })
    private val postings = HashMap<String, MutableList<Int>>()
    private val paths = HashMap<Pair<String, String>, MutableList<Int>>()
    init {
        active.forEachIndexed { i, r ->
            val d = r.draft
            if (d.layer != MemoryLayer.Surface) {
                if (d.layer == MemoryLayer.Deep) paths.getOrPut(d.category to d.folder) { mutableListOf() }.add(i)
                memoryTerms(d.text.take(256)).forEach { word ->
                    postings.getOrPut(word) { mutableListOf() }.add(i)
                }
            }
        }
    }

    fun prompt(query: String, budget: DreamBudget, now: Long = System.currentTimeMillis()): List<String> {
        var left = budget.surface
        val lines = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        for (r in surface) {
            val cost = memoryCost(r.draft.text)
            if (cost > left || !seen.add(memoryKey(r.draft.text))) continue
            left -= cost
            lines += r.draft.text
        }
        val q = memoryKey(query.take(1600))
        val scores = HashMap<Int, Int>()
        memoryTerms(q).forEach { word -> postings[word]?.forEach { i -> scores[i] = (scores[i] ?: 0) + 1 } }
        for ((path, indices) in paths) {
            val (category, folder) = path
            val folderHit = folder != "通用" && memoryKey(folder).let { it.isNotEmpty() && it in q }
            val categoryHit = category in q
            if (folderHit || categoryHit) for (i in indices) {
                if (folderHit || i in scores) scores[i] = (scores[i] ?: 0) + (if (folderHit) 8 else 1)
            }
        }
        // Age is evaluated on each request, even when the index is cached.
        val ranked = scores.mapNotNull { (i, hits) ->
            val row = active[i]
            val draft = row.draft
            val days = if (row.updatedAt in 1L..now) (now - row.updatedAt) / 86_400_000L else 0L
            val transient = draft.fromChat && !draft.locked && draft.layer == MemoryLayer.Temporary
            val exact = q.length >= 2 && (q in memoryKey(draft.text) || memoryKey(draft.text) in q)
            if (transient && days >= 30 && hits == 1 && !exact) return@mapNotNull null
            val confidence = when {
                draft.locked -> 3
                !draft.fromChat -> 2
                transient && days >= 30 -> -3
                transient && days >= 7 -> -1
                days <= 7 -> 1
                else -> 0
            }
            i to (hits * 4 + confidence)
        }
        val deep = ranked.sortedWith(compareByDescending<Pair<Int, Int>> { it.second }.thenBy { it.first }).map { it.first }
            .asSequence().map { active[it].draft }.filter { seen.add(memoryKey(it.text)) }.take(3)
            .map { (if (it.layer == MemoryLayer.Temporary) "临时 · " else "") + "${it.category}/${it.folder} · ${it.text.take(210)}" }.toList()
        return (if (lines.isEmpty()) emptyList() else listOf("表层\n" + lines.joinToString("\n"))) + deep
    }
}
