package io.github.jackwener.dsh.core.designsystem

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser

internal enum class CrystalGlyph(val accent: Color) {
    Layers(Color(0xFF2674EE)), Usage(Color(0xFF039674)),
    Modules(Color(0xFF8851E8)), Shield(Color(0xFFDF7518)),
}

// The parent supplies the accessible name. Cache the artwork at its rendered size.
@Composable
internal fun CrystalIcon(glyph: CrystalGlyph, modifier: Modifier) {
    val dark = Dsh.colors.isDark
    Spacer(modifier.drawWithCache {
        val unit = size.minDimension / 24f
        fun path(data: String) = PathParser().parsePathString(data).toPath()
        val parts = when (glyph) {
            CrystalGlyph.Layers -> listOf(
                path("M2 15.8 12 11l10 4.8-10 5.4Z") to if (dark) Color(0xFF518DFF) else Color(0xFF143CAA),
                path("M2 11.7 12 7l10 4.7L12 17Z") to if (dark) Color(0xFF72B6FF) else Color(0xFF246BED),
                path("M2 7.5 12 2.4l10 5.1-10 5.3Z") to Color(0xFF5CD9FF),
                path("M12 12.8v-10.4L22 7.5Z") to Color(0xFF3997FC),
            )
            CrystalGlyph.Usage -> {
                val mid = if (dark) Color(0xFF65E3BA) else Color(0xFF00A780)
                listOf(
                    path("M10 3.1a9 9 0 1 0 10.9 11H15a4 4 0 1 1-5-5Z") to if (dark) Color(0xFF2BBD94) else Color(0xFF006548),
                    path("M10 3.1v6A4 4 0 0 0 8.9 15L5 18A9 9 0 0 1 10 3.1Z") to mid,
                    path("M14 2.9a8.8 8.8 0 0 1 7.1 7.1H14Z") to if (dark) Color(0xFFA0FFE1) else Color(0xFF43D9AB),
                    path("M14 2.9l7.1 7.1H14Z") to mid,
                )
            }
            CrystalGlyph.Modules -> {
                val mid = if (dark) Color(0xFFBC99FF) else Color(0xFF8350ED)
                listOf(
                    path("M5 3h3q2.5 0 2.5 2.5v3Q10.5 11 8 11H5q-2.5 0-2.5-2.5v-3Q2.5 3 5 3Z") to mid,
                    path("M5 13h3q2.5 0 2.5 2.5v3Q10.5 21 8 21H5q-2.5 0-2.5-2.5v-3Q2.5 13 5 13Z") to if (dark) Color(0xFF9166F5) else Color(0xFF5130B5),
                    path("M15.2 13h3q2.5 0 2.5 2.5v3Q20.7 21 18.2 21h-3q-2.5 0-2.5-2.5v-3Q12.7 13 15.2 13Z") to mid,
                    path("M17 1.7 22 6.7 17 11.7 12 6.7Z") to if (dark) Color(0xFFEAD2FF) else Color(0xFFBA91FF),
                    path("M12 6.7h10l-5 5Z") to mid,
                )
            }
            CrystalGlyph.Shield -> listOf(
                path("M12 2.5 20 6v5q0 6.5-8 10.5Q4 17.5 4 11V6z") to if (dark) Color(0xFFFF973D) else Color(0xFFEF7921),
                path("M12 2.5v19Q4 17.5 4 11V6Z") to if (dark) Color(0xFFFFC570) else Color(0xFFFFB647),
                path("M12 21.5Q20 17.5 20 11V6l-8 10Z") to if (dark) Color(0xFFDA6A26) else Color(0xFFB7470A),
            )
        }
        val check = if (glyph == CrystalGlyph.Shield) path("m8.5 11.7 2.4 2.4 4.9-5") else null
        val stroke = Stroke(2.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        onDrawBehind {
            scale(unit, pivot = Offset.Zero) {
                for ((shape, color) in parts) drawPath(shape, color)
                if (check != null) drawPath(check, Color.White, style = stroke)
            }
        }
    })
}

internal fun DshColors.categoryFace(tone: Color, end: Boolean): Color = when {
    isDark -> lerp(bgLayer1, tone, if (end) .15f else .06f)
    else -> lerp(bgLayer1, tone, if (end) .14f else .04f)
}

internal fun Modifier.crystalSurface(colors: DshColors, tone: Color, startTone: Color = tone) = drawWithCache {
    val w = size.width
    val h = size.height
    val face = Brush.linearGradient(listOf(colors.categoryFace(startTone, false), colors.categoryFace(tone, true)))
    val facet = Path().apply {
        moveTo(.55f * w, h); lineTo(.8f * w, .52f * h); lineTo(w, .35f * h); lineTo(w, h); close()
    }
    val edge = Path().apply { moveTo(.8f * w, .52f * h); lineTo(w, .35f * h); lineTo(w, h); close() }
    val glint = Path().apply { moveTo(.55f * w, h); lineTo(.8f * w, .52f * h); lineTo(.85f * w, h); close() }
    val shade = Brush.linearGradient(listOf(tone.copy(0f), tone.copy(.18f)), Offset(.55f * w, .35f * h), Offset(w, h))
    onDrawBehind {
        drawRect(face)
        drawPath(facet, shade)
        drawPath(edge, tone.copy(.13f))
        drawPath(glint, Color.White.copy(if (colors.isDark) .06f else .28f))
    }
}
