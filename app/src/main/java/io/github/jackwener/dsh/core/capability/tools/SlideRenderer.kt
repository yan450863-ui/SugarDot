package io.github.jackwener.dsh.core.capability.tools

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import io.github.jackwener.dsh.feature.sessiondetails.previewXml
import io.github.jackwener.dsh.feature.sessiondetails.slideParts
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToInt

/** Static, approximate DrawingML preview. Coordinates are EMUs (12,700 per point). */
internal class SlideRenderer(private val zip: ZipFile) {
    private val slides = slideParts(zip)
    val count get() = slides.size
    private val parser = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
    private fun xml(path: String): Element? {
        if (zip.getEntry(path) == null) return null
        return parser.parse(InputSource(StringReader(zip.previewXml(path)))).documentElement
    }
    private val size = xml("ppt/presentation.xml")?.child("sldSz")
    private val width = size?.num("cx") ?: 12192000f
    private val height = size?.num("cy") ?: 6858000f
    private val scale = Images.MAX / maxOf(width, height)
    private val theme = xml("ppt/theme/theme1.xml")?.child("themeElements")?.child("clrScheme")

    fun draw(number: Int): Bitmap {
        val path = slides[number - 1]
        val slide = requireNotNull(xml(path)?.child("cSld"))
        val rels = xml("ppt/slides/_rels/" + path.substringAfterLast('/') + ".rels")
        val tree = requireNotNull(slide.child("spTree"))
        val image = Bitmap.createBitmap((width * scale).roundToInt(), (height * scale).roundToInt(), Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(image)
            val bg = slide.child("bg")?.child("bgPr")
            canvas.drawColor(bg?.fill() ?: Color.WHITE)
            var visible = picture(canvas, bg?.child("blipFill"), rels, RectF(0f, 0f, image.width.toFloat(), image.height.toFloat()))
            for (shape in tree.elements()) {
                val props = shape.child("spPr") ?: continue
                val xf = props.child("xfrm")
                val pos = xf?.child("off")
                val size = xf?.child("ext")
                val box = if (size != null) {
                    val x = (pos?.num("x") ?: 0f) * scale
                    val y = (pos?.num("y") ?: 0f) * scale
                    RectF(x, y, x + size.num("cx") * scale, y + size.num("cy") * scale)
                } else {
                    val ph = shape.child("nvSpPr")?.child("nvPr")?.child("ph") ?: continue
                    val title = ph.getAttribute("type") in setOf("title", "ctrTitle")
                    RectF(width * .05f, height * (if (title) .05f else .25f), width * .95f, height * (if (title) .23f else .94f)).apply {
                        set(left * scale, top * scale, right * scale, bottom * scale)
                    }
                }
                canvas.save()
                canvas.rotate((xf?.num("rot") ?: 0f) / 60000f, box.centerX(), box.centerY())
                val kind = props.child("prstGeom")?.getAttribute("prst")
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                fun geometry() {
                    when (kind) {
                        "ellipse" -> canvas.drawOval(box, paint)
                        "roundRect" -> canvas.drawRoundRect(box, box.height() / 6, box.height() / 6, paint)
                        "line", "straightConnector1" -> canvas.drawLine(box.left, box.top, box.right, box.bottom, paint)
                        else -> canvas.drawRect(box, paint)
                    }
                    visible = true
                }
                props.fill()?.let { paint.color = it; geometry() }
                val line = props.child("ln")
                line?.fill()?.let {
                    paint.color = it
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = maxOf(1f, line.num("w") * scale)
                    geometry()
                }
                if (picture(canvas, shape.child("blipFill") ?: props.child("blipFill"), rels, box)) visible = true
                shape.child("txBody")?.let { if (text(canvas, it, box)) visible = true }
                canvas.restore()
            }
            require(visible) { "No supported slide content" }
            return image
        } catch (failure: Throwable) {
            image.recycle()
            throw failure
        }
    }

    private fun picture(canvas: Canvas, fill: Element?, rels: Element?, box: RectF): Boolean {
        val id = fill?.child("blip")?.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "embed")?.takeIf { it.isNotEmpty() } ?: return false
        val target = rels?.elements()?.firstOrNull { it.getAttribute("Id") == id && it.getAttribute("TargetMode") != "External" }?.getAttribute("Target") ?: return false
        val path = if (target.startsWith("../media/")) "ppt/" + target.removePrefix("../") else target.removePrefix("/")
        if (!path.startsWith("ppt/media/")) return false
        val entry = zip.getEntry(path)?.takeIf { it.size in 1..16L * 1024 * 1024 } ?: return false
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        zip.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, opts) }
        opts.inJustDecodeBounds = false
        while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize.coerceAtLeast(1) > Images.MAX * 2) {
            opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
        }
        val bitmap = zip.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, opts) } ?: return false
        try { canvas.drawBitmap(bitmap, null, box, Paint(Paint.FILTER_BITMAP_FLAG)) } finally { bitmap.recycle() }
        return true
    }

    private fun text(canvas: Canvas, body: Element, box: RectF): Boolean {
        val paragraphs = body.elements().filter { it.localName == "p" }.mapNotNull { p ->
            val runs = p.elements().toList()
            val value = runs.joinToString("") { if (it.localName == "br") "\n" else it.child("t")?.textContent.orEmpty() }
            if (value.isBlank()) return@mapNotNull null
            val format = p.child("pPr")
            val style = p.child("r")?.child("rPr") ?: format?.child("defRPr")
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = style?.fill() ?: Color.BLACK
                textSize = ((style?.num("sz")?.takeIf { it > 0 } ?: 1800f) * 127 * scale).coerceIn(1f, 512f)
                isFakeBoldText = style?.getAttribute("b") in setOf("1", "true")
            }
            val align = when (format?.getAttribute("algn")) {
                "ctr" -> Layout.Alignment.ALIGN_CENTER
                "r" -> Layout.Alignment.ALIGN_OPPOSITE
                else -> Layout.Alignment.ALIGN_NORMAL
            }
            StaticLayout.Builder.obtain(value, 0, value.length, paint, box.width().roundToInt().coerceIn(1, 8192))
                .setAlignment(align).setIncludePad(false).build()
        }.toList()
        val spare = box.height() - paragraphs.sumOf { it.height }
        val offset = when (body.child("bodyPr")?.getAttribute("anchor")) {
            "ctr" -> spare / 2
            "b" -> spare
            else -> 0f
        }
        canvas.translate(box.left, box.top + offset)
        for (layout in paragraphs) {
            layout.draw(canvas)
            canvas.translate(0f, layout.height.toFloat())
        }
        return paragraphs.isNotEmpty()
    }

    private fun Element.fill(): Int? {
        val fill = child("solidFill") ?: return null
        val name = when (val key = fill.child("schemeClr")?.getAttribute("val")) {
            "tx1" -> "dk1"
            "bg1" -> "lt1"
            else -> key
        }
        val ref = name?.let { theme?.child(it) } ?: fill
        val rgb = ref.child("srgbClr")?.getAttribute("val") ?: ref.child("sysClr")?.getAttribute("lastClr")
        return rgb?.takeIf { it.length == 6 }?.toIntOrNull(16)?.or(0xff000000.toInt())
    }

    private fun Element.elements() = (0 until childNodes.length).asSequence().mapNotNull { childNodes.item(it) as? Element }
    private fun Element.child(name: String) = elements().firstOrNull { it.localName == name }
    private fun Element.num(name: String) = getAttribute(name).toFloatOrNull() ?: 0f
}
