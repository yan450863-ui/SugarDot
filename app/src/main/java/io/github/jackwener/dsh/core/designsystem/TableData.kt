package io.github.jackwener.dsh.core.designsystem

import java.math.BigDecimal

private val numberWithUnit = Regex("""([￥¥$€£]?)[ ]*([+−-]?(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?)\s*([%‰°℃A-Za-z\u4e00-\u9fff/]*)""")
private val emptyValues = setOf("", "—", "-", "–", "N/A")
private val magnitude = mapOf("KB" to 3, "MB" to 6, "GB" to 9, "TB" to 12)
private val markdownLink = Regex("""\[([^\]]+)]\([^)]*\)""")

internal fun cellText(raw: String): String = markdownLink.replace(raw.trim(), "$1")
    .removeSurrounding("**").removeSurrounding("`").replace("\\|", "|")

private fun cellNumber(value: String): Pair<String, BigDecimal>? {
    if (value.length > 80) return null
    val (prefix, raw, unit) = numberWithUnit.matchEntire(value)?.destructured ?: return null
    val n = raw.replace(",", "").replace('−', '-').toBigDecimalOrNull() ?: return null
    val power = magnitude[unit]
    return if (power != null) prefix + "B" to n.movePointRight(power) else prefix + unit to n
}

/** Indices always point into the source table. Looking up a row never relies on its visual position. */
internal class TableData(val headings: List<String>, val rows: List<List<String>>) {
    private val numbers = headings.indices.map { col ->
        val values = rows.map { row -> cellNumber(row[col]) }
        if (values.mapNotNull { it?.first }.distinct().size == 1 &&
            rows.indices.all { values[it] != null || rows[it][col] in emptyValues }) values.map { it?.second } else null
    }

    fun numeric(col: Int) = numbers[col] != null

    fun results(query: String, field: Int, sort: Int, descending: Boolean): List<Int> {
        val term = query.trim()
        val matches = rows.indices.filter { index ->
            term.isEmpty() || if (field in headings.indices) rows[index][field].contains(term, true)
                else rows[index].any { it.contains(term, true) }
        }
        if (sort !in headings.indices) return matches
        val values = numbers[sort]
        return matches.sortedWith { i, j ->
            val a = rows[i][sort]
            val b = rows[j][sort]
            val blank = (a in emptyValues).compareTo(b in emptyValues)
            if (blank != 0) blank else {
                val order = if (values != null) compareValues(values[i], values[j]) else a.compareTo(b, ignoreCase = true)
                if (descending) -order else order
            }
        }
    }

    fun tsv(indices: List<Int>): String = (sequenceOf(headings) + indices.asSequence().map(rows::get))
        .joinToString("\n") { it.joinToString("\t") }
}
