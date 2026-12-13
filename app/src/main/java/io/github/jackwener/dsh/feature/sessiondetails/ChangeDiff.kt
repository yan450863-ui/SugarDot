package io.github.jackwener.dsh.feature.sessiondetails

import io.github.jackwener.dsh.core.workspace.WorkspaceChange
import kotlinx.serialization.json.*

internal data class DiffLine(val old: Int?, val new: Int?, val text: String) {
    val mark: Char get() = when {
        old == null && new == null -> '@'
        old == null -> '+'
        new == null -> '-'
        else -> ' '
    }
}

internal data class DiffDocument(val rows: List<DiffLine>, val raw: String, val note: String? = null,
    val before: String? = null, val after: String? = null) {
    val added = rows.count { it.mark == '+' }
    val removed = rows.count { it.mark == '-' }
}

internal data class DiffFile(val path: String, val scope: String, val patch: String? = null, val deleted: Boolean = false,
    val full: Boolean = false)

private fun splitSource(text: String): List<String> = buildList {
    var start = 0
    while (start < text.length) {
        val end = text.indexOf('\n', start).let { if (it == -1) text.length else it + 1 }
        add(text.substring(start, end))
        start = end
    }
}

/** Keep line endings for equality and copying, including a final line without a newline. */
internal fun taskDiff(change: WorkspaceChange): DiffDocument {
    val before = if (change.kind == "added") "" else change.beforeText
    val after = if (change.kind == "deleted") "" else change.afterText
    if (before == null || after == null) return DiffDocument(emptyList(), "", "未记录完整文本，无法计算差异")
    if (before == after) return DiffDocument(emptyList(), "", "文本内容相同")
    if (before.count { it == '\n' } + after.count { it == '\n' } > 50_000)
        return DiffDocument(emptyList(), "", "行数过多，请分别查看修改前后文本")
    val a = splitSource(before)
    val b = splitSource(after)
    val lines = ArrayList<DiffLine>()
    var x = 0
    var y = 0
    fun equal() { lines += DiffLine(x + 1, y + 1, a[x]); x++; y++ }
    fun removed() { lines += DiffLine(x + 1, null, a[x]); x++ }
    fun added() { lines += DiffLine(null, y + 1, b[y]); y++ }
    while (x < a.size && y < b.size && a[x] == b[y]) equal()
    var endA = a.size
    var endB = b.size
    while (endA > x && endB > y && a[endA - 1] == b[endB - 1]) { endA--; endB-- }
    // Bound the LCS matrix on mobile. For large disjoint edits use unique matching lines as
    // anchors and compute the exact LCS inside each small gap. Never show an estimated count.
    var remaining = 2_000_000
    var coarse = false
    fun gap(ax: Int, by: Int) {
        val startA = x
        val startB = y
        val width = by - y + 1
        val area = (ax - x + 1L) * width
        if (ax > x && by > y && area <= remaining) {
            remaining -= area.toInt()
            val table = IntArray(area.toInt())
            for (i in ax - 1 downTo startA) for (j in by - 1 downTo startB) {
                val k = (i - startA) * width + j - startB
                table[k] = if (a[i] == b[j]) 1 + table[k + width + 1] else maxOf(table[k + width], table[k + 1])
            }
            while (x < ax && y < by) {
                val k = (x - startA) * width + y - startB
                when {
                    a[x] == b[y] -> equal()
                    table[k + width] >= table[k + 1] -> removed()
                    else -> added()
                }
            }
        } else if (x < ax && y < by) coarse = true
        while (x < ax) removed()
        while (y < by) added()
    }
    if ((endA - x + 1L) * (endB - y + 1) > remaining) {
        val indexes = HashMap<String, Int>()
        for (j in y until endB) indexes[b[j]] = if (b[j] in indexes) -1 else j
        for (i in x until endA) {
            val j = indexes[a[i]] ?: continue
            if (j >= y) { gap(i, j); equal() }
        }
    }
    gap(endA, endB)
    while (x < a.size) equal()
    val raw = buildString {
        for (line in lines) if (line.mark != ' ') {
            append(line.mark).append(line.text)
            if (!line.text.endsWith('\n')) append("\n\\ No newline at end of file\n")
        }
    }
    return DiffDocument(lines, raw, if (coarse) "大段改动按整段替换展示" else null)
}

private val patchStart = Regex("(?m)(?=^diff --git )")
private val hunk = Regex("""^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@""")

internal fun gitFiles(result: JsonObject): List<DiffFile> = buildList {
    fun content(name: String) = (result[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
    for ((key, label) in listOf("staged" to "已暂存", "working" to "未暂存")) {
        for (patch in content(key).split(patchStart)) {
            if (patch.isBlank()) continue
            val header = patch.substringBefore("\n@@ ")
            fun path(prefix: String) = header.lineSequence().firstOrNull { it.startsWith(prefix) }
                ?.removePrefix(prefix)?.substringBefore('\t')
            val name = path("+++ b/") ?: path("--- a/") ?: header.lineSequence().first()
                .removePrefix("diff --git a/").substringBefore(" b/")
            add(DiffFile(name, label, patch, header.contains("\ndeleted file mode "), content(key + "Full") == "true"))
        }
    }
    content("untracked").lineSequence().filter(String::isNotEmpty).forEach { add(DiffFile(it, "未跟踪")) }
}

internal fun gitDiffDocument(file: DiffFile): DiffDocument {
    val patch = file.patch ?: return DiffDocument(emptyList(), file.path, "未跟踪文件，可打开查看当前内容")
    if (patch.count { it == '\n' } > 50_000) return DiffDocument(emptyList(), patch, "行数过多，可复制原始差异")
    val lines = mutableListOf<DiffLine>()
    var old = -1
    var new = -1
    val a = StringBuilder()
    val b = StringBuilder()
    var previous = ' '
    for (line in patch.splitToSequence('\n')) {
        val range = hunk.find(line)
        if (range != null) {
            old = range.groupValues[1].toIntOrNull() ?: -1
            new = range.groupValues[2].toIntOrNull() ?: -1
            lines += DiffLine(null, null, line)
        } else if (old >= 0 && new >= 0 && line.isNotEmpty()) {
            val value = line.drop(1)
            when (line.first()) {
                ' ' -> { lines += DiffLine(old++, new++, value); a.appendLine(value); b.appendLine(value) }
                '+' -> { lines += DiffLine(null, new++, value); b.appendLine(value) }
                '-' -> { lines += DiffLine(old++, null, value); a.appendLine(value) }
                '\\' -> {
                    if (previous != '+' && a.endsWith('\n')) a.setLength(a.length - 1)
                    if (previous != '-' && b.endsWith('\n')) b.setLength(b.length - 1)
                    lines += DiffLine(null, null, "末尾无换行")
                }
            }
            previous = line.first()
        }
    }
    val complete = file.full && lines.isNotEmpty()
    return DiffDocument(lines, patch, when {
        lines.isEmpty() -> "仅有文件属性或二进制改动"
        !complete -> "仅显示 Git 回传的差异片段"
        else -> null
    }, if (complete && !patch.substringBefore("\n@@").contains("\nnew file mode ")) a.toString() else null,
        if (complete && !file.deleted) b.toString() else null)
}

internal fun condensedLines(lines: List<DiffLine>): List<DiffLine> = buildList {
    var index = 0
    while (index < lines.size) {
        if (lines[index].mark != ' ') { add(lines[index++]); continue }
        val start = index
        while (index < lines.size && lines[index].mark == ' ') index++
        val left = if (start == 0) 0 else 3
        val right = if (index == lines.size) 0 else 3
        val hidden = index - start - left - right
        if (hidden < 2) addAll(lines.subList(start, index)) else {
            addAll(lines.subList(start, start + left))
            add(DiffLine(null, null, "展开 $hidden 行未修改内容"))
            addAll(lines.subList(index - right, index))
        }
    }
}
