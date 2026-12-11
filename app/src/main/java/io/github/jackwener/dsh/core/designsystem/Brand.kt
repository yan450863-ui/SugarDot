package io.github.jackwener.dsh.core.designsystem

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R

@Composable
internal fun SugarMark(width: Dp = 34.dp) {
    Image(painterResource(R.drawable.sugar_mascot), null, Modifier.size(width))
}

/** The seven function colours of the v1 layout: each is a two-stop gradient plus a readable ink. */
internal enum class SugarCandy(val start: Color, val end: Color, val ink: Color) {
    Think(Color(0xFFA9B4C8), Color(0xFF566079), Color(0xFF3F475A)),
    Tool(Color(0xFF46DBFF), Color(0xFF1673FF), Color(0xFF0F5FD6)),
    Command(Color(0xFFFFAD69), Color(0xFFBC491B), Color(0xFF843617)),
    Search(Color(0xFFD2B6FF), Color(0xFF7A55F5), Color(0xFF5B3BC9)),
    Context(Color(0xFFFFE68A), Color(0xFFF29A1F), Color(0xFF865D20)),
    File(Color(0xFF7DF2D6), Color(0xFF0FAE9E), Color(0xFF0B7F73)),
    Confirm(Color(0xFFFFC0A6), Color(0xFFFF6A55), Color(0xFFA63F30)),
    Done(Color(0xFF9CF7C6), Color(0xFF1DBF84), Color(0xFF3E7655));

    val brush: Brush get() = Brush.linearGradient(listOf(start, end))
    val softBrush: Brush get() = Brush.linearGradient(listOf(lerp(Color.White, start, .30f), lerp(Color.White, end, .16f)))
    val edge: Color get() = lerp(Color.White, end, .28f)
}

/** The main action gradient taken from the mascot body. */
internal val SugarMainBrush = Brush.linearGradient(listOf(Color(0xFF46DBFF), Color(0xFF2BA8FF), Color(0xFF1673FF)))

/** A pale capsule tinted with [candy]'s gradient and a thin edge, so each control reads as its function. */
internal fun Modifier.candyCapsule(candy: SugarCandy, shape: Shape): Modifier =
    background(candy.softBrush, shape).border(1.dp, candy.edge, shape)

/** The rounded-triangle function candy with its glass highlight. */
@Composable
internal fun SugarCandyMark(candy: SugarCandy, size: Dp = 14.dp, modifier: Modifier = Modifier, glyph: Int? = null) {
    androidx.compose.foundation.layout.Box(modifier.size(size).drawWithCache {
        val unit = this.size.width / 24f
        val shape = Path().apply {
            moveTo(9f * unit, 6.3f * unit)
            lineTo(3.8f * unit, 15.1f * unit)
            cubicTo(1.8f * unit, 18.6f * unit, 2.8f * unit, 20.3f * unit, 6.8f * unit, 20.3f * unit)
            lineTo(17.2f * unit, 20.3f * unit)
            cubicTo(21.2f * unit, 20.3f * unit, 22.2f * unit, 18.6f * unit, 20.2f * unit, 15.1f * unit)
            lineTo(15f * unit, 6.3f * unit)
            cubicTo(13f * unit, 2.8f * unit, 11f * unit, 2.8f * unit, 9f * unit, 6.3f * unit)
            close()
        }
        val brush = Brush.linearGradient(listOf(candy.start, candy.end),
            start = Offset(this.size.width * .2f, 0f), end = Offset(this.size.width * .8f, this.size.height))
        onDrawBehind {
            drawPath(shape, brush)
            if (glyph == null) drawLine(Color.White.copy(alpha = .75f), Offset(7.4f * unit, 14.5f * unit),
                Offset(10.6f * unit, 8.5f * unit), strokeWidth = 1.6f * unit, cap = StrokeCap.Round)
        }
    }, contentAlignment = Alignment.Center) {
        if (glyph != null) DIcon(glyph, Modifier.align(Alignment.Center).padding(top = size * .13f),
            size = size * .48f, tint = Color.White)
    }
}
