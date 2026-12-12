package io.github.jackwener.dsh.feature.conversation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import io.github.jackwener.dsh.core.session.canvasIdPattern

internal sealed interface ReplyPart {
    data class Data(val kind: String, val title: String, val unit: String, val rows: List<Datum>) : ReplyPart
    data class Markdown(val text: String) : ReplyPart
    data class Visual(val kind: VisualKind, val items: List<VisualItem>) : ReplyPart
    data class Relationship(val root: String, val targets: List<VisualItem>) : ReplyPart
    data class Drawing(val svg: String, val fallback: String) : ReplyPart
    data class Canvas(val region: String, val fallback: String) : ReplyPart
    data class Fallback(val text: String?) : ReplyPart
    data object Loading : ReplyPart
}

internal data class Datum(val label: String, val number: Double, val display: String)
private val dataLimits = mapOf("bars" to 12, "metrics" to 6, "progress" to 8, "donut" to 8, "estimate" to 8)

internal enum class VisualKind { Comparison, Steps }

internal data class VisualItem(val title: String, val text: String)

private val fenceLine = Regex(" {0,3}(`{3,}|~{3,})([^\r\n]*)")
private const val visualLanguage = "sugardot-visual"
private const val maxVisualLength = 8_192
private const val maxVisualBlocks = 3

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
                    parts += if (++visualCount <= maxVisualBlocks && lineStart - payloadStart <= maxVisualLength) {
                        parseVisual(text.substring(payloadStart, lineStart))
                    } else ReplyPart.Fallback(null)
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
        parts += if (streaming && visualCount < maxVisualBlocks && text.length - payloadStart <= maxVisualLength) {
            ReplyPart.Loading
        } else if (!streaming && visualCount < maxVisualBlocks && text.length - payloadStart <= maxVisualLength) {
            ReplyPart.Fallback(parseVisualObject(text.substring(payloadStart)).fallback())
        } else ReplyPart.Fallback(null)
    }
    return parts
}

private fun parseVisual(payload: String): ReplyPart {
    val data = parseVisualObject(payload) ?: return ReplyPart.Fallback(null)
    val fallback = data.fallback()
    val version = data["version"]
    if (version != null && version != JsonPrimitive(1)) return ReplyPart.Fallback(fallback)
    val type = data.string("type").orEmpty()
    dataLimits[type]?.let { limit ->
        val invalid = ReplyPart.Fallback(fallback)
        val rows = data["items"] as? JsonArray ?: return invalid
        val title = data.string("title").orEmpty().trim()
        val unit = if (type == "progress") "%" else data.string("unit").orEmpty().trim()
        if (title.length > 100 || unit.length > 16 || rows.size !in 1..limit) return invalid
        val values = rows.map {
            val obj = it as? JsonObject ?: return invalid
            val label = obj.string("label")?.trim()?.takeIf { it.length in 1..80 } ?: return invalid
            val raw = obj["value"] as? JsonPrimitive ?: return invalid
            val value = raw.content.toDoubleOrNull() ?: return invalid
            if (raw.isString || raw.content.length > 18 || !value.isFinite() || kotlin.math.abs(value) > 1e15 ||
                type != "metrics" && value < 0 || type == "progress" && value > 100) return invalid
            Datum(label, value, raw.content)
        }
        if (type == "donut" && values.none { it.number > 0 }) return invalid
        return ReplyPart.Data(type, title, unit, values)
    }
    if (data.string("type") == "canvas") {
        val region = data.string("region")?.takeIf(canvasIdPattern::matches)
        return if (version == JsonPrimitive(1) && region != null && fallback != null) ReplyPart.Canvas(region, fallback)
        else ReplyPart.Fallback(fallback)
    }
    if (data.string("type") == "relationship") {
        val root = data.string("root")?.trim()?.takeIf { it.length in 1..80 } ?: return ReplyPart.Fallback(fallback)
        val rows = data["items"] as? JsonArray ?: return ReplyPart.Fallback(fallback)
        if (rows.size !in 1..4) return ReplyPart.Fallback(fallback)
        val targets = rows.map { element ->
            val row = element as? JsonObject ?: return ReplyPart.Fallback(fallback)
            row.visualItem(textRequired = false, textLimit = 80) ?: return ReplyPart.Fallback(fallback)
        }
        return ReplyPart.Relationship(root, targets)
    }
    if (data.string("type") == "svg") {
        val svg = data.string("svg")?.trim()?.takeIf { it.length in 1..6_000 }
        return if (svg != null && fallback != null) ReplyPart.Drawing(svg, fallback) else ReplyPart.Fallback(fallback)
    }
    val kind = when (data.string("type")) {
        "comparison" -> VisualKind.Comparison
        "steps" -> VisualKind.Steps
        else -> return ReplyPart.Fallback(fallback)
    }
    val rows = data["items"] as? JsonArray ?: return ReplyPart.Fallback(fallback)
    val capacity = if (kind == VisualKind.Steps) 2..6 else 2..5
    if (rows.size !in capacity) return ReplyPart.Fallback(fallback)
    val items = rows.map { element ->
        val row = element as? JsonObject ?: return ReplyPart.Fallback(fallback)
        row.visualItem(textRequired = kind == VisualKind.Comparison) ?: return ReplyPart.Fallback(fallback)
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

internal fun replyTextForCopy(text: String): String = replyParts(text).joinToString("") { part ->
    when (part) {
        is ReplyPart.Data -> part.rows.joinToString("\n", prefix = "\n${part.title}\n", postfix = "\n\n") {
            "${it.label}  ${it.display}${part.unit}"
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
        is ReplyPart.Fallback -> part.text?.let { "\n$it\n\n" }.orEmpty()
        ReplyPart.Loading -> ""
    }
}
