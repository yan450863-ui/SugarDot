package io.github.jackwener.dsh.feature.conversation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.github.jackwener.dsh.core.session.CanvasElement
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.ceil

@Serializable
internal data class BoardFile(val version: Int = 1, val elements: List<CanvasElement>, val background: String? = null)

internal fun parseBoardFile(text: String): BoardFile {
    require(text.length in 1..8_388_608)
    val board = Json.decodeFromString<BoardFile>(text)
    require(board.version == 1 && board.elements.boardValid())
    require(board.elements.all { it.type != "text" || it.text.isNotBlank() })
    return board
}

internal fun BoardFile.photoBytes(): ByteArray? {
    val bytes = background?.let { Base64.decode(it, Base64.DEFAULT) } ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096 && bounds.outWidth.toLong() * bounds.outHeight <= 8_388_608)
    return bytes
}

internal fun boardFrame(items: List<CanvasElement>, photo: Bitmap?): Rect {
    val rect = CanvasDrawing(items).bounds
    if (photo == null) return rect
    val bottom = (480f * photo.height / photo.width).coerceIn(1f, 4096f)
    return Rect(minOf(rect.left,0f), minOf(rect.top,0f), maxOf(rect.right,480f), maxOf(rect.bottom,bottom))
}

internal enum class BoardOutput(val title: String, val extension: String, val mime: String) {
    Png("PNG 图片", "png", "image/png"), Svg("SVG 矢量图", "svg", "image/svg+xml"),
    Editable("可编辑画布", "sugarboard.json", "application/json")
}

private fun String.xmlText() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
private fun Color.rgbString() = "#" + (toArgb() and 0xffffff).toString(16).padStart(6,'0')

internal fun boardBitmap(items: List<CanvasElement>, photo: Bitmap?, palette: Map<String, Color>,
    ink: Color, paper: Color, measure: TextMeasurer, maxEdge: Int = 2800): Bitmap {
    val bounds = boardFrame(items, photo).inflate(8f)
    val factor = minOf(3f, maxEdge / maxOf(bounds.width, bounds.height))
    val bitmap = Bitmap.createBitmap(ceil(bounds.width * factor).toInt(), ceil(bounds.height * factor).toInt(), Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(paper.toArgb())
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap.asImageBitmap()), Size(bitmap.width.toFloat(), bitmap.height.toFloat())) {
        withTransform({ scale(factor, factor, Offset.Zero); translate(-bounds.left, -bounds.top) }) {
            if (photo != null) drawImage(photo.asImageBitmap(), dstSize = IntSize(480, (480 * photo.height / photo.width).coerceIn(1, 4096)))
            CanvasDrawing(items).draw(this, palette, ink, paper, measure, 1f)
        }
    }
    return bitmap
}

internal fun writeBoard(output: OutputStream, kind: BoardOutput, items: List<CanvasElement>, photo: Bitmap?,
    palette: Map<String, Color>, ink: Color, paper: Color, measure: TextMeasurer) {
    require(items.boardValid())
    if (kind == BoardOutput.Png) {
        val bitmap = boardBitmap(items, photo, palette, ink, paper, measure)
        check(bitmap.compress(Bitmap.CompressFormat.PNG,100,output))
        return
    }
    val encoded = photo?.let { image ->
        val bytes = ByteArrayOutputStream()
        check(image.compress(Bitmap.CompressFormat.JPEG, 90, bytes))
        Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }
    if (kind == BoardOutput.Editable) {
        val text = Json.encodeToString(BoardFile(elements = items, background = encoded))
        require(text.length <= 8_388_608)
        output.write(text.toByteArray())
        return
    }
    val drawing = CanvasDrawing(items)
    val bounds = boardFrame(items, photo).inflate(8f)
    val photoHeight = photo?.let { (480f * it.height / it.width).coerceIn(1f,4096f) } ?: 0f
    val svg = buildString {
        appendLine("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="${bounds.left} ${bounds.top} ${bounds.width} ${bounds.height}" width="${bounds.width}" height="${bounds.height}">""")
        appendLine("""<rect x="${bounds.left}" y="${bounds.top}" width="${bounds.width}" height="${bounds.height}" fill="${paper.rgbString()}"/>""")
        if (encoded != null) appendLine("""<image width="480" height="$photoHeight" href="data:image/jpeg;base64,$encoded"/>""")
        fun attrs(item: CanvasElement) = "stroke=\"${(palette[item.color] ?: ink).rgbString()}\" stroke-width=\"${item.stroke * 1.4f}\" opacity=\"${item.opacity / 100f}\"" +
            if (item.dashed) " stroke-dasharray=\"7 5\"" else ""
        fun label(item: CanvasElement, center: Offset, width: Float) {
            if (item.text.isBlank()) return
            val base = when (item.font) { "title" -> 24f; "label" -> 14f; "art" -> 23f; else -> 18f }
            val font = minOf(base, width / (item.text.length.coerceAtLeast(1) * .92f)).coerceAtLeast(2f)
            val color = (if (item.type == "text") palette[item.color] ?: ink else ink).rgbString()
            appendLine("""<text x="${center.x}" y="${center.y + font * .34f}" text-anchor="middle" font-family="sans-serif" font-size="$font" fill="$color" opacity="${item.opacity/100f}">${item.text.xmlText()}</text>""")
        }
        for ((edge, points) in drawing.connectors) {
            val coords = points.joinToString(" ") { "${it.x},${it.y}" }
            appendLine("""<polyline points="$coords" fill="none" ${attrs(edge)}/>""")
            if (edge.type == "arrow") {
                val last = points.last()
                val delta = last - points[points.lastIndex - 1]
                val unit = delta / delta.getDistance().coerceAtLeast(.01f)
                val base = last - unit * 8f
                val d = Offset(-unit.y, unit.x) * 3.8f
                val triangle = listOf(last,base+d,base-d).joinToString(" ") { "${it.x},${it.y}" }
                appendLine("""<polygon points="$triangle" fill="${(palette[edge.color] ?: ink).rgbString()}" opacity="${edge.opacity/100f}"/>""")
            }
            val mid = (points.size - 1) / 2
            label(edge, (points[mid] + points[mid + 1]) / 2f - Offset(0f,12f), 135f)
        }
        for (item in drawing.boxes) {
            drawing.outlines[item.id]?.let { path ->
                val fill = if (item.fill == "none") "none" else (palette[item.color] ?: ink).rgbString()
                appendLine("""<path d="${path.toSvg(asDocument = false)}" fill="$fill" fill-opacity="${if (item.fill == "solid") .36 else .13}" ${attrs(item)}/>""")
            }
            label(item, Offset(item.x + item.width/2, item.y+item.height/2), item.width-6)
        }
        appendLine("</svg>")
    }
    output.write(svg.toByteArray())
}
