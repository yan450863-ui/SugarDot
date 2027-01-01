package io.github.jackwener.dsh.core.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import kotlin.math.sin

internal enum class ChoiceArtwork { DayNight, Reply }

private val moon = PathParser().parsePathString("M19.6 15a8.7 8.7 0 1 1-10-11 9.1 9.1 0 0 0 10 11Z").toPath()

@Composable
internal fun ChoiceGlyph(
    artwork: ChoiceArtwork, index: Int, ink: Color, share: Float, selected: Boolean, motion: Boolean,
    replay: Int,
) {
    val reply = artwork == ChoiceArtwork.Reply
    val light = if (index == 0) Color(0xFFD78206)
        else if (Dsh.colors.isDark) Color(0xFFC9C8FF) else Color(0xFF7A87FF)
    val reveal = remember { Animatable(1f) }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(selected, motion, replay) {
        if (!first && selected && motion) {
            reveal.snapTo(0f)
            reveal.animateTo(1f, tween(400, easing = androidx.compose.animation.core.LinearEasing))
        } else reveal.snapTo(1f)
        first = false
    }
    Canvas(Modifier.size(if (reply) 17.dp else 22.dp)) {
        val t = reveal.value
        val pulse = sin(t * Math.PI).toFloat()
        val zoom = if (reply) .72f + .28f*share else .92f + .08f*share
        val unit = size.width / 24f * (zoom + .075f*pulse)
        withTransform({
            translate(center.x - 12*unit, center.y - 12*unit)
            scale(unit, unit, Offset.Zero)
        }) {
            if (reply) replyLines(index, ink.copy(alpha = (2f * share - 1f).coerceIn(0f, 1f)), t)
            else dayNight(index, lerp(ink, light, share), share, t)
        }
    }
}

private fun DrawScope.dayNight(index: Int, ink: Color, share: Float, t: Float) {
    val mid = Offset(12f, 12f)
    val outline = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val fill = ink.copy(alpha = share)
    if (index == 0) {
        drawCircle(fill, 4.5f, mid)
        drawCircle(ink, 4.5f, mid, style = outline)
        repeat(8) { ray ->
            val amount = ((t - ray * .07f) * 2.5f).coerceIn(0f, 1f)
            rotate(ray * 45f, mid) {
                drawLine(ink.copy(alpha = (.66f + .34f * share) * amount),
                    Offset(12f, 4.5f), Offset(12f, 4.5f - 2.8f*amount), 1.85f, StrokeCap.Round)
            }
        }
    } else {
        drawPath(moon, fill)
        drawPath(moon, ink, style = outline)
        val star = Offset(16.7f, 4.5f)
        val k = (t*1.8f).coerceAtMost(1f)
        scale(k, k, star) {
            drawLine(fill, Offset(16.7f, 2f), Offset(16.7f, 7f), 1.8f, StrokeCap.Round)
            drawLine(fill, Offset(14.2f, 4.5f), Offset(19.2f, 4.5f), 1.8f, StrokeCap.Round)
        }
        drawCircle(fill, 1.35f * ((t-.32f)*1.8f).coerceIn(0f,1f), Offset(21f, 9.4f))
    }
}

private fun DrawScope.replyLines(index: Int, color: Color, t: Float) {
    val queue = index == 0
    repeat(3) { i ->
        val y = 5f + i * 7
        val x = if (queue) 4f else 3f
        val end = when { i == 2 -> x+10; !queue && i == 1 -> 9f; else -> 20f }
        val amount = if (queue) ((t - .14f*i)*1.7f).coerceIn(0f,1f) else 1f
        drawLine(color, Offset(x,y), Offset(x+(end-x)*amount,y), 2f, StrokeCap.Round)
    }
    if (!queue) {
        val head = Offset(13f,12f)
        val turn = Offset(21f,12f)
        drawLine(color, Offset(21f,15f), turn, 2f, StrokeCap.Round)
        drawLine(color, turn, turn + (head-turn) * (t*2).coerceAtMost(1f), 2f, StrokeCap.Round)
        val arrow = (t*2-1).coerceAtLeast(0f)*3f
        if (arrow > 0f) {
            drawLine(color, head, head + Offset(arrow,-arrow), 2f, StrokeCap.Round)
            drawLine(color, head, head + Offset(arrow,arrow), 2f, StrokeCap.Round)
        }
    }
}
