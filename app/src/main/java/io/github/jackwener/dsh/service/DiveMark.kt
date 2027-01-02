package io.github.jackwener.dsh.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as Area
import io.github.jackwener.dsh.feature.conversation.ImageMark
import io.github.jackwener.dsh.feature.conversation.ImageTool
import io.github.jackwener.dsh.feature.conversation.drawImageMark
import kotlinx.coroutines.CompletableDeferred

/** Bounds stay in physical display pixels until the overlay is laid out. */
internal class DiveMark(
    context: Context, val session: String, val window: Int, private val kind: String,
    private val target: Rect,
) : View(context) {
    val dismissed = CompletableDeferred<Boolean>()
    val nearTop = target.top < 120 * resources.displayMetrics.density

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        alpha = 0f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animate().alpha(1f).setDuration(140).start()
    }

    override fun onDraw(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val area = Area(0f, 0f, width.toFloat(), height.toFloat())
        val origin = IntArray(2)
        getLocationOnScreen(origin)
        val center = Offset(target.exactCenterX() - origin[0], target.exactCenterY() - origin[1])
        val radius = if (kind == "point") 8f else 22f
        val half = if (kind == "point") Offset(radius * density, radius * density)
            else Offset(maxOf(radius * density, target.width() * .55f + density * 5),
                maxOf(radius * density, target.height() * .58f + density * 5))
        val arrow = kind == "arrow"
        val offset = Offset(if (center.x < width / 2) 56f else -56f, if (center.y < height / 2) 56f else -56f) * density
        fun unit(p: Offset) = Offset(p.x / width, p.y / height)
        val tool = when (kind) {
            "arrow" -> ImageTool.Arrow
            "box" -> ImageTool.Box
            else -> ImageTool.Oval
        }
        val mark = ImageMark(tool, unit(if (arrow) center + offset else center - half),
            unit(if (arrow) center else center + half), 0xFF1679F0.toInt(), width = 3f * density / area.minDimension)
        drawImageMark(canvas, area, mark.copy(color = Color.WHITE, width = mark.width * 1.7f))
        drawImageMark(canvas, area, mark)
    }
}
