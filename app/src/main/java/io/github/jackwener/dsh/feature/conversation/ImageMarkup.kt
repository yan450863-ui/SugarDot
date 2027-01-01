package io.github.jackwener.dsh.feature.conversation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import io.github.jackwener.dsh.R
import kotlin.math.*

internal enum class ImageTool(val label: Int) {
    Browse(R.string.mark_browse), Pen(R.string.mark_pen), Oval(R.string.mark_oval), Arrow(R.string.mark_arrow),
    Box(R.string.mark_box), Label(R.string.sugar_photo_text), Region(R.string.mark_region), Compare(R.string.mark_compare)
}

/** Marks are normalized to the image, independent of the screen, orientation and letterboxing. */
internal data class ImageMark(val tool: ImageTool, val from: Offset, val to: Offset, val color: Int,
    val text: String = "", val ink: PhotoInk? = null) {
    val bounds get() = Rect(min(from.x, to.x), min(from.y, to.y), max(from.x, to.x), max(from.y, to.y))
}

internal fun imageBounds(viewport: Size, width: Int, height: Int): Rect {
    val scale = min(viewport.width / width, viewport.height / height)
    val left = (viewport.width - width * scale) / 2f
    val top = (viewport.height - height * scale) / 2f
    return Rect(left, top, left + width * scale, top + height * scale)
}

internal fun Rect.imagePoint(p: Offset) = Offset(((p.x - left) / width).coerceIn(0f, 1f), ((p.y - top) / height).coerceIn(0f, 1f))

// A uniform scale keeps the pen round on both landscape and portrait images.
internal fun Rect.penPoint(point: Offset) = (point - topLeft) / minDimension

internal fun drawImageMark(canvas: Canvas, area: Rect, mark: ImageMark) {
    val x = area.left + mark.from.x * area.width
    val y = area.top + mark.from.y * area.height
    val endX = area.left + mark.to.x * area.width
    val endY = area.top + mark.to.y * area.height
    val weight = (min(area.width, area.height) * .007f).coerceAtLeast(1f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = mark.color; strokeWidth = weight; strokeCap = Paint.Cap.ROUND; style = Paint.Style.STROKE
    }
    val rect = RectF(min(x, endX), min(y, endY), max(x, endX), max(y, endY))
    canvas.save()
    canvas.clipRect(area.left, area.top, area.right, area.bottom)
    when (mark.tool) {
        ImageTool.Pen -> {
            canvas.translate(area.left, area.top)
            canvas.scale(area.minDimension, area.minDimension)
            mark.ink?.draw(canvas)
        }
        ImageTool.Arrow -> {
            canvas.drawLine(x, y, endX, endY, paint)
            val angle = atan2(endY - y, endX - x)
            val head = min(weight * 5f, hypot(endX - x, endY - y) * .5f)
            for (a in listOf(angle - .53f, angle + .53f))
                canvas.drawLine(endX, endY, endX - cos(a) * head, endY - sin(a) * head, paint)
        }
        ImageTool.Box -> canvas.drawRoundRect(rect, weight, weight, paint)
        ImageTool.Oval -> canvas.drawOval(rect, paint)
        ImageTool.Label -> {
            paint.textSize = weight * 7f
            paint.isFakeBoldText = true
            val maxWidth = area.width * .96f
            if (paint.measureText(mark.text) > maxWidth) paint.textSize *= maxWidth / paint.measureText(mark.text)
            val left = x.coerceAtMost(area.right - paint.measureText(mark.text) - weight).coerceAtLeast(area.left)
            val baseline = (y - paint.ascent()).coerceAtMost(area.bottom - paint.descent())
            paint.strokeWidth = weight * .7f
            paint.color = if (mark.color == -1) 0xff222222.toInt() else -1
            canvas.drawText(mark.text, left, baseline, paint)
            paint.color = mark.color; paint.style = Paint.Style.FILL
            canvas.drawText(mark.text, left, baseline, paint)
        }
        ImageTool.Region -> {
            paint.style = Paint.Style.FILL; paint.color = 0x66000000
            canvas.drawRect(area.left, area.top, area.right, rect.top, paint)
            canvas.drawRect(area.left, rect.bottom, area.right, area.bottom, paint)
            canvas.drawRect(area.left, rect.top, rect.left, rect.bottom, paint)
            canvas.drawRect(rect.right, rect.top, area.right, rect.bottom, paint)
            paint.style = Paint.Style.STROKE; paint.color = 0xff5ac8fa.toInt()
            canvas.drawRect(rect, paint)
        }
        else -> Unit
    }
    canvas.restore()
}

internal fun markedBitmap(source: Bitmap, marks: List<ImageMark>, crop: Rect?): Bitmap {
    val w = source.width
    val h = source.height
    val x = ((crop?.left ?: 0f) * w).toInt().coerceIn(0, w - 1)
    val y = ((crop?.top ?: 0f) * h).toInt().coerceIn(0, h - 1)
    val right = ceil((crop?.right ?: 1f) * w).toInt().coerceIn(x + 1, w)
    val bottom = ceil((crop?.bottom ?: 1f) * h).toInt().coerceIn(y + 1, h)
    val output = Bitmap.createBitmap(right - x, bottom - y, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(output)
    canvas.translate(-x.toFloat(), -y.toFloat())
    canvas.drawBitmap(source, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), null)
    val area = Rect(0f, 0f, w.toFloat(), h.toFloat())
    marks.forEach { drawImageMark(canvas, area, it) }
    return output
}
