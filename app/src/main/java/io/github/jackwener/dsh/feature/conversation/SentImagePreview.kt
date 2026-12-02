package io.github.jackwener.dsh.feature.conversation

import android.graphics.ImageDecoder
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.feature.sessiondetails.PreviewBitmapLightbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.nio.ByteBuffer
import kotlin.math.roundToInt

@Composable
internal fun SentImagePreview(block: JsonObject, local: Boolean) {
    val filesDir = LocalContext.current.filesDir
    val source by produceState<ImageDecoder.Source?>(null, block, local, filesDir) {
        value = withContext(Dispatchers.IO) {
            val stored = if (local) resolveStoredSentImage(filesDir, block) else null
            when (stored) {
                is StoredSentImage.RegularFile -> ImageDecoder.createSource(stored.file)
                is StoredSentImage.VerifiedBytes -> ImageDecoder.createSource(ByteBuffer.wrap(stored.bytes))
                null -> inlineSentImageData(block)?.let { data ->
                    runCatching { ImageDecoder.createSource(ByteBuffer.wrap(Base64.decode(data, Base64.DEFAULT))) }
                        .getOrNull()
                }
            }
        }
    }
    val thumb = sentImageBitmap(source, 240)
    var open by remember(block) { mutableStateOf(false) }
    val image = thumb
    val tile = Modifier.size(72.dp).clip(Radius.md)
    if (image == null) Box(tile.background(Dsh.colors.bgModule), contentAlignment = Alignment.Center) {
        DIcon(R.drawable.dsw_fullscreen_outline, size = 20.dp, tint = Dsh.colors.labelSecondary,
            contentDescription = stringResource(R.string.images_n, 1))
    }
    else Image(image, stringResource(R.string.file_preview_zoom), tile
        .clickable(role = Role.Button) { open = true }, contentScale = ContentScale.Crop)
    if (open && image != null) PreviewBitmapLightbox(sentImageBitmap(source, 2048) ?: image) { open = false }
}

@Composable
private fun sentImageBitmap(source: ImageDecoder.Source?, edge: Int): ImageBitmap? {
    val bitmap by produceState<ImageBitmap?>(null, source, edge) {
        value = source?.let {
            withContext(Dispatchers.IO) {
                try {
                    ImageDecoder.decodeBitmap(it) { decoder, info, _ ->
                        val w = info.size.width.coerceAtLeast(1)
                        val h = info.size.height.coerceAtLeast(1)
                        val scale = (edge.toFloat() / maxOf(w, h)).coerceAtMost(1f)
                        if (scale < 1f) decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }.asImageBitmap()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            }
        }
    }
    return bitmap
}
