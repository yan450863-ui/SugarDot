package io.github.jackwener.dsh.feature.sessiondetails

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.caverock.androidsvg.SVG
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun SvgPreview(text: String, modifier: Modifier = Modifier, drawingFallback: String? = null) {
    val rendered by produceState<Result<ImageBitmap>?>(null, text, drawingFallback) {
        value = null
        try {
            value = Result.success(withContext(Dispatchers.Default) { renderSvgPreview(text, drawing = drawingFallback != null).asImageBitmap() })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            value = Result.failure(failure)
        } catch (failure: StackOverflowError) {
            value = Result.failure(failure)
        }
    }
    Column(modifier.fillMaxWidth()) {
        val image = rendered?.getOrNull()
        when {
            image != null -> {
                var expanded by remember(image) { mutableStateOf(false) }
                WidthFittedPreviewImage(image, contentDescription = drawingFallback) { expanded = true }
                if (expanded) PreviewBitmapLightbox(image) { expanded = false }
            }
            rendered == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            else -> Text(drawingFallback ?: stringResource(R.string.sd_svg_unavailable), Modifier.padding(12.dp),
                style = DshType.xs13, color = Dsh.colors.labelSecondary)
        }
    }
}

private const val MAX_RASTER_EDGE = 1024

internal fun renderSvgPreview(text: String, drawing: Boolean = false): Bitmap {
    val xml = SvgPreviewDocument.sanitizeXml(text, drawing)
    val svg = xml.byteInputStream(Charsets.UTF_8).use { SVG.getFromInputStream(it) }
    val aspectRatio = svg.documentAspectRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
    val width = if (aspectRatio >= 1f) MAX_RASTER_EDGE else (MAX_RASTER_EDGE * aspectRatio).roundToInt().coerceAtLeast(1)
    val height = if (aspectRatio <= 1f) MAX_RASTER_EDGE else (MAX_RASTER_EDGE / aspectRatio).roundToInt().coerceAtLeast(1)

    if (svg.documentViewBox == null) {
        val sourceWidth = svg.documentWidth.takeIf { it.isFinite() && it > 0f } ?: width.toFloat()
        val sourceHeight = svg.documentHeight.takeIf { it.isFinite() && it > 0f } ?: height.toFloat()
        svg.setDocumentViewBox(0f, 0f, sourceWidth, sourceHeight)
    }
    svg.setDocumentWidth(width.toFloat())
    svg.setDocumentHeight(height.toFloat())

    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        svg.renderToCanvas(Canvas(bitmap))
        // Unsupported SVG content can leave the canvas untouched without a parse error.
        val row = IntArray(width)
        for (y in 0 until height) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            if (row.any { (it ushr 24) != 0 }) return bitmap
        }
        throw IllegalArgumentException("SVG has no visible content")
    } catch (failure: Throwable) {
        bitmap.recycle()
        throw failure
    }
}
