package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import io.github.jackwener.dsh.core.designsystem.*

private val structuredLine = Regex("(?m)^(?:[ \\t]|[-+*>~`_|]|\\d+[.)]|\\[|<)|[|`]")
private val paragraphBreak = Regex("\\r?\\n(?:\\r?\\n)+")
private val linkDefinition = Regex("(?m)^ {0,3}\\[[^\\n]+]:")

// Split the settled prefix only. A later fence, table or list must not cause earlier paragraphs
// to be disposed while a reply is still streaming. References can span the whole GFM document.
internal fun proseBlocks(text: String): List<String> {
    if (linkDefinition.containsMatchIn(text)) return listOf(text)
    val protected = structuredLine.find(text)?.range?.first ?: text.length
    val blocks = mutableListOf<String>()
    var start = 0
    for (gap in paragraphBreak.findAll(text)) {
        if (gap.range.last >= protected || blocks.size == 47) break
        if (gap.range.first > start) blocks.add(text.substring(start, gap.range.first))
        start = gap.range.last + 1
    }
    if (start < text.length) blocks.add(text.substring(start))
    return blocks
}

@Composable
internal fun ReplyProse(text: String, offlinePreview: Boolean = false) {
    val blocks = remember(text) { proseBlocks(text) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(replyGap)) {
        blocks.forEachIndexed { i, block ->
            DshMarkdown(block, Modifier.padding(top = when {
                i == 0 -> 0.dp
                block.startsWith("# ") -> headingExtra(1)
                block.startsWith("## ") -> headingExtra(2)
                block.startsWith("### ") -> headingExtra(3)
                block.startsWith("#### ") -> headingExtra(4)
                else -> 0.dp
            }), chat = true, offlinePreview = offlinePreview)
        }
    }
}

@Composable
internal fun InlineFigures(data: ReplyPart.Data) {
    if (data.kind == "metrics" || data.kind == "changes") {
        InlineInsights(data)
        return
    }
    if (data.kind in setOf("trend", "bars", "progress")) {
        InlineSeries(data)
        return
    }
    val c = Dsh.colors
    val accents = listOf(c.info, c.success, Color(0xff9472dc), Color(0xffef9957), Color(0xff46adca),
        Color(0xffdc7392), Color(0xffa3af47), Color(0xff7d91ae))
    var selected by rememberSaveable(data) { mutableIntStateOf(-1) }
    var quantity by rememberSaveable(data) { mutableIntStateOf(1) }
    val total = data.rows.sumOf { it.number }
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.bgModule).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (data.title.isNotEmpty()) Text(data.title, style = DshType.body.copy(fontWeight = FontWeight.SemiBold), color = c.labelPrimary)
        if (data.kind == "donut") {
            Box(Modifier.align(Alignment.CenterHorizontally).size(128.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().padding(14.dp)) {
                    var start = -90f
                    data.rows.forEachIndexed { i, item ->
                        val angle = (360 * item.number / total).toFloat()
                        drawArc(accents[i].copy(alpha = if (selected < 0 || selected == i) 1f else .35f), start,
                            angle - minOf(2f, angle * .08f), false, style = Stroke(if (selected == i) 19.dp.toPx() else 14.dp.toPx()))
                        start += angle
                    }
                }
                Text(if (selected < 0) "100%" else "%.1f%%".format(data.rows[selected].number / total * 100),
                    style = DshType.l20, color = c.labelPrimary)
            }
        }
        if (data.kind == "estimate") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("× $quantity", Modifier.weight(1f), style = DshType.body, color = c.labelPrimary)
                TextButton({ quantity-- }, enabled = quantity > 1) { Text("−") }
                TextButton({ quantity++ }, enabled = quantity < 999) { Text("+") }
            }
        }
        data.rows.forEachIndexed { i, item ->
            val donut = data.kind == "donut"
            val accent = accents[i]
            val amount = if (data.kind == "estimate") java.math.BigDecimal(item.display).multiply(quantity.toBigDecimal()).stripTrailingZeros().toPlainString() else item.display
            Column(Modifier.fillMaxWidth().then(if (donut) Modifier.clickable { selected = if (selected == i) -1 else i } else Modifier),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = if (donut) 40.dp else 22.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (donut) Box(Modifier.size(10.dp).background(accent, CircleShape))
                    Text(item.label, Modifier.weight(1f), style = DshType.s14, color = c.labelPrimary)
                    Text(amount + data.unit, Modifier.widthIn(max = 152.dp), style = DshType.s14m,
                        color = if (selected == i) c.info else c.labelPrimary)
                }

            }
        }
    }
}
