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
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.SugarCandy
import io.github.jackwener.dsh.core.designsystem.SugarCandyMark
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.ToolState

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

private const val MaxSummaryRows = 6

internal fun summarySteps(process: List<Block>) = process.filter { it.sugarActivity() != null }

@Composable
internal fun ProcessSummary(process: List<Block>, running: Boolean, now: Long, muted: Color, files: String?) {
    val steps = remember(process) { summarySteps(process) }
    if (steps.isEmpty()) {
        if (files != null) Text(files, Modifier.padding(start = 6.dp), style = DshType.xxs12, color = muted)
        return
    }
    val rows = steps.takeLast(MaxSummaryRows)
    val hidden = steps.size - rows.size
    val motion = rememberHomeMotion()
    val stagger = minOf(rows.lastIndex * 32, 150)
    val duration = 530 + stagger
    // A finished turn first composed from history starts at its final position.
    val progress by animateFloatAsState(if (running) 0f else 1f,
        if (motion && !running) tween(duration, easing = LinearEasing) else snap(), label = "summary fold")
    val elapsed = duration * progress
    val rowHeight = with(LocalDensity.current) { maxOf(24.dp, 21.sp.toDp()) }
    val fade = (1f - elapsed / 220f).coerceIn(0f, 1f)
    fun travel(index: Int): Float {
        val t = ((elapsed - 100 - minOf(index * 32, 150)) / 430f).coerceIn(0f, 1f)
        return 1f - (1f - t) * (1f - t) * (1f - t)
    }
    val last = travel(rows.lastIndex)
    val compactHeight = with(LocalDensity.current) { maxOf(16.dp, 17.sp.toDp()) }
    val height = rowHeight * (1f + rows.lastIndex * (1f - last)) - (rowHeight - compactHeight) * last
    Box(Modifier.fillMaxWidth().height(height).clipToBounds()) {
        if (fade > 0f) Column(Modifier.graphicsLayer { alpha = fade }) {
            rows.forEach { block -> key(block.key) {
                SummaryLine(block, running && block === process.lastOrNull(), now, muted, rowHeight, if (block === rows.first()) hidden else 0)
            } }
        }
        val colors = Dsh.colors
        Canvas(Modifier.fillMaxSize()) {
            val stride = rowHeight.toPx()
            rows.forEachIndexed { index, block ->
                val fraction = travel(index)
                val x = 9.dp.toPx() + index * 11.dp.toPx() * kotlin.math.sin(fraction * 1.5707964f)
                val y = stride / 2f + index * stride * (1f - fraction) - (stride / 2f - compactHeight.toPx() / 2f) * fraction
                val candy = block.sugarActivity()!!.candy
                val color = when {
                    block is Block.Tool && block.state in listOf(ToolState.Error, ToolState.Rejected) -> colors.error
                    block is Block.Compaction && block.failed -> colors.error
                    colors.isDark -> candy.start
                    else -> candy.end
                }
                val center = Offset(x, y)
                if (running && block is Block.Tool && block.state == ToolState.Running)
                    drawCircle(color.copy(alpha = .16f), 5.5.dp.toPx(), center)
                drawCircle(color, 2.6.dp.toPx(), center)
            }
        }
        if (progress == 1f && (hidden > 0 || files != null)) {
            Row(Modifier.padding(start = (18 + 11 * rows.lastIndex).dp).align(Alignment.CenterStart),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (hidden > 0) Text("+$hidden", style = DshType.xxxs11.copy(lineHeight = 14.sp), color = muted)
                if (files != null) Text(files, style = DshType.xxs12.copy(lineHeight = 15.sp), color = muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SummaryLine(block: Block, tail: Boolean, now: Long, muted: Color, rowHeight: androidx.compose.ui.unit.Dp, hidden: Int) {
    val context = LocalContext.current
    val tool = block as? Block.Tool
    val active = tool?.state == ToolState.Running || (tail && block is Block.Reasoning)
    val kind = block.sugarActivity() ?: return
    val title = when {
        tool != null -> stringResource(ToolPresentation.info(tool.name).title)
        active -> stringResource(R.string.sugar_generating_thinking)
        else -> stringResource(kind.label())
    }
    val subtitle = remember(block, context) { tool?.let { ToolPresentation.summary(context, it)?.take(96) } }
    val color = when {
        tool?.state == ToolState.Error || tool?.state == ToolState.Rejected -> Dsh.colors.error
        !active -> muted
        Dsh.colors.isDark -> kind.candy.start
        else -> kind.candy.ink
    }
    Row(Modifier.fillMaxWidth().height(rowHeight).padding(start = 21.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        if (hidden > 0) Text("+$hidden", style = DshType.xxxs11, color = muted)
        Text(if (subtitle.isNullOrBlank()) title else "$title  $subtitle", Modifier.weight(1f),
            style = if (active) DshType.xxs12m else DshType.xxs12, color = color,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (tool != null) {
            val end = tool.endTime ?: now.takeIf { active }
            if (end != null && end >= tool.startTime) Text(Fmt.shortDuration(end - tool.startTime),
                style = DshType.xxxs11, color = muted, maxLines = 1)
        }
    }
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
