package io.github.jackwener.dsh.feature.conversation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntRect
import kotlin.math.ceil
import kotlin.math.roundToInt

internal enum class PhotoTool { Crop, Draw, Mosaic, Text }

internal sealed interface PhotoEdit {
    data class Crop(val bounds: IntRect) : PhotoEdit
    sealed interface Mark : PhotoEdit {
        fun draw(canvas: Canvas)
    }
}

internal sealed interface PhotoStroke : PhotoEdit.Mark {
    fun extend(point: Offset)
}

internal class PhotoInk(start: Offset, width: Float, inkColor: Int = Color.rgb(236, 64, 51), erase: Boolean = false) : PhotoStroke {
    private val path = Path().apply { moveTo(start.x, start.y) }
    private val first = start
    private var hasLine = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = inkColor
        if (erase) xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun extend(point: Offset) {
        if (!hasLine && point == first) return
        path.lineTo(point.x, point.y)
        hasLine = true
    }

    override fun draw(canvas: Canvas) {
        if (hasLine) canvas.drawPath(path, paint)
        else canvas.drawCircle(first.x, first.y, paint.strokeWidth / 2f, Paint(paint).apply { style = Paint.Style.FILL })
    }
}

internal class PhotoMosaic(
    private val source: Bitmap,
    start: Offset,
    private val block: Int,
) : PhotoStroke {
    private val columns = (source.width - 1) / block + 1
    private val rows = (source.height - 1) / block + 1
    private val cells = mutableMapOf<Int, Int>()
    private var last = start
    init { stamp(start) }

    override fun extend(point: Offset) {
        val delta = point - last
        val steps = ceil(delta.getDistance() / (block / 2f)).toInt().coerceAtLeast(1)
        for (step in 1..steps) stamp(last + delta * (step.toFloat() / steps))
        last = point
    }

    private fun stamp(point: Offset) {
        val centerX = (point.x / block).toInt().coerceIn(0, columns - 1)
        val centerY = (point.y / block).toInt().coerceIn(0, rows - 1)
        for (y in maxOf(0, centerY - 1)..minOf(rows - 1, centerY + 1)) {
            for (x in maxOf(0, centerX - 1)..minOf(columns - 1, centerX + 1)) {
                cells.getOrPut(y * columns + x) { sampleColor(x * block, y * block) }
            }
        }
    }

    private fun sampleColor(left: Int, top: Int): Int {
        val width = minOf(block, source.width - left)
        val height = minOf(block, source.height - top)
        var red = 0
        var green = 0
        var blue = 0
        for (y in 0 until 4) {
            for (x in 0 until 4) {
                val pixel = source.getPixel(left + (2 * x + 1) * width / 8, top + (2 * y + 1) * height / 8)
                red += Color.red(pixel)
                green += Color.green(pixel)
                blue += Color.blue(pixel)
            }
        }
        return Color.rgb(red / 16, green / 16, blue / 16)
    }

    override fun draw(canvas: Canvas) {
        val paint = Paint()
        for ((cell, color) in cells) {
            val left = cell % columns * block
            val top = cell / columns * block
            paint.color = color
            canvas.drawRect(
                left.toFloat(), top.toFloat(),
                minOf(left + block, source.width).toFloat(), minOf(top + block, source.height).toFloat(), paint,
            )
        }
    }
}

internal class PhotoCaption(
    private val text: String,
    private val anchor: Offset,
    private val bounds: IntRect,
    val size: Float,
) : PhotoEdit.Mark {
    private val padding = minOf(size * .25f, bounds.width * .1f)
    private val layout: StaticLayout
    private val background: RectF
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD91B1B1B.toInt() }

    init {
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = size
        }
        val desired = ceil(Layout.getDesiredWidth(text, textPaint)).toInt()
        val available = (bounds.width - padding * 2).toInt().coerceAtLeast(1)
        val width = desired.coerceIn(1, available)
        val maxLines = ((bounds.height - padding * 2) / textPaint.fontSpacing).toInt().coerceAtLeast(1)
        layout = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, width)
            .setIncludePad(false)
            .setMaxLines(maxLines)
            .setEllipsize(android.text.TextUtils.TruncateAt.END)
            .build()
        val boxWidth = width + padding * 2
        val boxHeight = layout.height + padding * 2
        val left = anchor.x.coerceIn(bounds.left.toFloat(), (bounds.right - boxWidth).coerceAtLeast(bounds.left.toFloat()))
        val top = anchor.y.coerceIn(bounds.top.toFloat(), (bounds.bottom - boxHeight).coerceAtLeast(bounds.top.toFloat()))
        background = RectF(left, top, left + boxWidth, top + boxHeight)
    }

    fun resize(size: Float) = PhotoCaption(text, anchor, bounds, size)

    val topLeft get() = Offset(background.left, background.top)
    val bottomRight get() = Offset(
        minOf(background.right, bounds.right.toFloat()), minOf(background.bottom, bounds.bottom.toFloat()),
    )

    fun contains(point: Offset): Boolean = point.x in topLeft.x..bottomRight.x && point.y in topLeft.y..bottomRight.y

    @Synchronized
    override fun draw(canvas: Canvas) {
        val count = canvas.save()
        canvas.clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom)
        canvas.drawRoundRect(background, padding, padding, paint)
        canvas.translate(background.left + padding, background.top + padding)
        layout.draw(canvas)
        canvas.restoreToCount(count)
    }
}

internal fun drawPhoto(canvas: Canvas, source: Bitmap, edits: List<PhotoEdit>, active: PhotoStroke? = null) {
    val area = RectF(0f, 0f, source.width.toFloat(), source.height.toFloat())
    canvas.drawBitmap(source, null, area, Paint(Paint.FILTER_BITMAP_FLAG))
    edits.forEach { if (it is PhotoEdit.Mark) it.draw(canvas) }
    active?.draw(canvas)
}

internal fun renderPhoto(source: Bitmap, crop: IntRect, edits: List<PhotoEdit>): Bitmap {
    return Bitmap.createBitmap(crop.width, crop.height, Bitmap.Config.ARGB_8888).also { output ->
        val canvas = Canvas(output)
        canvas.translate(-crop.left.toFloat(), -crop.top.toFloat())
        drawPhoto(canvas, source, edits)
    }
}

internal data class PhotoViewport(val origin: Offset, val scale: Float, val region: IntRect) {
    fun view(point: Offset): Offset = origin + (point - Offset(region.left.toFloat(), region.top.toFloat())) * scale

    fun image(point: Offset): Offset = (point - origin) / scale + Offset(region.left.toFloat(), region.top.toFloat())

    fun bound(point: Offset): Offset = Offset(
        point.x.coerceIn(region.left.toFloat(), region.right.toFloat()),
        point.y.coerceIn(region.top.toFloat(), region.bottom.toFloat()),
    )

    fun contains(point: Offset): Boolean = point.x in region.left.toFloat()..region.right.toFloat() &&
        point.y in region.top.toFloat()..region.bottom.toFloat()

    companion object {
        fun fit(width: Float, height: Float, region: IntRect): PhotoViewport {
            val scale = minOf(width / region.width, height / region.height)
            return PhotoViewport(
                Offset((width - region.width * scale) / 2f, (height - region.height * scale) / 2f), scale, region,
            )
        }
    }
}

internal class CropDrag private constructor(
    private val start: Offset,
    private val initial: IntRect,
    private val limits: IntRect,
    private val xEdge: Int,
    private val yEdge: Int,
    private val minimum: Int,
) {
    fun move(point: Offset): IntRect {
        val dx = (point.x - start.x).roundToInt()
        val dy = (point.y - start.y).roundToInt()
        if (xEdge == 0 && yEdge == 0) {
            val x = dx.coerceIn(limits.left - initial.left, limits.right - initial.right)
            val y = dy.coerceIn(limits.top - initial.top, limits.bottom - initial.bottom)
            return IntRect(initial.left + x, initial.top + y, initial.right + x, initial.bottom + y)
        }
        val minWidth = minOf(minimum, initial.width)
        val minHeight = minOf(minimum, initial.height)
        return IntRect(
            if (xEdge < 0) (initial.left + dx).coerceIn(limits.left, initial.right - minWidth) else initial.left,
            if (yEdge < 0) (initial.top + dy).coerceIn(limits.top, initial.bottom - minHeight) else initial.top,
            if (xEdge > 0) (initial.right + dx).coerceIn(initial.left + minWidth, limits.right) else initial.right,
            if (yEdge > 0) (initial.bottom + dy).coerceIn(initial.top + minHeight, limits.bottom) else initial.bottom,
        )
    }

    companion object {
        fun start(point: Offset, crop: IntRect, limits: IntRect, hit: Float, minimum: Int): CropDrag? {
            val hitX = minOf(hit, crop.width / 3f)
            val hitY = minOf(hit, crop.height / 3f)
            if (point.x !in (crop.left - hit)..(crop.right + hit) ||
                point.y !in (crop.top - hit)..(crop.bottom + hit)
            ) return null
            fun edge(value: Float, start: Int, end: Int, range: Float) = when {
                value <= start + range -> -1
                value >= end - range -> 1
                else -> 0
            }
            return CropDrag(point, crop, limits, edge(point.x, crop.left, crop.right, hitX),
                edge(point.y, crop.top, crop.bottom, hitY), minimum)
        }
    }
}
