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
import io.github.jackwener.dsh.core.designsystem.pressable
import androidx.compose.foundation.layout.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.nio.ByteBuffer
import java.io.File

internal fun sentImage(filesDir: File, block: JsonObject, local: Boolean, edge: Int): android.graphics.Bitmap? {
    val stored = if (local) resolveStoredSentImage(filesDir, block) else null
    val source = when (stored) {
        is StoredSentImage.RegularFile -> ImageDecoder.createSource(stored.file)
        is StoredSentImage.VerifiedBytes -> ImageDecoder.createSource(ByteBuffer.wrap(stored.bytes))
        null -> inlineSentImageData(block)?.let { ImageDecoder.createSource(ByteBuffer.wrap(Base64.decode(it, Base64.DEFAULT))) }
    }
    return source?.let { decodePreview(it, edge) }
}

@Composable
internal fun SentImageGroup(blocks: List<JsonObject>, local: Boolean, modifier: Modifier) {
    val filesDir = LocalContext.current.filesDir
    var selected by remember(blocks, local) { mutableStateOf<Int?>(null) }
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEachIndexed { i, block ->
            val thumb by produceState<ImageBitmap?>(null, block, local) {
                value = null
                value = try { withContext(Dispatchers.IO) { sentImage(filesDir, block, local, 480)?.asImageBitmap() } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
            }
            val image = thumb
            val tile = Modifier.size(when (blocks.size) { 1 -> 146.dp; 2 -> 124.dp; else -> 86.dp }).clip(Radius.md)
                .background(Dsh.colors.bgModule).pressable({ selected = i }, Radius.md)
            if (image == null) Box(tile, contentAlignment = Alignment.Center) {
                DIcon(R.drawable.dsw_fullscreen_outline, size = 20.dp, tint = Dsh.colors.labelSecondary,
                    contentDescription = stringResource(R.string.images_n, 1))
            } else Image(image, "图片 ${i + 1}", tile, contentScale = ContentScale.Crop)
        }
    }
    selected?.let { index -> ImageGallery(blocks.size, index, { i -> sentImage(filesDir, blocks[i], local, 2048) }, { selected = null }) }
}
