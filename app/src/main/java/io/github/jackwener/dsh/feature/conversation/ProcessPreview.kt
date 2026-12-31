package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.session.Block

internal enum class ProcessKind(val label: Int, val icon: Int) {
    Thought(R.string.process_thought_count, R.drawable.dsw_think_outline),
    Command(R.string.process_command_count, R.drawable.sugar_command_symbol),
    Search(R.string.sugar_activity_search, R.drawable.dsw_search_outline),
    File(R.string.sugar_activity_file, R.drawable.dsw_folder_close),
    Image(R.string.process_image_count, R.drawable.sugar_gallery),
    Tool(R.string.process_tool_count, R.drawable.dsw_settings_outline),
    Context(R.string.sugar_activity_context, R.drawable.dsw_sliders_two_outline),
    Attention(R.string.sugar_activity_attention, R.drawable.dsw_warning_outline)
}

internal val SugarActivity.processKind get() = when (this) {
    SugarActivity.Thinking -> ProcessKind.Thought
    SugarActivity.Command -> ProcessKind.Command
    SugarActivity.Search -> ProcessKind.Search
    SugarActivity.File -> ProcessKind.File
    SugarActivity.Context -> ProcessKind.Context
    SugarActivity.Attention -> ProcessKind.Attention
    SugarActivity.Tool -> ProcessKind.Tool
}

internal fun processCounts(process: List<Block>): Map<ProcessKind, Int> {
    val paths = mutableSetOf<String>()
    val counts = linkedMapOf<ProcessKind, Int>()
    for (block in process) {
        val kind = if (block is Block.Tool && block.isImageView) ProcessKind.Image
            else block.sugarActivity()?.processKind ?: continue
        val files = if (block is Block.Tool && fileActivity(block.name) != null) block.filePaths() else emptyList()
        val count = if (files.isEmpty()) 1 else files.count { paths.add(it) }
        counts[kind] = counts.getOrDefault(kind, 0) + count
    }
    return counts
}

@Composable
internal fun ProcessGlyph(icon: Int, color: Color) {
    DIcon(icon, size = 16.dp, tint = color)
}

@Composable
internal fun ProcessArrow(expanded: Boolean, tint: Color) {
    val angle = if (expanded) 0f else -90f
    val rotation = if (rememberHomeMotion()) animateFloatAsState(angle, tween(150), label = "disclosure").value else angle
    DIcon(R.drawable.dsw_chevron_down_outline, Modifier.rotate(rotation), size = 16.dp, tint = tint)
}
