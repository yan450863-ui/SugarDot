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

internal fun parseDisplayCards(data: JsonObject, fallback: String?): ReplyPart.Cards? {
    if (fallback == null) return null
    if ("source" in data) {
        if (data.keys.any { it !in setOf("type", "source", "version", "fallback") } || data["type"] != JsonPrimitive("card")) return null
        val source = (data["source"] as? JsonPrimitive)?.content ?: return null
        if (source !in setOf("device_status.battery", "turn.usage")) return null
        return ReplyPart.Cards("single", emptyList(), fallback, source)
    }
    val multi = data["type"] == JsonPrimitive("cards")
    val rows = if (multi) data["cards"] as? JsonArray ?: return null else JsonArray(listOf(data))
    val layout = if ("layout" in data) (data["layout"] as? JsonPrimitive)?.content ?: return null else if (multi) "stack" else "single"
    if (layout !in setOf("single", "compact", "stack", "grid", "carousel") || rows.size !in 1..8 || layout == "single" && rows.size != 1) return null
    val allowed = setOf("version", "type", "layout", "fallback", "variant", "title", "subtitle", "description", "badge", "icon", "color", "value", "unit", "progress", "history", "items", "preview")
    if (multi && data.keys.any { it !in setOf("version", "type", "layout", "fallback", "cards") }) return null
    val cards = rows.map { row ->
        val obj = row as? JsonObject ?: return null
        if (obj.keys.any { it !in allowed }) return null
        fun text(k: String, max: Int) = (obj[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.length in 1..max }
        val kind = text("variant", 16) ?: return null
        if (kind !in setOf("metric", "progress", "status", "info", "parameters", "trend", "list", "notice")) return null
        val value = (obj["value"] as? JsonPrimitive)?.takeIf { it.isString || it.doubleOrNull?.isFinite() == true }?.content?.trim()?.takeIf { it.length in 1..48 }
        fun number(v: JsonElement?) = (v as? JsonPrimitive)?.takeUnless { it.isString }?.floatOrNull?.takeIf { it in -1e15f..1e15f }
        val progress = number(obj["progress"])?.takeIf { it in 0f..100f }
        if ((kind == "progress" || "progress" in obj) && progress == null || kind == "metric" && value == null) return null
        val history = if ("history" in obj) (obj["history"] as? JsonArray)?.takeIf { it.size in 2..24 }?.map { number(it) ?: return null } ?: return null else emptyList()
        val items = if ("items" in obj) (obj["items"] as? JsonArray)?.takeIf { it.size in 1..8 }?.map {
            val pair = it as? JsonObject ?: return null
            val label = (pair["label"] as? JsonPrimitive)?.takeIf { v -> v.isString }?.content?.takeIf { v -> v.length in 1..60 } ?: return null
            val detail = (pair["value"] as? JsonPrimitive)?.takeIf { v -> v.isString || number(v) != null }?.content?.takeIf { v -> v.length in 1..120 } ?: return null
            label to detail
        } ?: return null else emptyList()
        if (kind == "trend" && history.isEmpty() || kind in setOf("list", "parameters") && items.isEmpty()) return null
        DisplayCard(kind, text("title", 80) ?: return null, text("subtitle", 100), text("description", 260), text("badge", 24),
            text("icon", 12), text("color", 12) ?: "blue", value, text("unit", 16), progress, history, items,
            kind == "notice" || obj["preview"] == JsonPrimitive(true))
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
