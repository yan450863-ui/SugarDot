package io.github.jackwener.dsh.feature.conversation

import kotlinx.serialization.json.*
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.Turn
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class DisplayCard(
    val kind: String, val title: String, val subtitle: String?, val description: String?, val badge: String?,
    val icon: String?, val color: String, val value: String?, val unit: String?, val progress: Float?,
    val history: List<Float>, val items: List<Pair<String, String>>, val preview: Boolean,
)

private val groupFields = setOf("version", "type", "layout", "fallback", "cards", "preview")
private val cardFields = setOf("version", "type", "layout", "fallback", "variant", "title", "subtitle", "description",
    "badge", "icon", "color", "value", "unit", "progress", "history", "items", "preview")
private val cardKinds = setOf("metric", "progress", "status", "info", "parameters", "trend", "list", "notice")
private val layouts = setOf("single", "compact", "stack", "grid", "carousel")

private fun JsonObject.previewFlag(): Boolean? = when (this["preview"]) {
    null, JsonPrimitive(false) -> false
    JsonPrimitive(true) -> true
    else -> null
}

internal fun parseDisplayCards(data: JsonObject, fallback: String?): ReplyPart {
    // Only known field names and bounded indices are safe to include in feedback.
    fun reject(field: String, reason: String) = ReplyPart.Unrendered("", fallback ?: "卡片暂时无法显示", "${field}：$reason")
    if (fallback == null) return reject("fallback", "须为 1–320 字的备用文字")
    if ("source" in data) {
        val source = (data["source"] as? JsonPrimitive)?.content
        if (data.keys.any { it !in setOf("type", "source", "version", "fallback") } || data["type"] != JsonPrimitive("card"))
            return reject("source", "只能用于单张来源卡片，不能混用自填数据")
        if (source != "device_status.battery" && source != "turn.usage") return reject("source", "来源不支持")
        return ReplyPart.Cards("single", emptyList(), fallback, source)
    }
    val multi = data["type"] == JsonPrimitive("cards")
    if (multi && data.keys.any { it !in groupFields }) return reject("cards", "组合包含不支持的字段")
    val preview = data.previewFlag() ?: return reject("preview", "须为布尔值")
    val rows = if (multi) data["cards"] as? JsonArray ?: return reject("cards", "须为数组") else JsonArray(listOf(data))
    val layout = if ("layout" in data) (data["layout"] as? JsonPrimitive)?.content else if (multi) "stack" else "single"
    if (layout == null || layout !in layouts) return reject("layout", "布局不支持")
    if (rows.size !in 1..8) return reject("cards", "须有 1–8 张卡片")
    if (layout == "single" && rows.size != 1) return reject("layout", "single 只能放一张卡片")
    val cards = rows.mapIndexed { index, row ->
        val path = if (multi) "cards[$index]" else "card"
        val obj = row as? JsonObject ?: return reject(path, "须为对象")
        if ("source" in obj) return reject("$path.source", "来源只能用于单卡")
        if (obj.keys.any { it !in cardFields }) return reject(path, "包含不支持的字段")
        val local = obj.previewFlag() ?: return reject("$path.preview", "须为布尔值")
        fun text(k: String, max: Int) = (obj[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.length in 1..max }
        val kind = text("variant", 16)
        if (kind == null || kind !in cardKinds) return reject("$path.variant", "缺少有效卡片类型")
        val title = text("title", 80) ?: return reject("$path.title", "须为 1–80 字的标题")
        val value = (obj["value"] as? JsonPrimitive)?.takeIf { it.isString || it.doubleOrNull?.isFinite() == true }
            ?.content?.trim()?.takeIf { it.length in 1..48 }
        if ((kind == "metric" || "value" in obj) && value == null) return reject("$path.value", "须为数字或 1–48 字的文字")
        fun number(v: JsonElement?) = (v as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it in -1e15..1e15 }
        val progress = number(obj["progress"])?.takeIf { it in 0.0..100.0 }?.toFloat()
        if ((kind == "progress" || "progress" in obj) && progress == null) return reject("$path.progress", "须为 0–100 的数值")
        val history = if (kind == "trend" || "history" in obj) {
            val points = (obj["history"] as? JsonArray)?.takeIf { it.size in 2..24 }
                ?: return reject("$path.history", "须有 2–24 个数值")
            points.mapIndexed { i, point -> number(point)?.toFloat() ?: return reject("$path.history[$i]", "须为有效数值") }
        } else emptyList()
        val items = if (kind == "list" || kind == "parameters" || "items" in obj) {
            val list = (obj["items"] as? JsonArray)?.takeIf { it.size in 1..8 }
                ?: return reject("$path.items", "须有 1–8 项")
            list.mapIndexed { i, item ->
                val field = "$path.items[$i]"
                val pair = item as? JsonObject ?: return reject(field, "须为对象")
                if (pair.keys.any { it != "label" && it != "value" }) return reject(field, "包含不支持的字段")
                val label = (pair["label"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.length in 1..60 }
                    ?: return reject("$field.label", "须为 1–60 字的文字")
                val detail = (pair["value"] as? JsonPrimitive)?.takeIf { it.isString || number(it) != null }?.content?.trim()?.takeIf { it.length in 1..120 }
                    ?: return reject("$field.value", "须为数字或 1–120 字的文字")
                label to detail
            }
        } else emptyList()
        DisplayCard(kind, title, text("subtitle", 100), text("description", 260), text("badge", 24),
            text("icon", 12), text("color", 12) ?: "blue", value, text("unit", 16), progress, history, items,
            kind == "notice" || preview || local)
    }
    return ReplyPart.Cards(layout, cards, fallback)
}

// Only a style fragment, never a browsing context. CSP and the isolated static WebView are additional barriers.
private val visualTags = setOf("div","span","p","br","b","strong","em","i","small","section","header","footer","h1","h2","h3","h4","hr","ul","ol","li","table","thead","tbody","tr","td","th","style","svg","path","rect","circle","line","polyline","polygon","ellipse","g","text","defs","lineargradient","stop")
private val fragmentTag = Regex("""</?([a-zA-Z][a-zA-Z0-9]*)(?:\s+[^<>]*)?/?>""")
private val forbiddenMarkup = Regex("""(?i)\bon[a-z]+\s*=|\b(?:src|href|contenteditable|tabindex|autofocus)\s*=|@import|url\s*\(|javascript:|data:|position\s*:\s*fixed|\\""")
internal fun validFragment(raw: String): Boolean {
    if (raw.length !in 1..6000 || forbiddenMarkup.containsMatchIn(raw)) return false
    val tags = fragmentTag.findAll(raw).take(201).toList()
    return tags.size in 1..200 && tags.size == raw.count { it == '<' } && tags.all { it.groupValues[1].lowercase() in visualTags }
}
internal fun htmlPayload(raw: String): String {
    val snippet = if (raw.length <= 6000) raw else "样式片段过长"
    val caption = snippet.replace(Regex("(?is)<style[^>]*>.*?</style>"), "").replace(Regex("<[^>]*>"), " ")
        .replace(Regex("\\s+"), " ").trim().take(300).dropLastWhile { it.isHighSurrogate() }.ifBlank { "样式示例" }
    return buildJsonObject {
        put("type", "html"); put("content", if (raw.length > 6000) "" else raw); put("fallback", caption)
    }.toString()
}

// Bind only to this reply's own turn, without starting any tools.
internal fun ReplyPart.Cards.boundTo(turn: Turn?, key: String?): ReplyPart.Cards? {
    if (source == null) return this
    if (turn == null || key == null) return null
    fun timestamp(t: Long?) = t?.takeIf { it > 0 }?.let {
        DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(it))
    } ?: "时间未记录"
    val tile = when (source) {
        "device_status.battery" -> {
            val at = turn.blocks.indexOfFirst { it.key == key }
            if (at < 0) return null
            val call = turn.blocks.subList(0, at).filterIsInstance<Block.Tool>().lastOrNull { it.name == "device_status" } ?: return null
            if (call.state != ToolState.Done) return null
            val match = Regex("""(?m)^battery: (\d{1,3})%(, charging)?\r?$""").find(call.result ?: return null) ?: return null
            val pct = match.groupValues[1].toInt().takeIf { it in 0..100 } ?: return null
            DisplayCard("progress", "设备电量", "设备快照 · ${timestamp(call.endTime)}", null,
                if (match.groupValues[2].isNotEmpty()) "已接电源" else null, null, if (pct <= 20) "orange" else "green",
                null, null, pct.toFloat(), emptyList(), emptyList(), false)
        }
        "turn.usage" -> {
            val u = turn.usage
            if (u.isEmpty || turn.endTime == null) return null
            DisplayCard("parameters", "本轮已报告用量", "会话快照 · ${timestamp(turn.endTime)}", null, null, null, "purple",
                u.total.toString(), "Token", null, emptyList(), listOf("输入" to u.input.toString(), "输出" to u.output.toString()), false)
        }
        else -> return null
    }
    return copy(cards = listOf(tile), fallback = listOfNotNull(tile.title, tile.value, tile.unit, tile.progress?.let { "${it.toInt()}%" }, tile.subtitle).joinToString(" "))
}
