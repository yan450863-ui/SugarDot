package io.github.jackwener.dsh.core.capability.tools

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.util.Base64
import io.github.jackwener.dsh.core.capability.Content
import io.github.jackwener.dsh.core.capability.InvalidArgsException
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import io.github.jackwener.dsh.feature.sessiondetails.PagePreview
import io.github.jackwener.dsh.feature.sessiondetails.loadPage
import io.github.jackwener.dsh.feature.sessiondetails.renderSvgPreview
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipFile

internal fun renderDocument(
    file: File, first: Int, last: Int,
    pdfPage: (File, Int, Int) -> PagePreview = ::loadPage,
    charset: () -> Charset = { Charsets.UTF_8 },
): ToolResult {
    val content = mutableListOf<Content>()
    fun append(label: String, bitmap: Bitmap) {
        try {
            val bytes = Images.encode(bitmap).bytes
            content += Content.Text(label)
            content += Content.Image(Images.MIME, Base64.encodeToString(bytes, Base64.NO_WRAP))
        } finally {
            bitmap.recycle()
        }
    }
    val end = minOf(last, first + 2)
    when (file.extension.lowercase()) {
        "svg" -> {
            val bytes = file.inputStream().use { WorkspaceFiles.readLimited(it, WorkspaceFiles.RULE_LIMIT + 1) }
            require(bytes.size <= WorkspaceFiles.RULE_LIMIT)
            val bitmap = renderSvgPreview(bytes.toString(charset()))
            Canvas(bitmap).drawColor(Color.WHITE, PorterDuff.Mode.DST_OVER)
            append("SVG on white", bitmap)
        }
        "pptx" -> ZipFile(file).use { zip ->
            val deck = SlideRenderer(zip)
            require(deck.count > 0)
            if (first > deck.count) throw InvalidArgsException("Slide $first unavailable. Preview covers ${deck.count} slides.")
            content += Content.Text("Approximate PPTX. Fonts, masters, charts and effects may differ or be missing.")
            for (i in first..minOf(end, deck.count)) {
                val slide = try { deck.draw(i) } catch (_: Exception) { null }
                if (slide != null) append("Slide $i", slide)
                else content += Content.Text("Slide $i unavailable. Layout unverified.")
            }
            require(content.any { it is Content.Image })
        }
        "pdf" -> {
            for (i in first..end) {
                val page = try { pdfPage(file, i - 1, Images.MAX) } catch (_: IndexOutOfBoundsException) {
                    throw InvalidArgsException("PDF page $i unavailable.")
                }
                append("PDF page $i of ${page.count}", page.image)
                if (i == page.count) break
            }
        }
        else -> throw InvalidArgsException("Unsupported preview type")
    }
    if (last > end && file.extension.lowercase() != "svg") content += Content.Text("Maximum three pages per call. Request later pages separately.")
    return ToolResult(true, content)
}
