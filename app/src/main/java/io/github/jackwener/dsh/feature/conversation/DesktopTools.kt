package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.remote.DesktopMessage
import io.github.jackwener.dsh.core.remote.DesktopTool

internal fun desktopToolGroups(items: List<DesktopMessage>): List<List<DesktopMessage>> {
    val groups = mutableListOf<MutableList<DesktopMessage>>()
    for (item in items) {
        val previous = groups.lastOrNull()
        if (item.tool != null && previous != null && previous.last().tool?.kind == item.tool.kind) previous.add(item)
        else groups.add(mutableListOf(item))
    }
    return groups
}

@Composable private fun toolLabel(kind: String) = stringResource(when (kind) {
    "command" -> R.string.desktop_tool_command
    "edit" -> R.string.desktop_tool_edit
    "delete" -> R.string.desktop_tool_delete
    "create" -> R.string.desktop_tool_create
    "web" -> R.string.desktop_tool_web
    "search" -> R.string.desktop_tool_search
    "read", "list" -> R.string.desktop_tool_read
    else -> R.string.desktop_tool_other
})

@Composable internal fun DesktopProcess(items: List<DesktopMessage>) {
    val groups = remember(items) { desktopToolGroups(items) }
    groups.forEach { group -> key(group.first().seq) {
        val tool = group.first().tool
        var open by remember { mutableStateOf(false) }
        if (tool == null) ProcessItem { ChatSelection { DshMarkdown(group.first().text, compact = true, offlinePreview = true) } }
        else if (group.size == 1) DesktopToolLine(tool)
        else {
            val failures = group.count { it.tool?.status == "failed" }
            Row(Modifier.fillMaxWidth().pressable({ open = !open }, Radius.md).heightIn(min = 44.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(toolLabel(tool.kind) + " × " + group.size, Modifier.weight(1f), style = DshType.xs13m, color = Dsh.colors.labelPrimary)
                if (failures > 0) Text(stringResource(R.string.desktop_tool_failures, failures), color = Dsh.colors.error, style = DshType.xxs12)
                Chevron(open = open)
            }
            if (open) group.forEach { step -> key(step.seq) { DesktopToolLine(checkNotNull(step.tool)) } }
        }
    } }
}

@Composable internal fun DesktopToolLine(tool: DesktopTool) {
    var open by remember { mutableStateOf(false) }
    val colors = Dsh.colors
    val running = tool.status == "running"
    val failed = tool.status == "failed"
    val tint = if (failed) colors.error else if (running) colors.info else colors.success
    val activity = when (tool.kind) {
        "command" -> SugarActivity.Command
        "search", "web" -> SugarActivity.Search
        "tool" -> SugarActivity.Tool
        else -> SugarActivity.File
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).pressable({ open = !open }, Radius.md).padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        ProcessMark(activity.candy, activity.glyph, running)
        Text(toolLabel(tool.kind), style = DshType.xs13m, color = colors.labelPrimary)
        Text(tool.title, Modifier.weight(1f), style = DshType.xxs12, color = colors.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(tool.exit?.let { "exit $it" } ?: stringResource(if (running) R.string.desktop_tool_running else if (failed) R.string.desktop_tool_failed else R.string.desktop_tool_done),
            style = DshType.xxs12m, color = tint)
        Chevron(open = open)
    }
    if (open) ChatSelection {
        val details = listOf(tool.detail.ifBlank { tool.title }, tool.output, tool.ms?.let { "$it ms" }.orEmpty()).filter { it.isNotBlank() }
        Text(details.joinToString("\n\n"), Modifier.fillMaxWidth().background(colors.bgModule, Radius.md).padding(10.dp),
            style = DshType.xxs12.copy(fontFamily = FontFamily.Monospace), color = colors.labelPrimary)
    }
}
