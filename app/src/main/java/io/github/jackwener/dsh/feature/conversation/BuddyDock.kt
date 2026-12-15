package io.github.jackwener.dsh.feature.conversation

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class BuddyEdge { Left, Right, Top, Bottom }

internal data class BuddyDock(val edge: BuddyEdge, val fraction: Float)

internal class BuddyBounds(val right: Int, val bottom: Int, val gap: Int) {
    fun clamp(point: IntOffset) = IntOffset(point.x.coerceIn(0, right), point.y.coerceIn(0, bottom))

    fun cardPosition(anchor: IntOffset, size: IntSize, diameter: Int, occupied: Collection<IntOffset>): IntOffset {
        val maxLeft = (right + diameter - size.width).coerceAtLeast(0)
        val maxTop = (bottom + diameter - size.height).coerceAtLeast(0)
        val padding = gap - diameter
        val center = IntOffset(anchor.x + (diameter - size.width) / 2, anchor.y + (diameter - size.height) / 2)
        val options = buildList {
            for (point in occupied) {
                add(IntOffset(point.x + gap, center.y))
                add(IntOffset(point.x - size.width - padding, center.y))
                add(IntOffset(center.x, point.y + gap))
                add(IntOffset(center.x, point.y - size.height - padding))
            }
        }.map { IntOffset(it.x.coerceIn(0, maxLeft), it.y.coerceIn(0, maxTop)) }
        fun IntOffset.covers(point: IntOffset) = x < point.x + diameter && x + size.width > point.x &&
            y < point.y + diameter && y + size.height > point.y
        return options.minWith(compareBy<IntOffset>({ it.covers(anchor) }, { option -> occupied.count { option.covers(it) } },
            { abs(it.x - center.x) + abs(it.y - center.y) }))
    }

    fun nearest(point: IntOffset): BuddyDock {
        val target = clamp(point)
        val edge = BuddyEdge.entries.minBy {
            when (it) {
                BuddyEdge.Left -> target.x
                BuddyEdge.Right -> right - target.x
                BuddyEdge.Top -> target.y
                BuddyEdge.Bottom -> bottom - target.y
            }
        }
        return BuddyDock(edge, when (edge) {
            BuddyEdge.Left, BuddyEdge.Right -> target.y.toFloat() / bottom.coerceAtLeast(1)
            else -> target.x.toFloat() / right.coerceAtLeast(1)
        })
    }

    private fun anchor(dock: BuddyDock): IntOffset = when (dock.edge) {
        BuddyEdge.Left -> IntOffset(0, (bottom * dock.fraction).roundToInt())
        BuddyEdge.Right -> IntOffset(right, (bottom * dock.fraction).roundToInt())
        BuddyEdge.Top -> IntOffset((right * dock.fraction).roundToInt(), 0)
        BuddyEdge.Bottom -> IntOffset((right * dock.fraction).roundToInt(), bottom)
    }

    fun available(dock: BuddyDock, occupied: Collection<IntOffset>): IntOffset? {
        val target = anchor(dock)
        fun free(point: IntOffset) = occupied.none { abs(it.x - point.x) < gap && abs(it.y - point.y) < gap }
        if (free(target)) return target
        val candidates = buildList {
            for (column in listOf(0, right)) {
                add(IntOffset(column, target.y))
                for (row in listOf(0, bottom)) add(IntOffset(column, row))
                for (other in occupied) for (delta in listOf(-gap, gap)) add(clamp(IntOffset(column, other.y + delta)))
            }
            for (row in listOf(0, bottom)) {
                add(IntOffset(target.x, row))
                for (other in occupied) for (delta in listOf(-gap, gap)) add(clamp(IntOffset(other.x + delta, row)))
            }
        }
        return candidates.filter(::free).minByOrNull { abs(it.x - target.x) + abs(it.y - target.y) }
    }
}
