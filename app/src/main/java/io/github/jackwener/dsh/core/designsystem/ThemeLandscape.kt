package io.github.jackwener.dsh.core.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

// The 500 × 136 lake from the controls preview. Parse the original paths once.
private fun scenePath(data: String) = PathParser().parsePathString(data).toPath()
private val fir = scenePath("M0 0l-4 13 2-1-5 10 4-1-7 12 9-2v5h2v-5l9 2-7-12 4 1-5-10 2 1Z")
private val grove = scenePath("M0 18l3-7 1 1 3-12 2 9 1-1 2 6 4-11 2 6 1-2 3 10 3-7 3 6 3-10 2 4 2-4 3 8 4-11 3 12 3-6 2 9v6H0Z")
private val spark = scenePath("M0-3Q0 0 3 0 0 0 0 3 0 0-3 0 0 0 0-3")
private val clouds = scenePath("M25 33q27-1 33-5 10-7 18-3 16-12 28 2 14-3 21 2l33 4Zm337 9 34-4q9-7 21-4 12-11 26 1 8-2 17 3l36 4Z")
private val birds = scenePath("M181 29q5-1 8 3 2-5 7-6m11 14q4-1 7 2 1-4 5-5m-3-18q3-1 5 2 2-3 5-4")
private val crescent = scenePath("M320 28a22 22 0 1 0 16 33 22 22 0 0 1-16-33")
private val stars = scenePath("M26 18h.1m51-3h.1m17 16h.1m54 2h.1m40-12h.1m12 25h.1m48-21h.1m19 32h.1m21-20h.1m60-18h.1m33 26h.1m12-33h.1m43 19h.1m39 7h.1")
private val peaks = scenePath("M0 94V57l87 14 40-28 8 3 11-6 58 38 33-17 19 8 17-8 27 15 15-2 45-17 11 2 46-22 23 21 60-6v49Z")
private val snow = scenePath("m108 56 19-13 8 3 11-6 36 24-35-16 8 9-28-9Zm267 1 42-20 17 16-18-9-7 7-5-1Z")
private val ridge = scenePath("M0 32l39 20 17-3 20 13 15-2 98 28 30-7 43 9 25 1 62-22 19 2 45-14 19 4 68-29v75H0Z")
private val rock = scenePath("M0 62q51-2 81 13l49 6 30 10 80 6 69-1 50-11 63-5 78-12v43H0Z")
private val lake = scenePath("M0 98h500v38H0Z")
private val mist = scenePath("M163 102h112m9 0h21m47 3h53m-230 6h84m-25 11h30m-70 9h27m109-8h38")
private val reflection = scenePath("M293 101h35m-21 4h36m-47 4h24m-6 4h13m-34 4h22m-8 5h16m-11 6h10")
private val shore = scenePath("M0 70q58 8 103 22l120 13-108 6L0 123Zm500 2-56 15-99 12 155 5Z")
private val pines = scenePath("m0 86 83 26 44 4 31 10 77 10H0Zm500 14-35 7-26 13-77 16h138Z")

@Composable
internal fun Modifier.themeLandscape(colors: DshColors, motion: Boolean): Modifier {
    val phase = animateFloatAsState(if (colors.isDark) 1f else 0f,
        tween(if (motion) 480 else 0), label = "theme landscape")
    return drawBehind {
        val sx = size.width / 500f
        val sy = size.height / 136f
        val sunX = (center.x - 24.dp.toPx()) / sx
        val surface = colors.bgLayer1
        clipRect {
            scale(if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, 1f, center) {
                scale(sx, sy, Offset.Zero) {
                    drawLandscape(phase.value, sunX, sy / sx)
                }
                val clear = surface.copy(alpha = 0f)
                drawRect(Brush.horizontalGradient(
                    0f to surface, .16f to surface.copy(alpha = .88f), .36f to clear,
                    .66f to clear, .9f to surface.copy(alpha = .88f), 1f to surface))
            }
        }
    }
}

private fun DrawScope.drawLandscape(t: Float, sunX: Float, aspect: Float) {
    fun shade(day: Long, night: Long) = lerp(Color(day), Color(night), t)
    val haze = shade(0xFFFFEED3, 0xFFA39BDB)
    val sun = Offset(sunX, 49f)
    drawRect(Brush.verticalGradient(listOf(shade(0xFF91C9FB, 0xFF17295C), haze), endY = 109f),
        size = androidx.compose.ui.geometry.Size(500f, 136f))
    // Keep both discs round as the lake expands across the row.
    scale(aspect, 1f, sun) {
        drawCircle(Brush.radialGradient(listOf(Color.White.copy(.5f - .3f*t), Color.White.copy(0f)), sun, 67f), 67f, sun)
        if (t < 1f) drawCircle(Color(0xFFFFF7D1), 21f * (1f - .2f*t), sun + Offset(0f, 29f*t), alpha = 1f-t)
        if (t > 0f) scale(.8f + .2f*t, sun) {
            translate(sunX - 315f, 29f*(1f-t)) { drawPath(crescent, Color(0xFFF8FAFF), t) }
        }
    }
    if (t < 1f) translate(0f, 29f*t) {
        drawPath(clouds, Color.White, .48f * (1f-t))
        translate(sunX - 264f, 0f) {
            drawPath(birds, Color(0xFF36669D), 1f-t, style = Stroke(1.6f, cap = StrokeCap.Round))
        }
    }
    if (t > 0f) translate(0f, 29f*(1f-t)) {
        drawPath(stars, Color.White, t, style = Stroke(2.1f, cap = StrokeCap.Round))
        fun star(x: Float, y: Float) = translate(x, y) { drawPath(spark, Color.White, t) }
        star(61f, 37f); star(119f, 14f); star(175f, 38f)
        star(270f, 16f); star(351f, 35f); star(457f, 20f)
    }
    drawPath(peaks, shade(0xFFACCDF1, 0xFF6B79B7))
    drawPath(snow, shade(0xFFEBF7FF, 0xFFA2B0DF), .7f)
    drawPath(ridge, shade(0xFF76AAE3, 0xFF45579A))
    drawPath(rock, shade(0xFF4985CA, 0xFF303E7D))
    drawPath(lake, Brush.verticalGradient(listOf(haze, shade(0xFF91C3F2, 0xFF475F9D)), 98f, 136f))
    drawPath(mist, shade(0xFFFFFFFF, 0xFFCFCBFB), .5f, style = Stroke(1f))
    translate(sunX - 315f, 0f) { drawPath(reflection, shade(0xFFFFF3C6, 0xFFC2CEFF), style = Stroke(2f)) }
    val far = shade(0xFF2D63A8, 0xFF1B2E62)
    val near = shade(0xFF194984, 0xFF101F46)
    fun trees(path: Path, ink: Color, x: Float, y: Float, zoom: Float = 1f) =
        translate(x, y) { scale(zoom, Offset.Zero) { drawPath(path, ink) } }
    drawPath(shore, far)
    trees(grove, far, 72f, 82f, .7f); trees(grove, far, 108f, 89f, .6f)
    trees(grove, far, 415f, 79f, .8f); trees(grove, far, 453f, 66f)
    trees(fir, far, 51f, 56f); trees(fir, far, 70f, 66f); trees(fir, far, 486f, 46f)
    drawPath(pines, near)
    trees(fir, near, 10f, 25f, 2.15f); trees(fir, near, 36f, 54f, 1.62f)
    trees(fir, near, 59f, 75f, 1.2f); trees(fir, near, 82f, 83f)
    trees(grove, near, 92f, 100f); trees(grove, near, 130f, 108f)
    trees(fir, near, 491f, 48f, 1.86f); trees(fir, near, 465f, 71f, 1.35f)
    trees(fir, near, 439f, 91f); trees(grove, near, 405f, 112f)
}
