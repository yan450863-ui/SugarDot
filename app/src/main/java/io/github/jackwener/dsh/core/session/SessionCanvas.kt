package io.github.jackwener.dsh.core.session

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

internal const val CANVAS_UPDATE_EVENT = "plugin:android-workspace/canvas-update"
internal val canvasIdPattern = Regex("[a-zA-Z0-9][a-zA-Z0-9_-]{0,47}")
private val canvasJson = Json { ignoreUnknownKeys = true }

@Serializable
data class CanvasPoint(val x: Float, val y: Float) {
    internal fun valid() = x in 0f..4096f && y in 0f..4096f
}

@Serializable
data class CanvasElement(
    val id: String, val type: String, val shape: String = "rectangle",
    val x: Float = 0f, val y: Float = 0f, val width: Float = 0f, val height: Float = 0f,
    val text: String = "", val color: String = "default", val font: String = "body",
    val dashed: Boolean = false, val from: String? = null, val to: String? = null,
    val points: List<CanvasPoint> = emptyList(),
    val stroke: Int = 1, val opacity: Int = 100, val fill: String = "auto", val layer: Int = 0,
    val group: String? = null, val locked: Boolean = false, val path: String? = null,
) {
    internal val hasBox: Boolean get() = type == "shape" || type == "text"

    internal fun valid(): Boolean {
        if (shape == "svg") {
            if (type != "shape" || points.isNotEmpty() || canvasPath(path) == null) return false
        } else if (path != null) return false
        if (group != null && !canvasIdPattern.matches(group)) return false
        if (stroke !in 1..3 || opacity !in 10..100 || layer !in -1000..1000 || fill !in setOf("auto", "none", "solid")) return false
        if (!canvasIdPattern.matches(id) || text.length > 240 || points.size > 32 || points.any { !it.valid() }) return false
        return when {
            hasBox -> x >= 0f && y >= 0f && width >= 16f && height >= 16f && x + width <= 4096f && y + height <= 4096f &&
                (shape !in listOf("polygon", "curve") || points.size >= 3 && points.all { it.x <= width && it.y <= height })
            type !in listOf("line", "arrow") -> false
            from == null && to == null -> points.size >= 2
            else -> from != null && to != null && from != to
        }
    }
}

data class CanvasRegion(val revision: Int, val fallback: String, val elements: List<CanvasElement>, val originY: Long)

@Serializable
private data class CanvasPatch(
    val region: String, val revision: Int, val fallback: String, val elements: List<CanvasElement>, val remove: List<String>,
    val originY: Long = 0,
)

internal fun MutableMap<String, CanvasRegion>.applyCanvasPatch(data: JsonObject) {
    val patch = try { canvasJson.decodeFromJsonElement(CanvasPatch.serializer(), data) }
    catch (_: IllegalArgumentException) { return }
    if (!canvasIdPattern.matches(patch.region) || patch.fallback.isBlank() || patch.fallback.length > 320 ||
        patch.elements.size > 64 || patch.remove.size > 64 || patch.elements.any { !it.valid() }) return
    val previous = this[patch.region]
    if (patch.revision != (previous?.revision ?: 0) + 1 || patch.originY < 0 ||
        previous != null && patch.originY != previous.originY) return
    val changed = patch.elements.map { it.id } + patch.remove
    if (changed.toSet().size != changed.size || patch.remove.any { !canvasIdPattern.matches(it) }) return
    val elements = previous?.elements.orEmpty().associateByTo(linkedMapOf()) { it.id }
    patch.remove.forEach { elements.remove(it) }
    patch.elements.forEach { elements[it.id] = it }
    if (elements.size !in 1..64 || elements.values.any {
        it.from != null && (elements[it.from]?.hasBox != true || elements[it.to]?.hasBox != true)
    }) return
    this[patch.region] = CanvasRegion(patch.revision, patch.fallback, elements.values.toList(), patch.originY)
}

private val pathCharacters = Regex("[MLQCZ0-9., \\n\\r\\t]+")
private val pathCommand = Regex("[MLQCZ]")
private val pathNumber = Regex("[0-9]{1,3}(?:\\.[0-9]{1,4})?")
internal fun canvasPath(raw: String?): List<Pair<Char, List<Float>>>? {
    if (raw == null || raw.length > 1200 || !pathCharacters.matches(raw)) return null
    val tokens = pathCommand.replace(raw) { " ${it.value} " }.trim().split(Regex("[,\\s]+"))
    if (tokens.firstOrNull() != "M") return null
    val commands = mutableListOf<Pair<Char, List<Float>>>()
    var i = 0
    while (i < tokens.size) {
        if (commands.size >= 80) return null
        val op = tokens[i++].singleOrNull() ?: return null
        val n = when (op) { 'M','L' -> 2; 'Q' -> 4; 'C' -> 6; 'Z' -> 0; else -> return null }
        val coords = mutableListOf<Float>()
        repeat(n) {
            val text = tokens.getOrNull(i++) ?: return null
            if (!pathNumber.matches(text)) return null
            coords.add(text.toFloat().takeIf { it in 0f..100f } ?: return null)
        }
        commands.add(op to coords)
    }
    return commands.takeIf { list -> list.any { it.first in "LQC" } }
}
