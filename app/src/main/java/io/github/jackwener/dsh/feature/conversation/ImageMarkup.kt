package io.github.jackwener.dsh.feature.conversation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import io.github.jackwener.dsh.R
import kotlin.math.*

internal enum class ImageTool(val label: Int) {
    Browse(R.string.mark_browse), Pen(R.string.mark_pen), Oval(R.string.mark_oval), Arrow(R.string.mark_arrow),
    Box(R.string.mark_box), Label(R.string.sugar_photo_text), Region(R.string.mark_region), Compare(R.string.mark_compare),
    Erase(R.string.mark_erase), Line(R.string.mark_line), Triangle(R.string.mark_triangle), Diamond(R.string.mark_diamond),
    Star(R.string.mark_star), Heart(R.string.mark_heart)
}

internal val markShapes = listOf(ImageTool.Line, ImageTool.Arrow, ImageTool.Box, ImageTool.Oval,
    ImageTool.Triangle, ImageTool.Diamond, ImageTool.Star, ImageTool.Heart)

/** Marks are normalized to the image, independent of the screen, orientation and letterboxing. */
internal data class ImageMark(val tool: ImageTool, val from: Offset, val to: Offset, val color: Int,
    val text: String = "", val ink: PhotoInk? = null, val width: Float = .007f) {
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

// Erasing only affects this layer, even when the source is a photograph.
internal fun drawImageMarks(canvas: Canvas, area: Rect, marks: List<ImageMark>, pending: ImageMark? = null) {
    val erase = pending?.tool == ImageTool.Erase || marks.any { it.tool == ImageTool.Erase }
    if (erase) canvas.saveLayer(area.left, area.top, area.right, area.bottom, null)
    marks.forEach { drawImageMark(canvas, area, it) }
    pending?.let { drawImageMark(canvas, area, it) }
    if (erase) canvas.restore()
}

internal fun drawImageMark(canvas: Canvas, area: Rect, mark: ImageMark) {
    val x = area.left + mark.from.x * area.width
    val y = area.top + mark.from.y * area.height
    val endX = area.left + mark.to.x * area.width
    val endY = area.top + mark.to.y * area.height
    val weight = (area.minDimension * mark.width).coerceAtLeast(1f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = mark.color; strokeWidth = weight; strokeCap = Paint.Cap.ROUND; style = Paint.Style.STROKE
    }
    val rect = RectF(min(x, endX), min(y, endY), max(x, endX), max(y, endY))
    canvas.save()
    canvas.clipRect(area.left, area.top, area.right, area.bottom)
    when (mark.tool) {
        ImageTool.Pen, ImageTool.Erase -> {
            canvas.translate(area.left, area.top)
            canvas.scale(area.minDimension, area.minDimension)
            mark.ink?.draw(canvas)
        }
        ImageTool.Line -> canvas.drawLine(x, y, endX, endY, paint)
        ImageTool.Arrow -> {
            canvas.drawLine(x, y, endX, endY, paint)
            val angle = atan2(endY - y, endX - x)
            val head = min(weight * 5f, hypot(endX - x, endY - y) * .5f)
            for (a in listOf(angle - .53f, angle + .53f))
                canvas.drawLine(endX, endY, endX - cos(a) * head, endY - sin(a) * head, paint)
        }
        ImageTool.Box -> canvas.drawRoundRect(rect, weight, weight, paint)
        ImageTool.Oval -> canvas.drawOval(rect, paint)
        ImageTool.Triangle, ImageTool.Diamond, ImageTool.Star, ImageTool.Heart -> {
            val path = Path()
            fun px(u: Float) = rect.left + rect.width() * u
            fun py(v: Float) = rect.top + rect.height() * v
            when (mark.tool) {
                ImageTool.Heart -> {
                    path.moveTo(px(.5f), py(.22f))
                    path.cubicTo(px(.22f), py(-.2f), px(-.2f), py(.2f), px(.12f), py(.63f))
                    path.lineTo(px(.5f), rect.bottom)
                    path.lineTo(px(.88f), py(.63f))
                    path.cubicTo(px(1.2f), py(.2f), px(.78f), py(-.2f), px(.5f), py(.22f))
                }
                ImageTool.Star -> {
                    path.moveTo(px(.5f), rect.top)
                    for (i in 1..9) {
                        val angle = i * PI / 5
                        val r = if (i % 2 == 0) .5f else .24f
                        path.lineTo(px(.5f + sin(angle).toFloat() * r), py(.5f - cos(angle).toFloat() * r))
                    }
                }
                else -> {
                    path.moveTo(px(.5f), rect.top)
                    val sideY = if (mark.tool == ImageTool.Triangle) rect.bottom else py(.5f)
                    path.lineTo(rect.right, sideY)
                    path.lineTo(px(.5f), rect.bottom)
                    path.lineTo(rect.left, sideY)
                }
            }
            path.close()
            paint.strokeJoin = Paint.Join.ROUND
            canvas.drawPath(path, paint)
        }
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
    drawImageMarks(canvas, area, marks)
    return output
}
