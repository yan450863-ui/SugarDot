package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.session.Block
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private data class ProgressLine(val id: String, val text: String, val style: BuddyStyle? = null)

@Composable
internal fun BuddyProgressTail(process: List<Block>, muted: Color) {
    val context = LocalContext.current
    val buddies = LocalBuddies.current
    val lines = buildList<Pair<Long, ProgressLine>> {
        for (tool in process.asReversed().asSequence().filterIsInstance<Block.Tool>().take(3)) {
            val title = ToolPresentation.groupTitle(context, listOf(tool))
            val detail = when {
                ToolPresentation.info(tool.name).activity == Activity.Subagent ->
                    (tool.args?.get("description") as? JsonPrimitive)?.contentOrNull
                tool.name == "web_search" -> (tool.args?.get("query") as? JsonPrimitive)?.contentOrNull
                else -> null
            }?.trim()?.take(100)
            val text = if (detail.isNullOrBlank()) title else "$title · $detail"
            add((tool.endTime ?: tool.startTime) to ProgressLine(tool.key, text))
        }
        for (buddy in buddies) {
            val progress = buddy.progress ?: continue
            val text = context.getString(buddy.style.role.label) + " · " + context.getString(buddy.label)
            add(progress.updatedAt to ProgressLine("buddy/${buddy.id}", text, buddy.style))
        }
        val last = process.lastOrNull()
        if (last is Block.Reasoning && isNotEmpty()) {
            add(Long.MAX_VALUE to ProgressLine(last.key, context.getString(R.string.sugar_generating_thinking)))
        }
    }.sortedByDescending { it.first }.take(3).reversed().map { it.second }
    if (lines.isEmpty()) return
    AnimatedContent(lines, contentKey = { rows -> rows.map { it.id } }, label = "progress",
        modifier = Modifier.fillMaxWidth().padding(start = 2.dp, bottom = 4.dp).graphicsLayer {
            compositingStrategy = CompositingStrategy.Offscreen
        }.drawWithCache {
            val mask = Brush.verticalGradient(0f to Color.Transparent, .13f to Color.Black,
                .91f to Color.Black, 1f to Color.Transparent)
            onDrawWithContent {
                drawContent()
                drawRect(mask, blendMode = BlendMode.DstIn)
            }
        }, transitionSpec = {
            (slideInVertically(tween(320)) { it / 3 } + fadeIn(tween(300))) togetherWith
                (slideOutVertically(tween(320)) { -it / 3 } + fadeOut(tween(190)))
        }) { rows ->
        Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
            for (line in rows) Row(Modifier.heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                    if (line.style != null) BuddyPortrait(line.style, Modifier.fillMaxSize())
                    else Text("•", style = DshType.xs13, color = muted)
                }
                Text(line.text, style = DshType.xs13, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
