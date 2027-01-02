package io.github.jackwener.dsh.core.designsystem

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.data.SkinFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal val LocalSkinImages = compositionLocalOf<Map<String, Bitmap>> { emptyMap() }

@Composable
internal fun skinImages(saved: Map<String, String>, drafts: Map<String, Bitmap>): Map<String, Bitmap> {
    if (saved.isEmpty()) return drafts
    val context = LocalContext.current
    val stored by key(saved) {
        produceState<Map<String, Bitmap>>(emptyMap()) {
            value = withContext(Dispatchers.IO) {
                saved.mapNotNull { (slot, id) ->
                    BitmapFactory.decodeFile(context.skinImageFile(id).path)?.let { slot to it }
                }.toMap()
            }
        }
    }
    return stored + drafts
}

internal fun SkinFrame.shape(default: RoundedCornerShape) = corners?.let {
    RoundedCornerShape(it[0].dp, it[1].dp, it[2].dp, it[3].dp)
} ?: default

@Composable
internal fun Modifier.skinFrame(
    slot: String, frame: SkinFrame, shape: Shape, horizontal: Int, vertical: Int = horizontal,
    border: Color? = null, opacity: Float = 1f,
): Modifier {
    var surface = this
    val image = LocalSkinImages.current[slot]
    if (image != null && frame.imageAlpha > 0) {
        val bitmap = remember(image) { image.asImageBitmap() }
        surface = surface.clip(shape).drawBehind {
            val scale = maxOf(size.width / bitmap.width, size.height / bitmap.height)
            val width = (bitmap.width * scale).roundToInt()
            val height = (bitmap.height * scale).roundToInt()
            drawImage(bitmap, dstOffset = IntOffset(((size.width - width) / 2).roundToInt(), ((size.height - height) / 2).roundToInt()),
                dstSize = IntSize(width, height), alpha = opacity * frame.imageAlpha / 100f)
        }
    }
    val width = frame.strokeWidth(border != null)
    if (width > 0) {
        val tint = when {
            frame.strokeColor.isNotEmpty() -> frame.strokeColor.skinColor()
            frame.stroke == null && border != null -> border
            else -> LocalSkin.current.accent.skinColor()
        }
        surface = surface.border(width.dp, tint, shape)
    }
    return surface.padding(horizontal = (frame.padding ?: horizontal).dp, vertical = (frame.padding ?: vertical).dp)
}

@Composable
internal fun Modifier.cardFrame(
    shape: Shape, horizontal: Int = 0, vertical: Int = horizontal, border: Color? = null,
) = skinFrame("card", LocalSkin.current.cardFrame, shape, horizontal, vertical, border)
