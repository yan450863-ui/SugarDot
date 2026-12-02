package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SugarCandy
import io.github.jackwener.dsh.core.designsystem.SugarCandyMark
import kotlin.math.PI
import kotlin.math.sin

internal enum class ModelRunOutline { Generating, NeedsAction, Error }

@Composable
internal fun ModelRunCapsule(text: String, status: ModelRunOutline, reducedMotion: Boolean) {
    val colors = Dsh.colors
    val color = when (status) {
        ModelRunOutline.Generating -> colors.info
        ModelRunOutline.NeedsAction -> colors.amber
        ModelRunOutline.Error -> colors.error
    }
    val phase = if (reducedMotion || status == ModelRunOutline.Error) null else
        rememberInfiniteTransition(label = "model status").animateFloat(
            0f, 1f, infiniteRepeatable(tween(1550, easing = LinearEasing)), label = "capsule outline",
        )
    Text(text, style = DshType.xs13.copy(fontWeight = FontWeight(600)), color = color, maxLines = 1,
        modifier = Modifier.drawWithCache {
            val strokeWidth = 1.5.dp.toPx()
            val inset = strokeWidth / 2
            val bounds = Rect(inset, inset, size.width - inset, size.height - inset)
            val radius = bounds.height.coerceAtLeast(0f) / 2
            val outline = Path().apply { addRoundRect(RoundRect(bounds, CornerRadius(radius))) }
            val perimeter = PathMeasure().apply { setPath(outline, forceClosed = true) }
            val segment = Path()
            val stroke = Stroke(strokeWidth, cap = StrokeCap.Round)
            val rail = color.copy(alpha = .20f)
            onDrawBehind {
                val offset = phase?.value
                if (offset == null) drawPath(outline, color, style = stroke)
                else {
                    drawPath(outline, rail, style = stroke)
                    val start = offset * perimeter.length
                    val end = start + .63f * perimeter.length
                    segment.reset()
                    perimeter.getSegment(start, minOf(end, perimeter.length), segment, startWithMoveTo = true)
                    if (end > perimeter.length) {
                        perimeter.getSegment(0f, end - perimeter.length, segment, startWithMoveTo = false)
                    }
                    drawPath(segment, color, style = stroke)
                }
            }
        }.padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
internal fun GeneratingCandies(reducedMotion: Boolean) {
    val phase = if (reducedMotion) null else rememberInfiniteTransition(label = "generating candies").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1250, easing = LinearEasing)), label = "candy jump",
    )
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(Modifier.height(24.dp), horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        for ((index, candy) in listOf(SugarCandy.Tool, SugarCandy.Search, SugarCandy.File).withIndex()) {
            SugarCandyMark(candy, 13.dp, Modifier.graphicsLayer {
                val tick = phase?.value
                val order = if (rtl) 2 - index else index
                val local = tick?.let { ((it - order * .15f + 1f) % 1f) / .42f } ?: 0f
                translationY = if (local in 0f..1f) -5.dp.toPx() * sin(local * PI).toFloat() else 0f
            })
        }
    }
}
