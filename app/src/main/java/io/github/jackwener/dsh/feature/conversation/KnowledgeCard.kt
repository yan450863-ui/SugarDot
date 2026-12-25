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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role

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
    var selected by rememberSaveable(graph.draftId) { mutableStateOf<String?>(null) }
    var full by rememberSaveable(graph.draftId) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.bgModule).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(graph.title, Modifier.weight(1f), style = DshType.base16m.copy(fontSize = 17.sp, lineHeight = 25.sp), color = c.labelPrimary)
            IconBtn(R.drawable.dsw_copy_outline, { copyText(context, graph.plainText()) }, contentDescription = "复制图形文字")
            IconBtn(R.drawable.dsw_fullscreen_outline, { full = true }, contentDescription = "放大图形")
        }
        Diagram(graph, false, selected) { selected = it }
    }
    if (full) CapsulePreview(graph.title, { full = false }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Diagram(graph, true, selected) { selected = it }
            var showText by rememberSaveable(graph.draftId) { mutableStateOf(false) }
            DButton(if (showText) "收起图形文字" else "查看图形文字", { showText = !showText }, variant = BtnVariant.Ghost)
            if (showText) Text(graph.plainText(), Modifier.padding(vertical = 12.dp), style = DshType.s14, color = c.labelPrimary)
            if (editor != null) DButton("编辑画布", { full = false; editor(graph) }, variant = BtnVariant.Outline)
        }
    }
    graph.nodes.firstOrNull { it.id == selected }?.let { node ->
        DDialog({ selected = null }, node.label, buttons = {
            DButton("关闭", { selected = null }, variant = BtnVariant.Outline)
        }) {
            if (node.date.isNotBlank()) Text(node.date, style = DshType.xs13m, color = c.selectionAccent)
            if (node.detail.isNotBlank()) Text(node.detail, style = DshType.s14, color = c.labelPrimary)
            val related = graph.edges.filter { it.from == node.id || it.to == node.id }
            if (related.isEmpty() && node.detail.isBlank()) Text(graph.fallback, style = DshType.s14)
            val returns = remember(graph) { graph.returnEdges() }
            for (edge in related) {
                val target = graph.nodes.first { it.id == if (edge.from == node.id) edge.to else edge.from }
                Column(Modifier.fillMaxWidth().clickable { selected = target.id }.padding(vertical = 8.dp)) {
                    val back = edge in returns
                    if (back || edge.label.isNotBlank()) {
                        Text(listOf(if (back) "↩ 回退" else "条件", edge.label).filter(String::isNotBlank).joinToString(" · "),
                            style = DshType.xs13m, color = c.labelSecondary)
                    }
                    Text((if (edge.from == node.id) "→ " else "← ") + target.label, style = DshType.s14m, color = c.selectionAccent)
                }
            }
        }
    }
}

@Composable
private fun Diagram(graph: KnowledgeGraph, full: Boolean, selected: String?, select: (String) -> Unit) {
    val c = Dsh.colors
    val nodes = graph.nodes
    if (graph.type == "timeline" || graph.type == "gantt") {
        val gantt = graph.type == "gantt"
        val origin = nodes.minOf { it.start?.toEpochDay() ?: 0L }
        val span = (nodes.maxOf { it.end?.toEpochDay() ?: 0L } - origin + 1).toFloat()
        Column(if (full) Modifier else Modifier.heightIn(max = 208.dp).verticalScroll(rememberScrollState())) {
            nodes.forEachIndexed { index, node ->
                Row(Modifier.fillMaxWidth().clickable { select(node.id) }.height(IntrinsicSize.Min),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (gantt) {
                        Text(node.label, Modifier.weight(1f).padding(vertical = 10.dp), style = DshType.xs13m, color = c.labelPrimary)
                        Canvas(Modifier.weight(1.5f).height(12.dp).clip(Radius.sm).background(c.bgLayer2)) {
                            val left = size.width * (node.start!!.toEpochDay() - origin).toFloat() / span
                            val right = size.width * (node.end!!.toEpochDay() - origin + 1).toFloat() / span
                            drawRect(c.selectionAccent, Offset(left, 0f), androidx.compose.ui.geometry.Size((right-left).coerceAtLeast(2f), size.height))
                        }
                    } else {
                        Canvas(Modifier.width(14.dp).fillMaxHeight()) {
                            drawLine(c.borderL2, Offset(center.x, if (index == 0) center.y else 0f),
                                Offset(center.x, if (index == nodes.lastIndex) center.y else size.height), 2.dp.toPx())
                            drawCircle(c.selectionAccent, 4.dp.toPx())
                        }
                        Text(node.date, Modifier.weight(.8f).padding(vertical = 9.dp), style = DshType.xs13, color = c.labelSecondary)
                        Text(node.label, Modifier.weight(1.5f), style = DshType.s14m, color = c.labelPrimary)
                    }
                }
            }
        }
        if (gantt) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(nodes.minOf { it.start!! }, nodes.maxOf { it.end!! }).forEach { Text(it.toString(), style = DshType.xxs12, color = c.labelSecondary) }
        }
        return
    }
    BranchDiagram(graph, full, selected, select)
}
