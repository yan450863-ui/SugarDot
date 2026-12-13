package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*

internal val LocalGraphBoard = staticCompositionLocalOf<((KnowledgeGraph) -> Unit)?> { null }

@Composable
internal fun KnowledgeCard(graph: KnowledgeGraph) {
    val c = Dsh.colors
    val context = LocalContext.current
    val editor = LocalGraphBoard.current
    val elements = remember(graph) { graph.toBoard() }
    val drawing = remember(elements) { CanvasDrawing(elements) }
    val bounds = drawing.bounds
    val measurer = rememberTextMeasurer(cacheSize = 40)
    val palette = remember(c) { mapOf("default" to c.labelPrimary, "accent" to c.selectionAccent, "success" to c.success,
        "warning" to c.warnLabel, "error" to c.error, "muted" to c.labelSecondary) }
    var selected by rememberSaveable(graph.draftId) { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable(graph.draftId) { mutableStateOf(false) }
    var full by rememberSaveable(graph.draftId) { mutableStateOf(false) }
    @Composable fun scene(large: Boolean, modifier: Modifier) {
        BoxWithConstraints(modifier) {
            val factor = knowledgeScale(bounds.width, maxWidth.value, large)
            val left = ((maxWidth.value - bounds.width * factor) / 2).coerceAtLeast(0f)
            val scroll = rememberScrollState()
            Box(Modifier.fillMaxWidth().horizontalScroll(scroll).verticalScroll(rememberScrollState())) {
                Box(Modifier.size((bounds.width * factor + 2 * left).dp, (bounds.height * factor).dp)) {
                    Canvas(Modifier.matchParentSize()) {
                        val fit = factor * density
                        val offsetX = left.dp.toPx() - bounds.left * fit
                        withTransform({ translate(offsetX, -bounds.top * fit); scale(fit, fit, Offset.Zero) }) {
                            drawing.draw(this, palette, c.labelPrimary, c.bgModule, measurer, 1.sp.toPx() / fit)
                        }
                    }
                    graph.nodes.forEachIndexed { index, node ->
                        val shape = elements.first { it.id == node.id }
                        val start = if (graph.type == "gantt" || graph.type == "timeline") 8f else shape.x
                        val height = if (graph.type == "gantt") 54f else shape.height
                        val tile = Modifier.offset((left + (start - bounds.left) * factor).dp,
                            ((shape.y - bounds.top + (shape.height - height) / 2) * factor).dp)
                            .size(((if (graph.type == "gantt") bounds.right - 12f else shape.x + shape.width) - start).dp * factor, (height * factor).dp)
                            .clip(Radius.md).semantics { contentDescription = "${index + 1}. ${node.label} ${node.date}" }
                            .clickable(role = Role.Button, onClickLabel = "查看节点") { selected = node.id }
                        Box(if (selected == node.id) tile.border(2.dp, c.selectionAccent, Radius.md) else tile)
                    }
                }
            }
            if (scroll.canScrollForward || scroll.canScrollBackward) {
                Text("左右滑动", Modifier.align(Alignment.BottomEnd).background(c.bgModule.copy(alpha = .9f), Radius.md)
                    .padding(horizontal = 6.dp, vertical = 2.dp), style = DshType.xs13, color = c.labelSecondary)
            }
        }
    }
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.bgModule).padding(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(graph.title, Modifier.weight(1f).padding(start = 4.dp), style = DshType.base16, color = c.labelPrimary)
            IconBtn(R.drawable.dsw_copy_outline, { copyText(context, graph.plainText()) }, contentDescription = "复制图形文字")
            IconBtn(R.drawable.dsw_fullscreen_outline, { full = true }, contentDescription = "放大图形")
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val tall = bounds.height * knowledgeScale(bounds.width, maxWidth.value, false) > 300f
            Column {
                scene(false, Modifier.fillMaxWidth().heightIn(max = if (expanded) 560.dp else 300.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (tall) DButton(if (expanded) "收起" else "展开", { expanded = !expanded }, size = BtnSize.Sm, variant = BtnVariant.Ghost)
                    Spacer(Modifier.weight(1f))
                    if (editor != null) DButton("编辑画布", { editor(graph) }, size = BtnSize.Sm, variant = BtnVariant.Outline)
                }
            }
        }
    }
    if (full) CapsulePreview(graph.title, { full = false }) { scene(true, Modifier.fillMaxSize().padding(10.dp)) }
    graph.nodes.firstOrNull { it.id == selected }?.let { node ->
        DDialog({ selected = null }, node.label, buttons = {
            DButton("关闭", { selected = null }, variant = BtnVariant.Outline)
        }) {
            if (node.date.isNotBlank()) Text(node.date, style = DshType.xs13m, color = c.selectionAccent)
            if (node.detail.isNotBlank()) Text(node.detail, style = DshType.s14, color = c.labelPrimary)
            val related = graph.edges.filter { it.from == node.id || it.to == node.id }
            if (related.isEmpty() && node.detail.isBlank()) Text(graph.fallback, style = DshType.s14)
            for (edge in related) {
                val target = graph.nodes.first { it.id == if (edge.from == node.id) edge.to else edge.from }
                val text = (if (edge.from == node.id) "→ " else "← ") + target.label + edge.label.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                Text(text, Modifier.fillMaxWidth().clickable { selected = target.id }.padding(vertical = 8.dp), style = DshType.s14m, color = c.selectionAccent)
            }
        }
    }
}
