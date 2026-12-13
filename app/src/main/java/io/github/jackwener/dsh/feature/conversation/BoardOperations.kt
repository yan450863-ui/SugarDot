package io.github.jackwener.dsh.feature.conversation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import io.github.jackwener.dsh.core.session.CanvasElement
import io.github.jackwener.dsh.core.session.CanvasPoint
import java.util.UUID
import kotlin.math.abs

internal enum class BoardAlign(val title: String) {
    Left("左对齐"), Center("水平居中"), Right("右对齐"), Top("顶对齐"), Middle("垂直居中"), Bottom("底对齐"),
    Across("横向等距"), Down("纵向等距")
}

internal val CanvasElement.frame: Rect? get() = when {
    hasBox -> Rect(x,y,x+width,y+height)
    from != null || points.isEmpty() -> null
    else -> Rect(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
}

internal fun List<CanvasElement>.boardValid(): Boolean {
    if (size > 64 || any { !it.valid() }) return false
    val byId = associateBy { it.id }
    return byId.size == size && all { it.from == null || (byId[it.from]?.hasBox == true && byId[it.to]?.hasBox == true) }
}

internal fun List<CanvasElement>.withGroups(selected: Set<String>): Set<String> {
    val groups = filter { it.id in selected }.mapNotNull { it.group }.toSet()
    return filter { it.id in selected || it.group != null && it.group in groups }.mapTo(linkedSetOf()) { it.id }
}

internal fun List<CanvasElement>.inFrame(rect: Rect): Set<String> = withGroups(filter { item ->
    item.frame?.let { it.left >= rect.left && it.top >= rect.top && it.right <= rect.right && it.bottom <= rect.bottom } == true
}.mapTo(mutableSetOf()) { it.id })

internal fun List<CanvasElement>.selectionBounds(ids: Set<String>): Rect? {
    val frames = filter { it.id in ids }.mapNotNull { it.frame }
    if (frames.isEmpty()) return null
    return Rect(frames.minOf { it.left }, frames.minOf { it.top }, frames.maxOf { it.right }, frames.maxOf { it.bottom })
}

private fun CanvasElement.shift(delta: Offset): CanvasElement {
    if (hasBox) return copy(x = (x + delta.x).coerceIn(0f,4096f-width), y = (y+delta.y).coerceIn(0f,4096f-height))
    return copy(points = points.map { CanvasPoint((it.x+delta.x).coerceIn(0f,4096f), (it.y+delta.y).coerceIn(0f,4096f)) })
}

private fun snapValue(a: List<Float>, b: List<Float>, gap: Float): Float = a.flatMap { x -> b.map { y -> y - x } }
    .minByOrNull { abs(it) }?.takeIf { abs(it) <= gap } ?: 0f

internal fun List<CanvasElement>.moveSelection(ids: Set<String>, requested: Offset, threshold: Float): List<CanvasElement> {
    val selected = withGroups(ids)
    if (any { it.id in selected && it.locked }) return this
    val rect = selectionBounds(selected) ?: return this
    val others = filter { it.id !in selected }.mapNotNull { it.frame }
    val moved = rect.translate(requested)
    fun xs(r: Rect) = listOf(r.left, r.center.x, r.right)
    fun ys(r: Rect) = listOf(r.top, r.center.y, r.bottom)
    val adjustment = if (threshold > 0) Offset(snapValue(xs(moved), others.flatMap(::xs), threshold),
        snapValue(ys(moved), others.flatMap(::ys), threshold)) else Offset.Zero
    val delta = Offset((requested.x + adjustment.x).coerceIn(-rect.left,4096f - rect.right),
        (requested.y + adjustment.y).coerceIn(-rect.top,4096f - rect.bottom))
    return map { item ->
        if (!item.locked && (item.id in selected || item.from in selected && item.to in selected)) item.shift(delta) else item
    }
}

internal fun List<CanvasElement>.arrange(ids: Set<String>, action: BoardAlign): List<CanvasElement> {
    val selected = withGroups(ids)
    if (any { it.id in selected && it.locked }) return this
    val all = selectionBounds(selected) ?: return this
    val horizontal = action == BoardAlign.Across
    val groups = filter { it.id in selected }.groupBy { it.group?.let { id -> "group/$id" } ?: it.id }
    val units = groups.mapNotNull { (id, group) -> selectionBounds(group.mapTo(mutableSetOf()) { it.id })?.let { id to it } }
        .sortedBy { if (horizontal) it.second.left else it.second.top }
    if (units.size < 2) return this
    val free = if (horizontal) all.width - units.sumOf { it.second.width.toDouble() }.toFloat()
        else all.height - units.sumOf { it.second.height.toDouble() }.toFloat()
    val gap = free / (units.size - 1)
    var pos = if (horizontal) all.left else all.top
    val shifts = mutableMapOf<String, Offset>()
    for ((id, rect) in units) {
        val delta = when (action) {
            BoardAlign.Left -> Offset(all.left - rect.left, 0f)
            BoardAlign.Right -> Offset(all.right - rect.right, 0f)
            BoardAlign.Top -> Offset(0f, all.top - rect.top)
            BoardAlign.Bottom -> Offset(0f, all.bottom - rect.bottom)
            BoardAlign.Center -> Offset(all.center.x - rect.center.x, 0f)
            BoardAlign.Middle -> Offset(0f, all.center.y - rect.center.y)
            BoardAlign.Across -> Offset(pos - rect.left, 0f)
            BoardAlign.Down -> Offset(0f, pos - rect.top)
        }
        groups.getValue(id).forEach { shifts[it.id] = delta }
        pos += gap + if (horizontal) rect.width else rect.height
    }
    return map { item -> shifts[item.id]?.let { item.shift(it) } ?: item }
}

internal fun List<CanvasElement>.duplicateSelection(ids: Set<String>): Pair<List<CanvasElement>, Set<String>>? {
    val selected = withGroups(ids)
    val copies = filter { it.id in selected || (it.from in selected && it.to in selected) }
    if (copies.isEmpty() || copies.size + size > 64) return null
    val mapped = copies.associate { it.id to UUID.randomUUID().toString() }
    val groups = mutableMapOf<String, String>()
    val duplicates = copies.map { item ->
        item.copy(id = mapped.getValue(item.id), group = item.group?.let { groups.getOrPut(it) { UUID.randomUUID().toString() } },
            from = mapped[item.from] ?: item.from, to = mapped[item.to] ?: item.to, locked = false)
    }
    val newIds = mapped.values.toSet()
    val bounds = duplicates.selectionBounds(newIds)
    val delta = Offset(if ((bounds?.right ?: 0f) > 4072) -24f else 24f, if ((bounds?.bottom ?: 0f) > 4072) -24f else 24f)
    return (this + duplicates.moveSelection(newIds, delta, 0f)) to newIds
}

internal fun CanvasElement.copyAppearance(source: CanvasElement): CanvasElement = copy(
    color = source.color, opacity = source.opacity, font = source.font,
    stroke = if (type == "text") 1 else source.stroke, dashed = type != "text" && source.dashed,
    fill = if (type == "shape") source.fill else "auto",
)
