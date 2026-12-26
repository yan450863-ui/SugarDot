package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SugarCandy
import io.github.jackwener.dsh.core.designsystem.SugarCandyMark

@Composable
internal fun ProcessMark(candy: SugarCandy, glyph: Int, active: Boolean) {
    val scale = if (active && rememberHomeMotion()) {
        val pulse = rememberInfiniteTransition(label = "active step")
        pulse.animateFloat(.93f, 1.08f, infiniteRepeatable(tween(820), RepeatMode.Reverse), label = "breathing")
    } else null
    SugarCandyMark(candy, 18.dp, Modifier.graphicsLayer {
        scaleX = scale?.value ?: 1f
        scaleY = scaleX
    }, glyph)
}

private data class ProgressLine(val id: String, val text: String, val style: BuddyStyle)

@Composable
internal fun BuddyProgressTail(muted: Color) {
    val context = LocalContext.current
    val buddies = LocalBuddies.current
    val lines = buildList<Pair<Long, ProgressLine>> {
        for (buddy in buddies) {
            val progress = buddy.progress ?: continue
            val text = context.getString(buddy.style.role.label) + " · " + context.getString(buddy.label)
            add(progress.updatedAt to ProgressLine("buddy/${buddy.id}", text, buddy.style))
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
                    BuddyPortrait(line.style, Modifier.fillMaxSize())
                }
                Text(line.text, style = DshType.xs13, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
