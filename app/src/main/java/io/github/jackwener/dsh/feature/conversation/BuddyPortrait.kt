package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.*
import kotlin.math.sin

@Composable
internal fun BuddyPortrait(style: BuddyStyle, modifier: Modifier, active: Boolean = false) {
    val clock = if (active) {
        rememberInfiniteTransition(label = "buddy").animateFloat(0f, 1f,
            infiniteRepeatable(tween(3500 + style.role.ordinal * 137, easing = LinearEasing)), label = "breath")
    } else null
    Canvas(modifier) {
        val phase = clock?.value ?: 0f
        val wave = sin(phase * 6.283185f)
        val nod = style.role.ordinal % 2 == 0
        scale(size.minDimension / 48f, pivot = Offset.Zero) {
            translate(top = if (nod) 0f else -1.5f * wave) {
                rotate(if (nod) wave * 6f else wave * -3f, Offset(24f, 39f)) {
                    buddyBody(style.role.palette)
                    buddyHat(style.hat)
                    buddyFace(style.face, phase in .92f.. .957f)
                }
            }
        }
    }
}

private fun DrawScope.buddyBody(palette: SugarMascotPalette) {
    val shape = Path().apply {
        moveTo(18f, 12f)
        quadraticTo(24f, 3f, 30f, 12f)
        lineTo(43f, 33f)
        quadraticTo(48f, 43f, 37f, 43f)
        lineTo(11f, 43f)
        quadraticTo(0f, 43f, 5f, 33f)
        close()
    }
    translate(top = 1.5f) { drawPath(shape, palette.deep.copy(alpha = .17f)) }
    drawPath(shape, Brush.verticalGradient(listOf(palette.top, palette.light, palette.middle, palette.deep), 8f, 45f))
    clipPath(shape) {
        drawCircle(Color.White.copy(alpha = .48f), 13f, Offset(24f, 4f))
        drawCircle(palette.glint, 11f, Offset(43f, 46f))
        drawCircle(palette.top.copy(alpha = .68f), 10f, Offset(5f, 45f))
        drawLine(Color.White, Offset(18f, 15f), Offset(21f, 12f), 2f, StrokeCap.Round)
    }
    drawPath(shape, Color.White.copy(alpha = .88f), style = Stroke(1.2f))
}

private fun DrawScope.buddyHat(hat: BuddyHat) {
    when (hat) {
        BuddyHat.None -> Unit
        BuddyHat.Sprout -> drawPath(Path().apply {
            moveTo(24f, 11f); quadraticTo(16f, 11f, 15f, 4f); quadraticTo(23f, 3f, 24f, 11f)
            quadraticTo(25f, 2f, 34f, 3f); quadraticTo(33f, 11f, 24f, 11f)
        }, Color(0xff20b879))
        BuddyHat.Bow -> {
            for (side in listOf(19f, 29f)) drawCircle(Color(0xffef447a), 4.5f, Offset(side, 10f))
            drawCircle(Color(0xffffb5c8), 3f, Offset(24f, 10f))
        }
        BuddyHat.Crown -> drawPath(Path().apply {
            moveTo(17f, 12f); lineTo(15f, 4f); lineTo(20f, 7f); lineTo(24f, 2f)
            lineTo(28f, 7f); lineTo(33f, 4f); lineTo(31f, 12f); close()
        }, Brush.verticalGradient(listOf(Color(0xffffed84), Color(0xffdb7914)), 2f, 12f))
        BuddyHat.Ears -> for (side in listOf(15f, 33f)) {
            drawCircle(Color(0xff604472), 5.5f, Offset(side, 13f))
            drawCircle(Color(0xffffbacc), 3f, Offset(side, 13f))
        }
        BuddyHat.Flower -> {
            repeat(5) { petal -> rotate(72f * petal, Offset(31f, 13f)) {
                drawCircle(Color(0xffff7db3), 2.8f, Offset(31f, 9.3f))
            } }
            drawCircle(Color(0xffffeb81), 2.7f, Offset(31f, 13f))
        }
    }
}

private fun DrawScope.buddyFace(face: BuddyFace, blink: Boolean) {
    val ink = Color(0xff282444)
    if (face == BuddyFace.Glasses || face == BuddyFace.Shades) {
        drawLine(ink, Offset(22f, 29f), Offset(26f, 29f), 2f)
    }
    for (side in listOf(-1f, 1f)) {
        val eye = Offset(24f + side * 6.5f, 29f)
        val cheek = Offset(24f + side * 11f, 33f)
        when (face) {
            BuddyFace.Plain -> Unit
            BuddyFace.Glasses -> {
                drawCircle(Color.White.copy(alpha = .62f), 5.3f, eye)
                drawCircle(ink, 5.3f, eye, style = Stroke(1.7f))
            }
            BuddyFace.Shades -> {
                drawCircle(ink, 5.5f, eye)
                drawLine(Color.White, eye - Offset(3f, 0f), eye - Offset(0f, 3f), 1.1f)
                continue
            }
            BuddyFace.Blush -> drawLine(Color(0xffff92aa), cheek - Offset(1.5f, 0f), cheek + Offset(1.5f, 0f), 3f, StrokeCap.Round)
            BuddyFace.Stars -> repeat(3) { ray -> rotate(60f * ray, cheek) {
                drawLine(Color(0xffffed83), cheek - Offset(0f, 3f), cheek + Offset(0f, 3f), 1.6f)
            } }
        }
        val extent = if (blink) Offset(1.5f, 0f) else Offset(0f, 1.3f)
        drawLine(ink, eye - extent, eye + extent, if (blink) 1.4f else 2.8f, StrokeCap.Round)
    }
    drawPath(Path().apply { moveTo(22f, 34f); quadraticTo(24f, 37f, 26f, 34f) }, ink, style = Stroke(1.6f, cap = StrokeCap.Round))
}
