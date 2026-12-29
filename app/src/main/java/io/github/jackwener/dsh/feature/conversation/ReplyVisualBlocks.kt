package io.github.jackwener.dsh.feature.conversation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import io.github.jackwener.dsh.core.session.canvasIdPattern

internal sealed interface ReplyPart {
    data class Photo(val query: String, val caption: String, val pageId: Long? = null, val imageRef:String?=null, val source:String?=null) : ReplyPart
    data class PhotoGallery(val photos: List<Photo>, val carousel: Boolean, val fallback: String) : ReplyPart
    data class Data(val kind: String, val title: String, val unit: String, val rows: List<Datum>, val options: ChartOptions = ChartOptions()) : ReplyPart
    data class Matrix(val title: String, val columns: List<String>, val rows: List<ComparisonRow>) : ReplyPart
    data class Markdown(val text: String) : ReplyPart
    data class Visual(val kind: VisualKind, val items: List<VisualItem>) : ReplyPart
    data class Relationship(val root: String, val targets: List<VisualItem>) : ReplyPart
    data class Cards(val layout: String, val cards: List<DisplayCard>, val fallback: String, val source: String? = null) : ReplyPart
    data class Html(val fragment: String, val fallback: String) : ReplyPart
    data class Drawing(val svg: String, val fallback: String) : ReplyPart
    data class Canvas(val region: String, val fallback: String) : ReplyPart
    data class Graph(val graph: KnowledgeGraph) : ReplyPart
    data class Widget(val widget: ReplyWidget) : ReplyPart
    data class Deferred(val payload: String, val number: Int) : ReplyPart
    data class Unrendered(val raw: String, val description: String?, val error: String) : ReplyPart
    data class Trends(val title: String, val unit: String, val labels: List<String>, val series: List<TrendLine>) : ReplyPart
    data object Loading : ReplyPart
}

private val photoAttributionSuffix = Regex(
    """\s*[（(]\s*来自\s*(?:Wikimedia Commons|360(?: 图片搜索)?)[^）)]*[）)]\s*$""",
    RegexOption.IGNORE_CASE,
)

internal fun cleanPhotoCaption(caption: String): String = photoAttributionSuffix.replace(caption, "").trim()

internal data class ChartOptions(val accent: String? = null, val fullscreen: Boolean = true, val filter: Boolean = false)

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
private const val htmlLanguage = "sugardot-html"
private const val visualLanguage = "sugardot-visual"
private const val maxVisualLength = 8_192
private const val eagerVisuals = 3

// Keep at most the eager blocks of this message while the trailing prose streams.
internal class ClosedVisualCache {
    private data class Entry(val html: Boolean, val raw: String, val part: ReplyPart)
    private val entries = arrayOfNulls<Entry>(6)

    fun parse(index: Int, html: Boolean, raw: String): ReplyPart {
        entries.getOrNull(index)?.let { if (it.html == html && it.raw == raw) return it.part }
        val part = resolveVisual(if (html) htmlPayload(raw) else raw)
        if (index in entries.indices && raw.length <= maxVisualLength) entries[index] = Entry(html, raw, part)
        return part
    }
}

internal fun replyParts(text: String, streaming: Boolean = false, expandedLimit: Int = eagerVisuals,
                        cache: ClosedVisualCache? = null): List<ReplyPart> {
    if (visualLanguage !in text && htmlLanguage !in text) return listOf(ReplyPart.Markdown(text))
    val parts = mutableListOf<ReplyPart>()
    var markdownStart = 0
    var lineStart = 0
    var openFence: String? = null
    var html = false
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
                    html = info.trim() == htmlLanguage
                    if (html || info.trim() == visualLanguage) {
                        visualStart = lineStart
                        payloadStart = nextLine
                    }
                }
            } else if (marker[0] == openFence[0] && marker.length >= openFence.length && info.isBlank()) {
                if (visualStart >= 0) {
                    if (markdownStart < visualStart) parts += ReplyPart.Markdown(text.substring(markdownStart, visualStart))
                    val raw = text.substring(payloadStart, lineStart).trimEnd('\n', '\r')
                    val number = ++visualCount
                    parts += when {
                        number > expandedLimit -> ReplyPart.Deferred(if (html) htmlPayload(raw) else raw, number)
                        cache != null -> cache.parse(number - 1, html, raw)
                        else -> resolveVisual(if (html) htmlPayload(raw) else raw)
                    }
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
            val description = if (html) "样式示例未完整生成" else payload.takeIf { it.length <= maxVisualLength }?.let { parseVisualObject(it).fallback() }
            ReplyPart.Unrendered(if (html) "" else payload, description, "缺少结束围栏")
        }
    }
    return parts
}

internal fun resolveVisual(payload: String): ReplyPart {
    if (payload.length > maxVisualLength) {
        val description = payload.takeIf { it.length <= 65_536 }?.let { parseVisualObject(it).fallback() }
        return ReplyPart.Unrendered(payload, description, "图解超过 $maxVisualLength 个字符")
    }
    return parseVisual(payload)
}

internal fun visualFeedback(text: String): String? {
    if (visualLanguage !in text && htmlLanguage !in text) return null
    return replyParts(text).asSequence().filterNot { it is ReplyPart.Markdown }
        .mapIndexedNotNull { index, source ->
            val part = if (source is ReplyPart.Deferred) resolveVisual(source.payload) else source
            (part as? ReplyPart.Unrendered)?.let { "#${index + 1} ${it.error}" }
        }.take(5).joinToString("\n").ifEmpty { null }
}

private fun JsonObject.relationshipRoot(): String? {
    val legacy = (get("root") as? JsonObject)?.takeIf { it.size == 1 }
    return (string("root") ?: legacy?.string("title"))?.trim()?.takeIf { it.length in 1..80 }
}

internal fun ReplyPart.Deferred.heading(): String? {
    val data = payload.takeIf { it.length <= maxVisualLength }?.let(::parseVisualObject) ?: return null
    val title = data.string("title")?.trim()?.takeIf { it.isNotBlank() }
    val root = if (data.string("type") == "relationship") data.relationshipRoot() else null
    val first = (data["items"] as? JsonArray)?.firstOrNull() as? JsonObject
    return (title ?: root ?: data.fallback() ?: first?.string("title") ?: first?.string("label"))
        ?.trim()?.takeIf { it.isNotBlank() }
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
    val data = parseVisualObject(payload) ?: return ReplyPart.Unrendered(payload, null, "需要一个完整的 JSON 对象")
    val fallback = data.fallback()
    val type = data.string("type").orEmpty()
    fun invalid(reason: String) = when (type) {
        "card", "cards", "html" -> ReplyPart.Unrendered("", fallback ?: "图示暂时无法显示", reason)
        else -> ReplyPart.Unrendered(payload, fallback, reason)
    }
    protocolOptionsError(data)?.let { return invalid(it) }
    val version = data["version"]
    if (version != null && version != JsonPrimitive(1)) return invalid("version 须为数字 1 或省略")
    fun source(item:JsonObject):String? = item.string("source")?.takeIf { it in setOf("360","openverse","inat") }
    fun ref(item:JsonObject):String? = item.string("imageRef")?.takeIf { it.matches(Regex("img_[0-9a-f]{32}")) && "query" !in item && "source" !in item }
    if (type == "card" || type == "cards") return parseDisplayCards(data, fallback)
    if (type == "html") {
        val fragment = data.string("content").orEmpty()
        return if (fallback != null && validFragment(fragment)) ReplyPart.Html(fragment, fallback)
            else invalid("只支持简短的静态 HTML 样式片段")
    }
    if (type == "photo") {
        if ("imageRef" in data) return ReplyPart.Photo("",fallback ?: return invalid("需要文字替代"), imageRef=ref(data) ?: return invalid("图片引用无效"))
        if ("source" in data && source(data)==null) return invalid("图片来源不支持")
        val term = data.string("query")?.trim().orEmpty()
        if (fallback == null || term.length !in 2..56 || !term.matches(Regex("""[\p{L}][\p{L}\p{M} -]*""")))
            return invalid("配图需要简短的公开主题和文字说明")
        return ReplyPart.Photo(term, fallback, (data["pageId"] as? JsonPrimitive)?.content?.toLongOrNull()?.takeIf { it > 0 }, source=source(data))
    }
    if (type == "photo_gallery") {
        val items = data["items"] as? JsonArray ?: return invalid("photo_gallery.items 须为 2–6 张公开配图")
        if (items.size !in 2..6 || fallback == null) return invalid("photo_gallery 需要 2–6 张公开配图和文字说明")
        val photos = items.map { value ->
            val item = value as? JsonObject ?: return invalid("photo_gallery 每项须包含 query 和 caption")
            val query = item.string("query")?.trim().orEmpty()
            val caption = item.string("caption")?.trim().orEmpty()
            if ("imageRef" in item) {
                if (caption.length !in 1..160) return invalid("缺少图片说明")
                return@map ReplyPart.Photo("",caption,imageRef=ref(item) ?: return invalid("图片引用无效"))
            }
            if ("source" in item && source(item)==null) return invalid("图片来源不支持")
            if (query.length !in 2..56 || !query.matches(Regex("""[\p{L}][\p{L}\p{M} -]*""")) || caption.length !in 1..160)
                return invalid("photo_gallery 每项需要简短公开主题和 1–160 字说明")
            ReplyPart.Photo(query, caption, source=source(item))
        }
        val layout = data.string("layout") ?: "grid"
        if (layout !in setOf("grid", "carousel")) return invalid("photo_gallery.layout 须为 grid 或 carousel")
        if (layout == "grid" && photos.size > 3) return invalid("网格配图最多为 3 张，更多图片请使用横向滑动")
        return ReplyPart.PhotoGallery(photos, layout == "carousel", fallback)
    }
    if (type in widgetKinds) return parseWidget(data, type, fallback)?.let { ReplyPart.Widget(it) }
        ?: invalid(when {
            (data.string("title")?.trim()?.length ?: 0) !in 1..72 -> "$type.title 须为 1–72 字的字符串"
            type == "calculator" -> "calculator.fields 与 formula 须使用匹配的数值字段 ID 和合法算式"
            type == "form" -> "form.fields 或 steps 格式有误，每步 1–8 项，字段 ID 不可重复"
            type == "sources" -> "sources.items 须为 1–10 项，每项需要 title 和 HTTPS url"
            type == "audio" -> "audio.path 须为工作区相对路径，不能使用 url"
            else -> "$type.items 需要 label，lat 与 lon 须成对提供且在有效范围内"
        })
    if (type in knowledgeKinds) return parseKnowledge(type, data, fallback)?.let { ReplyPart.Graph(it) }
        ?: invalid("$type.nodes 或 edges 无效，需 1–16 个带标签的节点、唯一 ID 和有效引用" + when (type) {
            "timeline" -> "，每项须有 date"
            "gantt" -> "，每项须有 start 和 end 日期"
            else -> ""
        })
    if (type == "trends") return parseTrends(data) ?: invalid("trends.series 需 2–5 组不同的 label，values 数字个数须与 labels 一致")
    if (type == "matrix") return parseMatrix(data) ?: invalid("matrix.columns 需 2–5 个不同的名称，每行 values 须与列数一致")
    dataLimits[type]?.let { limit ->
        val encoding = data["encoding"] as? JsonObject
        val labelKey = encoding?.string("x") ?: "label"
        val valueKey = encoding?.string("y") ?: if (type == "changes") "after" else "value"
        val interactions = data["interactions"] as? JsonObject
        val options = ChartOptions((data["theme"] as? JsonObject)?.string("accent"),
            interactions?.get("fullscreen")?.toString() != "false", interactions?.get("filter")?.toString() == "true")
        val rows = (data["items"] ?: data["data"]) as? JsonArray ?: return invalid("$type.items 须为数组")
        val title = data.string("title").orEmpty().trim()
        val unit = if (type == "progress") "%" else data.string("unit").orEmpty().trim()
        if (title.length > 100) return invalid("$type.title 最多 100 字")
        if (unit.length > 16) return invalid("$type.unit 最多 16 字")
        val minimum = if (type == "trend") 2 else 1
        if (rows.size !in minimum..limit) return invalid("$type.items 需 $minimum–$limit 项")
        val values = rows.mapIndexed { index, element ->
            val path = "$type.items[$index]"
            val obj = element as? JsonObject ?: return invalid("$path 须为对象")
            val label = obj.string(labelKey)?.trim()?.takeIf { it.length in 1..80 } ?: return invalid("$path.label 须为 1–80 字的字符串")
            val changes = type == "changes"
            val field = valueKey
            val raw = (obj[field] as? JsonPrimitive)?.takeIf { it.validNumber() } ?: return invalid("$path.$field 须为有效数字")
            val value = raw.content.toDouble()
            if (type == "progress" && value !in 0.0..100.0) return invalid("$path.value 须在 0–100 之间")
            if (!changes && type != "metrics" && type != "trend" && value < 0) return invalid("$path.value 不能为负数")
            if (changes || type == "metrics") {
                val previousKey = if (changes) "before" else "previous"
                val previous = (obj[previousKey] as? JsonPrimitive)?.takeIf { it.validNumber() }?.content
                if ((changes || previousKey in obj) && previous == null) return invalid("$path.$previousKey 须为有效数字")
                val rowUnit = obj.string("unit")?.trim()
                val status = obj.string("status")?.trim()
                if ((rowUnit?.length ?: 0) > 16 || (status?.length ?: 0) > 16) return invalid("$path 的 unit 和 status 最多 16 字")
                val history = if (type == "metrics" && "history" in obj) {
                    val points = obj["history"] as? JsonArray ?: return invalid("$path.history 须为数组")
                    if (points.size !in 2..24) return invalid("$path.history 需 2–24 项")
                    val series = points.map { (it as? JsonPrimitive)?.takeIf { point -> point.validNumber() }?.content?.toDouble() ?: return invalid("$path.history 只接受数字") }
                    if (series.last() != value) return invalid("$path.history 最后一项须等于 value")
                    series
                } else emptyList()
                Datum(label, value, raw.content, previous, rowUnit, obj.direction(), status, history)
            } else Datum(label, value, raw.content)
        }
        if (type == "donut" && values.none { it.number > 0 }) return invalid("donut.items 至少一个 value 须大于 0")
        return ReplyPart.Data(type, title, unit, values, options)
    }
    if (data.string("type") == "canvas") {
        val region = data.string("region")?.takeIf(canvasIdPattern::matches)
        return if (version == JsonPrimitive(1) && region != null && fallback != null) ReplyPart.Canvas(region, fallback)
        else invalid("canvas 需要 version 1、有效 region 和非空 fallback")
    }
    if (data.string("type") == "svg") {
        val svg = data.string("svg")?.trim()?.takeIf { it.length in 1..6_000 }
        return if (svg != null && fallback != null) ReplyPart.Drawing(svg, fallback) else invalid("svg 需要 1–6000 字的 svg 和非空 fallback")
    }
    val capacity = when (type) {
        "relationship" -> 1..4
        "comparison" -> 2..5
        "steps" -> 2..6
        else -> return invalid("type 缺失或暂不支持")
    }
    val root = if (type == "relationship") data.relationshipRoot() ?: return invalid("relationship.root 须为 1–80 字的纯字符串标题") else null
    val rows = data["items"] as? JsonArray ?: return invalid("$type.items 须为数组")
    if (rows.size !in capacity) return invalid("$type.items 需 ${capacity.first}–${capacity.last} 项")
    val textLimit = if (root != null) 80 else 240
    val items = rows.mapIndexed { index, element ->
        val path = "$type.items[$index]"
        val row = element as? JsonObject ?: return invalid("$path 须为对象")
        val title = row.string("title")?.trim()?.takeIf { it.length in 1..80 } ?: return invalid("$path.title 须为 1–80 字的字符串")
        val text = if ("text" !in row && type != "comparison") "" else row.string("text")?.trim()
            ?: return invalid("$path.text 须为字符串")
        if (text.length > textLimit || type == "comparison" && text.isBlank()) return invalid("$path.text 须为 1–$textLimit 字")
        VisualItem(title, text)
    }
    if (root != null) return ReplyPart.Relationship(root, items)
    val kind = if (type == "comparison") VisualKind.Comparison else VisualKind.Steps
    return ReplyPart.Visual(kind, items)
}

/** Optional renderer hints shared by future visualization containers.
 * Unknown keys remain forward-compatible, while malformed known options are
 * rejected before a renderer receives them.
 */
private fun protocolOptionsError(data: JsonObject): String? {
    val encodingValue = data["encoding"]
    if (encodingValue != null && encodingValue !is JsonObject) return "visualization.encoding 须为对象"
    (encodingValue as? JsonObject)?.let { encoding ->
        encoding["x"]?.let { if (it !is JsonPrimitive || !it.isString) return "visualization.encoding.x 须为字符串" }
        encoding["y"]?.let { if (it !is JsonPrimitive || !it.isString) return "visualization.encoding.y 须为字符串" }
    }
    data["interactions"]?.let { value ->
        if (value !is JsonObject) return "visualization.interactions 须为对象"
        value.forEach { (key, option) ->
            if (option !is JsonPrimitive || option.isString || option.content !in setOf("true", "false"))
                return "visualization.interactions.$key 须为布尔值"
        }
    }
    data["theme"]?.let { value ->
        if (value !is JsonObject) return "visualization.theme 须为对象"
        value["accent"]?.let { if (it !is JsonPrimitive || !it.isString || it.content.length > 24) return "visualization.theme.accent 无效" }
    }
    return null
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

internal fun replyTextForCopy(text: String): String = replyParts(text).joinToString("") { it.readableText() }

internal fun ReplyPart.readableText(): String {
    return when (val part = this) {
        is ReplyPart.Photo -> "\n${cleanPhotoCaption(part.caption)}\n\n"
        is ReplyPart.PhotoGallery -> part.photos.joinToString("\n", prefix = "\n", postfix = "\n\n") { cleanPhotoCaption(it.caption) }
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
        is ReplyPart.Cards -> "\n${part.fallback}\n\n"
        is ReplyPart.Html -> "\n${part.fallback}\n\n"
        is ReplyPart.Drawing -> "\n${part.fallback}\n\n"
        is ReplyPart.Canvas -> "\n${part.fallback}\n\n"
        ReplyPart.Loading -> ""
    }
}

internal fun groupReplyPhotos(parts: List<ReplyPart>, budget:Int=6): List<ReplyPart> = buildList {
    val group = mutableListOf<ReplyPart.Photo>()
    var remaining = budget
    fun flush() {
        if (group.size == 1) add(group.single())
        else if (group.isNotEmpty()) add(ReplyPart.PhotoGallery(group.toList(), group.size > 3,
            group.joinToString(" · ") { cleanPhotoCaption(it.caption) }))
        group.clear()
    }
    for (part in parts) {
        if (part is ReplyPart.Markdown && part.text.isBlank() && group.isNotEmpty()) continue
        if (part is ReplyPart.Photo && remaining > 0) {
            group.add(part)
            remaining--
            continue
        }
        flush()
        val resolved = if (part is ReplyPart.Deferred && part.payload.contains("photo")) resolveVisual(part.payload) else part
        val count = when (resolved) {
            is ReplyPart.Photo -> 1
            is ReplyPart.PhotoGallery -> resolved.photos.size
            else -> 0
        }
        if (count > remaining) add(ReplyPart.Markdown("\n还有 $count 张未加载 · 本次上限 $budget 张\n" + resolved.readableText()))
        else { remaining -= count; add(part) }
    }
    flush()
}
