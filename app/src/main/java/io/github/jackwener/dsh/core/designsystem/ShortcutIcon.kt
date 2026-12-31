package io.github.jackwener.dsh.core.designsystem

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser

internal enum class ShortcutGlyph(val path: String) {
    Layers("M12 2.5 22 8 12 13.5 2 8Z M2 12.2 12 17.7 22 12.2 M2 16.4 12 21.9 22 16.4"),
    Usage("M10 3.1A9 9 0 1 0 20.9 14H10Z M14 2.5V10H21.5A9 9 0 0 0 14 2.5Z"),
    Modules("M5 3H8Q10 3 10 5V8Q10 10 8 10H5Q3 10 3 8V5Q3 3 5 3Z M16 3H19Q21 3 21 5V8Q21 10 19 10H16Q14 10 14 8V5Q14 3 16 3Z M5 14H8Q10 14 10 16V19Q10 21 8 21H5Q3 21 3 19V16Q3 14 5 14Z M14 17.5H21 M17.5 14V21"),
    Shield("M12 2 20.5 5.5V11Q20.5 18 12 22 3.5 18 3.5 11V5.5Z M8.5 11.7 11 14.2 15.8 9.4"),
}

@Composable
internal fun ShortcutIcon(glyph: ShortcutGlyph, tint: Color, modifier: Modifier) {
    Spacer(modifier.drawWithCache {
        val unit = size.minDimension / 24f
        val outline = PathParser().parsePathString(glyph.path).toPath()
        val stroke = Stroke(1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        onDrawBehind {
            scale(unit, pivot = Offset.Zero) { drawPath(outline, tint, style = stroke) }
        }
    })
}
