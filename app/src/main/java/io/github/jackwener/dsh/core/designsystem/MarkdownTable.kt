package io.github.jackwener.dsh.core.designsystem

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.compose.elements.MarkdownTableBasicText
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes

/**
 * A GFM table sized to its content (#63, #65): every cell shows its whole text, wrapped; columns get
 * widths from what they hold ([TableColumns]), and only a table that cannot fit the width scrolls
 * sideways. (The renderer's own table gives every column 160 dp and cuts each cell to one line.)
 */
private val identifier = Regex("""[A-Za-z0-9_]+(?:[.-][A-Za-z0-9_]+)+""")

@Composable
internal fun DshTable(content: String, node: ASTNode, style: TextStyle, inline: Boolean = false) {
    val c = Dsh.colors
    val rows = remember(node) {
        node.children.filter { it.type == GFMElementTypes.HEADER || it.type == GFMElementTypes.ROW }
            .map { r -> r.children.filter { it.type == GFMTokenTypes.CELL } }
    }
    val cols = rows.firstOrNull()?.size ?: 0
    if (cols == 0) return
    val numeric = remember(rows, content, inline) {
        if (!inline) emptySet() else {
            val data = TableData(List(cols) { "" }, rows.drop(1).map { row ->
                List(cols) { col -> row.getOrNull(col)?.let { cellText(content.substring(it.startOffset, it.endOffset)) }.orEmpty() }
            })
            (0 until cols).filterTo(mutableSetOf(), data::numeric)
        }
    }
    val header = style.copy(fontWeight = FontWeight(600), fontSize = 15.sp, lineHeight = 22.sp)
    val modifier = if (inline) Modifier else Modifier.clip(Radius.md).background(c.bgModule)
    // Ordinary Markdown is a document: all rows stay in the chat's scroll, with no row tap targets.
    val measurer = rememberTextMeasurer()
    val minimums = remember(rows, content, style, measurer, inline) {
        val result = IntArray(cols)
        if (inline) {
            val mono = style.copy(fontFamily = FontFamily.Monospace)
            for (row in rows) row.take(cols).forEachIndexed { col, cell ->
                // Android may break at dots. Protect the longest filename, not the whole paragraph.
                val token = identifier.findAll(content.substring(cell.startOffset, cell.endOffset))
                    .maxByOrNull { it.value.length }?.value ?: return@forEachIndexed
                val width = measurer.measure(token.take(48), mono, softWrap = false).size.width
                result[col] = maxOf(result[col], width)
            }
        }
        result
    }
    TableGrid(rows.size, cols, modifier, freeze = inline, identifiers = minimums) { r, col ->
        Box(Modifier.fillMaxWidth().padding(horizontal = if (inline) 6.dp else 10.dp, vertical = 8.dp),
            contentAlignment = if (col in numeric) Alignment.CenterEnd else Alignment.CenterStart) {
            rows[r].getOrNull(col)?.let {
                MarkdownTableBasicText(content, it, if (r == 0) header else style, maxLines = Int.MAX_VALUE, overflow = TextOverflow.Clip)
            }
        }
    }
}

/** Move the first column with the viewport, keeping the same measured row heights on both sides. */
@Composable
internal fun TableGrid(
    count: Int, cols: Int, modifier: Modifier = Modifier, freeze: Boolean = true,
    scroll: ScrollState = rememberScrollState(), pageStart: Int = 0, pageLength: Int = count,
    fixedWidths: Boolean = false, identifiers: IntArray? = null, cell: @Composable (Int, Int) -> Unit,
) {
    val c = Dsh.colors
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val avail = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
        val pin = freeze && cols > 1 && avail > 0
        Box(Modifier.clipToBounds().horizontalScroll(scroll)) {
            Layout(content = {
                repeat(count) { r -> repeat(cols) { col ->
                    Box(when {
                        r == 0 -> Modifier.background(if (identifiers != null) c.bgLayer2 else c.selectedFill)
                        col == 0 && pin -> Modifier.background(c.bgBase)
                        else -> Modifier
                    }) { cell(r, col) }
                } }
                repeat(count - 1) { Box(Modifier.background(c.borderL2)) }
            }) { measurables, _ ->
                val cells = measurables.subList(0, count * cols)
                val dividers = measurables.subList(cells.size, measurables.size)
                val min = IntArray(cols)
                val max = IntArray(cols)
                cells.forEachIndexed { i, m ->
                    val col = i % cols
                    min[col] = maxOf(min[col], m.minIntrinsicWidth(Constraints.Infinity))
                    max[col] = maxOf(max[col], m.maxIntrinsicWidth(Constraints.Infinity))
                }
                identifiers?.forEachIndexed { col, width ->
                    if (width > 0) min[col] = maxOf(min[col], width + 12.dp.roundToPx())
                }
                if (pin && cols == 2 && identifiers != null && max[1] > max[0] * 2L) {
                    max[0] = maxOf(min[0], minOf(max[0], avail / 3))
                }
                val widths = if (fixedWidths) IntArray(cols) { maxOf(136.dp.roundToPx(), avail / cols) } else TableColumns.widths(min, max, avail, floor = 96.dp.roundToPx(), cap = 320.dp.roundToPx(), readable = 200.dp.roundToPx())
                val pinned = pin && TableColumns.pinFirst(widths, min[0], avail)
                val width = widths.sum()
                val heights = IntArray(count) { r -> (0 until cols).maxOf { col -> cells[r * cols + col].minIntrinsicHeight(widths[col]) } }
                val placed = cells.mapIndexed { i, m -> m.measure(Constraints.fixed(widths[i % cols], heights[i / cols])) }
                val line = maxOf(1, Hairline.roundToPx())
                val lines = dividers.map { it.measure(Constraints.fixed(width, line)) }
                val bodyHeight = tableBodyHeight(heights, pageLength, line)
                layout(width, heights[0] + bodyHeight) {
                    var y = 0
                    heights.forEachIndexed { r, h ->
                        if (r != 0 && r !in (pageStart + 1)..(pageStart + pageLength)) return@forEachIndexed
                        var x = 0
                        repeat(cols) { col ->
                            val fixed = pinned && col == 0
                            placed[r * cols + col].placeRelative(if (fixed) scroll.value else x, y, zIndex = if (fixed) 1f else 0f)
                            x += widths[col]
                        }
                        y += h
                        lines.getOrNull(if (r == 0) 0 else r - pageStart)?.takeIf { r == 0 || (r < count - 1 && r < pageStart + pageLength) }?.let { it.place(0, y); y += line }
                    }
                }
            }
        }
    }
}

internal fun tableBodyHeight(heights: IntArray, pageLength: Int, divider: Int): Int =
    heights.drop(1).chunked(pageLength).maxOfOrNull { rows -> rows.sum() + rows.size * divider } ?: 0

/** Column widths of a table, browser auto-layout style (pure: px in, px out). */
object TableColumns {
    // An oversized frozen column would make the rest of the table unreadable.
    internal fun pinFirst(widths: IntArray, minimum: Int, avail: Int): Boolean {
        if (widths.sum() <= avail) return true
        if (minimum > avail * .56f) return false
        widths[0] = minOf(widths[0], maxOf(minimum, (avail * .4f).toInt()))
        return true
    }

    /**
     * [min]: each column's widest unbreakable word, [max]: its widest unwrapped cell (padding included);
     * [avail]: the width to fill (0 = unknown). A column wants its unwrapped width (at most [cap]); one
     * that has to wrap keeps at least [floor] (or its whole width, if smaller), so short labels never
     * break. Fits as is → stretched to [avail] in proportion; fits wrapped → the room left goes to the
     * columns that wrap, in proportion to what they lack; fits not even then → the table scrolls and
     * every column gets a readable width (up to [readable]).
     */
    fun widths(min: IntArray, max: IntArray, avail: Int, floor: Int, cap: Int, readable: Int): IntArray {
        val n = min.size
        val want = IntArray(n) { maxOf(min[it].coerceAtMost(cap), max[it].coerceAtMost(cap)) }
        val low = IntArray(n) { maxOf(min[it], minOf(max[it], floor)).coerceAtMost(want[it]) }
        if (avail <= 0) return want
        val sumWant = want.sum()
        if (sumWant <= avail) return spread(want, avail - sumWant, want)
        val sumLow = low.sum()
        if (sumLow <= avail) return spread(low, avail - sumLow, IntArray(n) { want[it] - low[it] })
        return IntArray(n) { maxOf(low[it], minOf(want[it], readable)) }
    }

    /** [base] plus [extra] shared by [weights]; rounding leftovers go to the last weighted column. */
    private fun spread(base: IntArray, extra: Int, weights: IntArray): IntArray {
        val total = weights.sumOf { it.toLong() }
        if (extra <= 0 || total <= 0L) return base
        val out = IntArray(base.size) { base[it] + (extra.toLong() * weights[it] / total).toInt() }
        val last = weights.indexOfLast { it > 0 }
        out[last] += base.sum() + extra - out.sum()
        return out
    }
}
