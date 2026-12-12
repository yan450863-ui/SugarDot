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

// Only separate unambiguous prose. Keep lists, fences, references and tables in one GFM document.
internal fun proseBlocks(text: String): List<String> {
    if (Regex("(?m)^(?:[ \\t]|[-+*>~`_|]|\\d+[.)]|\\[|<)|[|`]").containsMatchIn(text)) return listOf(text)
    return text.split(Regex("\\r?\\n(?:\\r?\\n)+"), limit = 48).filter { it.isNotBlank() }
}

@Composable
internal fun ReplyProse(text: String) {
    val blocks = remember(text) { proseBlocks(text) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        blocks.forEachIndexed { i, block ->
            DshMarkdown(block, Modifier.padding(top = if (i > 0 && block.startsWith('#')) 10.dp else 0.dp), chat = true)
        }
    }
}

@Composable
internal fun InlineFigures(data: ReplyPart.Data) {
    val c = Dsh.colors
    val accents = listOf(c.info, c.success, Color(0xff9472dc), Color(0xffef9957), Color(0xff46adca),
        Color(0xffdc7392), Color(0xffa3af47), Color(0xff7d91ae))
    var selected by rememberSaveable(data) { mutableIntStateOf(-1) }
    var quantity by rememberSaveable(data) { mutableIntStateOf(1) }
    val total = data.rows.sumOf { it.number }
    val max = if (data.kind == "progress") 100.0 else data.rows.maxOf { it.number }
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.bgModule).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)) {
        if (data.title.isNotEmpty()) Text(data.title, style = DshType.body.copy(fontWeight = FontWeight.SemiBold), color = c.labelPrimary)
        if (data.kind == "metrics") {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val count = if (maxWidth >= 300.dp && data.rows.size == 3) 3 else if (maxWidth >= 230.dp) 2 else 1
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    data.rows.chunked(count).forEach { group ->
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            group.forEach { item ->
                                Column(Modifier.weight(1f)) {
                                    Text(item.label, style = DshType.xs13, color = c.labelSecondary)
                                    Text(item.display + data.unit, style = DshType.body.copy(fontSize = 21.sp, lineHeight = 29.sp,
                                        fontWeight = FontWeight.SemiBold), color = c.labelPrimary)
                                }
                            }
                        }
                    }
                }
            }
            return@Column
        }
        if (data.kind == "donut") {
            Box(Modifier.align(Alignment.CenterHorizontally).size(166.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().padding(14.dp)) {
                    var start = -90f
                    data.rows.forEachIndexed { i, item ->
                        val angle = (360 * item.number / total).toFloat()
                        drawArc(accents[i].copy(alpha = if (selected < 0 || selected == i) 1f else .35f), start,
                            angle - minOf(2f, angle * .08f), false, style = Stroke(if (selected == i) 24.dp.toPx() else 18.dp.toPx()))
                        start += angle
                    }
                }
                Text(if (selected < 0) "100%" else "%.1f%%".format(data.rows[selected].number / total * 100),
                    style = DshType.xl24, color = c.labelPrimary)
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
            val accent = when (data.kind) {
                "donut" -> accents[i]
                "progress" -> if (item.number == 100.0) c.success else c.info
                else -> if (item.number == max) c.info else c.info.copy(alpha = .64f)
            }
            val amount = if (data.kind == "estimate") java.math.BigDecimal(item.display).multiply(quantity.toBigDecimal()).toString() else item.display
            Column(Modifier.fillMaxWidth().then(if (donut) Modifier.clickable { selected = if (selected == i) -1 else i } else Modifier),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = if (donut) 40.dp else 22.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (donut) Box(Modifier.size(10.dp).background(accent, CircleShape))
                    Text(item.label, Modifier.weight(1f), style = DshType.s14, color = c.labelPrimary)
                    Text(amount + data.unit, Modifier.widthIn(max = 152.dp), style = DshType.s14m,
                        color = if (selected == i) c.info else c.labelPrimary)
                }
                if (data.kind == "bars" || data.kind == "progress") {
                    Box(Modifier.fillMaxWidth().height(7.dp).clip(CircleShape).background(c.labelSecondary.copy(alpha = .1f))) {
                        if (max > 0) Box(Modifier.fillMaxWidth((item.number / max).toFloat()).fillMaxHeight().background(accent, CircleShape))
                    }
                }
            }
        }
    }
}
