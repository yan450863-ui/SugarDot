package io.github.jackwener.dsh.feature.conversation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import io.github.jackwener.dsh.core.session.canvasIdPattern

internal sealed interface ReplyPart {
    data class Data(val kind: String, val title: String, val unit: String, val rows: List<Datum>) : ReplyPart
    data class Matrix(val title: String, val columns: List<String>, val rows: List<ComparisonRow>) : ReplyPart
    data class Markdown(val text: String) : ReplyPart
    data class Visual(val kind: VisualKind, val items: List<VisualItem>) : ReplyPart
    data class Relationship(val root: String, val targets: List<VisualItem>) : ReplyPart
    data class Drawing(val svg: String, val fallback: String) : ReplyPart
    data class Canvas(val region: String, val fallback: String) : ReplyPart
    data class Graph(val graph: KnowledgeGraph) : ReplyPart
    data class Widget(val widget: ReplyWidget) : ReplyPart
    data class Deferred(val payload: String, val number: Int) : ReplyPart
    data class Unrendered(val raw: String, val description: String?) : ReplyPart
    data class Trends(val title: String, val unit: String, val labels: List<String>, val series: List<TrendLine>) : ReplyPart
    data object Loading : ReplyPart
}

internal data class TrendLine(val label: String, val values: List<String>)

internal data class Datum(
    val label: String, val number: Double, val display: String,
    val previous: String? = null, val unit: String? = null, val direction: String? = null,
    val status: String? = null, val history: List<Double> = emptyList(),
)

internal data class ComparisonRow(val label: String, val values: List<String>, val direction: String?, val numeric: Boolean = direction != null) {
    val different = if (numeric) values.map { it.toBigDecimal().stripTrailingZeros() }.distinct().size > 1
        else values.distinct().size > 1
    val best: Set<Int> = if (!different || direction == null) emptySet() else {
        val numbers = values.map { it.toBigDecimal() }
        val target = if (direction == "lower") numbers.min() else numbers.max()
        numbers.indices.filter { numbers[it].compareTo(target) == 0 }.toSet()
    }
}

// Keep exponent expansion bounded for decimal calculations and clipboard output.
private fun JsonPrimitive.validNumber(): Boolean {
    if (isString || content.length > 18) return false
    val n = content.toBigDecimalOrNull() ?: return false
    return n.scale() in -15..30 && n.abs() <= 1_000_000_000_000_000L.toBigDecimal()
}

private fun JsonObject.direction() = string("better")?.takeIf { it == "higher" || it == "lower" }

private fun parseMatrix(data: JsonObject): ReplyPart.Matrix? {
    val title = data.string("title").orEmpty().trim()
    val columns = data["columns"] as? JsonArray ?: return null
    val items = data["items"] as? JsonArray ?: return null
    if (columns.size !in 2..5 || items.size !in 1..12 || title.length > 100) return null
    val names = columns.map { col ->
        (col as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.length in 1..40 } ?: return null
    }
    if (names.distinct().size != names.size) return null
    val rows = items.map { item ->
        val row = item as? JsonObject ?: return null
        val label = row.string("label")?.trim()?.takeIf { it.length in 1..60 } ?: return null
        val values = row["values"] as? JsonArray ?: return null
        if (values.size != names.size) return null
        val cells = values.map { cell ->
            val value = cell as? JsonPrimitive ?: return null
            if (!value.isString && !value.validNumber()) return null
            value.content.trim().takeIf { it.length in 1..120 } ?: return null
        }
        // A missing value or a textual feature cannot win a numeric comparison.
        val numeric = values.all { !(it as JsonPrimitive).isString }
        ComparisonRow(label, cells, row.direction()?.takeIf { numeric }, numeric)
    }
    return ReplyPart.Matrix(title, names, rows)
}

private val dataLimits = mapOf("changes" to 8, "trend" to 24, "bars" to 12, "metrics" to 6, "progress" to 8, "donut" to 8, "estimate" to 8)

internal enum class VisualKind { Comparison, Steps }

internal data class VisualItem(val title: String, val text: String)

private val fenceLine = Regex(" {0,3}(`{3,}|~{3,})([^\r\n]*)")
private const val visualLanguage = "sugardot-visual"
private const val maxVisualLength = 8_192
private const val eagerVisuals = 3

internal fun replyParts(text: String, streaming: Boolean = false): List<ReplyPart> {
    if (visualLanguage !in text) return listOf(ReplyPart.Markdown(text))
    val parts = mutableListOf<ReplyPart>()
    var markdownStart = 0
    var lineStart = 0
    var openFence: String? = null
    var visualStart = -1
    var payloadStart = 0
    var visualCount = 0

    while (lineStart < text.length) {
        val lineEnd = text.indexOf('\n', lineStart).let { if (it == -1) text.length else it }
        val nextLine = (lineEnd + 1).coerceAtMost(text.length)
        val fence = fenceLine.matchEntire(text.substring(lineStart, lineEnd).trimEnd('\r'))
        if (fence != null) {
            val (marker, info) = fence.destructured
            if (openFence == null) {
                if (marker[0] != '`' || '`' !in info) {
                    openFence = marker
                    if (info.trim() == visualLanguage) {
                        visualStart = lineStart
                        payloadStart = nextLine
                    }
                }
            } else if (marker[0] == openFence[0] && marker.length >= openFence.length && info.isBlank()) {
                if (visualStart >= 0) {
                    if (markdownStart < visualStart) parts += ReplyPart.Markdown(text.substring(markdownStart, visualStart))
                    val payload = text.substring(payloadStart, lineStart).removeSuffix("\n").removeSuffix("\r")
                    parts += if (++visualCount <= eagerVisuals) resolveVisual(payload) else ReplyPart.Deferred(payload, visualCount)
                    markdownStart = nextLine
                }
                openFence = null
                visualStart = -1
            }
        }
        lineStart = nextLine
    }
    val markdownEnd = if (visualStart >= 0) visualStart else text.length
    if (markdownStart < markdownEnd) parts += ReplyPart.Markdown(text.substring(markdownStart, markdownEnd))
    if (visualStart >= 0) {
        parts += if (streaming) ReplyPart.Loading else {
            val payload = text.substring(payloadStart)
            val description = payload.takeIf { it.length <= maxVisualLength }?.let { parseVisualObject(it).fallback() }
            ReplyPart.Unrendered(payload, description)
        }
    }
    return parts
}

internal fun resolveVisual(payload: String): ReplyPart {
    if (payload.length > maxVisualLength) {
        val description = payload.takeIf { it.length <= 65_536 }?.let { parseVisualObject(it).fallback() }
        return ReplyPart.Unrendered(payload, description)
    }
    return parseVisual(payload)
}

private fun parseTrends(data: JsonObject): ReplyPart.Trends? {
    val title = data.string("title").orEmpty().trim()
    val unit = data.string("unit").orEmpty().trim()
    val keys = data["labels"] as? JsonArray ?: return null
    val groups = data["series"] as? JsonArray ?: return null
    if (keys.size !in 2..24 || groups.size !in 2..5 || title.length > 100 || unit.length > 16) return null
    val labels = keys.map { (it as? JsonPrimitive)?.takeIf { v -> v.isString }?.content?.trim()
        ?.takeIf { s -> s.length in 1..40 } ?: return null }
    val series = groups.map { item ->
        val obj = item as? JsonObject ?: return null
        val name = obj.string("label")?.trim()?.takeIf { it.length in 1..40 } ?: return null
        val values = (obj["values"] as? JsonArray)?.takeIf { it.size == labels.size } ?: return null
        TrendLine(name, values.map { (it as? JsonPrimitive)?.takeIf { n -> n.validNumber() }?.content ?: return null })
    }
    if (series.distinctBy { it.label }.size != series.size) return null
    return ReplyPart.Trends(title, unit, labels, series)
}

private fun parseVisual(payload: String): ReplyPart {
    val data = parseVisualObject(payload) ?: return ReplyPart.Unrendered(payload, null)
    val fallback = data.fallback()
    val version = data["version"]
    if (version != null && version != JsonPrimitive(1)) return ReplyPart.Unrendered(payload, fallback)
    val type = data.string("type").orEmpty()
    if (type in widgetKinds) return parseWidget(data, type, fallback)?.let { ReplyPart.Widget(it) }
        ?: ReplyPart.Unrendered(payload, fallback)
    if (type in knowledgeKinds) return parseKnowledge(type, data, fallback)?.let { ReplyPart.Graph(it) }
        ?: ReplyPart.Unrendered(payload, fallback)
    if (type == "trends") return parseTrends(data) ?: ReplyPart.Unrendered(payload, fallback)
    if (type == "matrix") return parseMatrix(data) ?: ReplyPart.Unrendered(payload, fallback)
    dataLimits[type]?.let { limit ->
        val invalid = ReplyPart.Unrendered(payload, fallback)
        val rows = data["items"] as? JsonArray ?: return invalid
        val title = data.string("title").orEmpty().trim()
        val unit = if (type == "progress") "%" else data.string("unit").orEmpty().trim()
        if (title.length > 100 || unit.length > 16 || rows.size !in 1..limit) return invalid
        val values = rows.map {
            val obj = it as? JsonObject ?: return invalid
            val label = obj.string("label")?.trim()?.takeIf { it.length in 1..80 } ?: return invalid
            val changes = type == "changes"
            val raw = (obj[if (changes) "after" else "value"] as? JsonPrimitive)?.takeIf { it.validNumber() } ?: return invalid
            val value = raw.content.toDouble()
            if (!changes && type != "metrics" && type != "trend" && value < 0 || type == "progress" && value > 100) return invalid
            if (changes || type == "metrics") {
                val previousKey = if (changes) "before" else "previous"
                val previous = (obj[previousKey] as? JsonPrimitive)?.takeIf { it.validNumber() }?.content
                if ((changes || previousKey in obj) && previous == null) return invalid
                val rowUnit = obj.string("unit")?.trim()
                val status = obj.string("status")?.trim()
                if ((rowUnit?.length ?: 0) > 16 || (status?.length ?: 0) > 16) return invalid
                val history = if (type == "metrics" && "history" in obj) {
                    val points = obj["history"] as? JsonArray ?: return invalid
                    if (points.size !in 2..24) return invalid
                    val series = points.map { (it as? JsonPrimitive)?.takeIf { n -> n.validNumber() }?.content?.toDouble() ?: return invalid }
                    if (series.last() != value) return invalid
                    series
                } else emptyList()
                Datum(label, value, raw.content, previous, rowUnit, obj.direction(), status, history)
            } else Datum(label, value, raw.content)
        }
        if (type == "trend" && values.size < 2) return invalid
        if (type == "donut" && values.none { it.number > 0 }) return invalid
        return ReplyPart.Data(type, title, unit, values)
    }
    if (data.string("type") == "canvas") {
        val region = data.string("region")?.takeIf(canvasIdPattern::matches)
        return if (version == JsonPrimitive(1) && region != null && fallback != null) ReplyPart.Canvas(region, fallback)
        else ReplyPart.Unrendered(payload, fallback)
    }
    if (data.string("type") == "relationship") {
        val root = data.string("root")?.trim()?.takeIf { it.length in 1..80 } ?: return ReplyPart.Unrendered(payload, fallback)
        val rows = data["items"] as? JsonArray ?: return ReplyPart.Unrendered(payload, fallback)
        if (rows.size !in 1..4) return ReplyPart.Unrendered(payload, fallback)
        val targets = rows.map { element ->
            val row = element as? JsonObject ?: return ReplyPart.Unrendered(payload, fallback)
            row.visualItem(textRequired = false, textLimit = 80) ?: return ReplyPart.Unrendered(payload, fallback)
        }
        return ReplyPart.Relationship(root, targets)
    }
    if (data.string("type") == "svg") {
        val svg = data.string("svg")?.trim()?.takeIf { it.length in 1..6_000 }
        return if (svg != null && fallback != null) ReplyPart.Drawing(svg, fallback) else ReplyPart.Unrendered(payload, fallback)
    }
    val kind = when (data.string("type")) {
        "comparison" -> VisualKind.Comparison
        "steps" -> VisualKind.Steps
        else -> return ReplyPart.Unrendered(payload, fallback)
    }
    val rows = data["items"] as? JsonArray ?: return ReplyPart.Unrendered(payload, fallback)
    val capacity = if (kind == VisualKind.Steps) 2..6 else 2..5
    if (rows.size !in capacity) return ReplyPart.Unrendered(payload, fallback)
    val items = rows.map { element ->
        val row = element as? JsonObject ?: return ReplyPart.Unrendered(payload, fallback)
        row.visualItem(textRequired = kind == VisualKind.Comparison) ?: return ReplyPart.Unrendered(payload, fallback)
    }
    return ReplyPart.Visual(kind, items)
}

private fun parseVisualObject(payload: String): JsonObject? = try {
    Json.parseToJsonElement(payload) as? JsonObject
} catch (_: IllegalArgumentException) {
    null
} catch (_: StackOverflowError) {
    null
}

private fun JsonObject?.fallback(): String? = this?.string("fallback")?.trim()?.takeIf { it.length in 1..320 }

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.visualItem(textRequired: Boolean, textLimit: Int = 240): VisualItem? {
    val title = string("title")?.trim()?.takeIf { it.length in 1..80 } ?: return null
    val text = if (!textRequired && "text" !in this) "" else string("text")?.trim() ?: return null
    if (text.length > textLimit || textRequired && text.isBlank()) return null
    return VisualItem(title, text)
}

internal fun replyTextForCopy(text: String): String = replyParts(text).joinToString("") { it.readableText() }

internal fun ReplyPart.readableText(): String {
    return when (val part = this) {
        is ReplyPart.Deferred -> resolveVisual(part.payload).readableText()
        is ReplyPart.Graph -> "\n${part.graph.plainText()}\n"
        is ReplyPart.Widget -> "\n${part.widget.plainText()}\n"
        is ReplyPart.Unrendered -> "\n${part.description ?: part.raw}\n\n"
        is ReplyPart.Trends -> buildString {
            appendLine(); appendLine(part.title)
            appendLine((listOf("时间") + part.series.map { it.label + part.unit.takeIf(String::isNotBlank)?.let { unit -> " ($unit)" }.orEmpty() }).joinToString("\t"))
            part.labels.forEachIndexed { i, label -> appendLine((listOf(label) + part.series.map { it.values[i] }).joinToString("\t")) }
        }
        is ReplyPart.Data -> part.rows.joinToString("\n", prefix = "\n${part.title}\n", postfix = "\n\n") {
            val unit = it.unit ?: part.unit
            val previous = it.previous?.let { n -> "${n}$unit → " }.orEmpty()
            val status = it.status?.let { label -> " · $label" }.orEmpty()
            val history = if (it.history.isEmpty()) "" else it.history.joinToString("、", prefix = " · 趋势 ")
            "${it.label}  $previous${it.display}$unit$status$history"
        }
        is ReplyPart.Matrix -> buildString {
            appendLine(); appendLine(part.title)
            appendLine((listOf("指标") + part.columns).joinToString("\t"))
            part.rows.forEach { appendLine((listOf(it.label) + it.values).joinToString("\t")) }
            appendLine()
        }
        is ReplyPart.Markdown -> part.text
        is ReplyPart.Visual -> part.items.mapIndexed { index, item ->
            val prefix = if (part.kind == VisualKind.Steps) "${index + 1}." else "-"
            "$prefix ${item.title}" + item.text.takeIf(String::isNotBlank)?.let { "：$it" }.orEmpty()
        }.joinToString("\n", prefix = "\n", postfix = "\n\n")
        is ReplyPart.Relationship -> part.targets.joinToString("\n", prefix = "\n", postfix = "\n\n") { target ->
            "${part.root} → ${target.title}" + target.text.takeIf(String::isNotBlank)?.let { "（$it）" }.orEmpty()
        }
        is ReplyPart.Drawing -> "\n${part.fallback}\n\n"
        is ReplyPart.Canvas -> "\n${part.fallback}\n\n"
        ReplyPart.Loading -> ""
    }
}
