package io.github.jackwener.dsh.feature.settings

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.caverock.androidsvg.SVG
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val providerBrands = listOf("OpenAI" to "openai", "DeepSeek" to "deepseek-color",
    "Gemini" to "gemini-color", "Claude" to "claude-color", "Qwen" to "qwen-color",
    "OpenRouter" to "openrouter", "Magpie" to "magpie", "WorkBuddy" to "workbuddy-color")

@Composable
internal fun ProviderMark(icon: String, name: String, size: Dp = 36.dp) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, icon) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = when {
                    icon.startsWith("builtin:") -> context.assets.open("provider-icons/${icon.substringAfter(':')}.svg").use { it.readBytes() }
                    icon.startsWith("data:image/") && icon.length < 3_000_000 -> Base64.decode(icon.substringAfter(','), Base64.DEFAULT)
                    else -> return@runCatching null
                }
                if (bytes.take(256).toByteArray().toString(Charsets.UTF_8).contains("<svg")) {
                    val svg = SVG.getFromInputStream(bytes.inputStream()).apply {
                        setDocumentWidth(96f)
                        setDocumentHeight(96f)
                    }
                    Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also { target ->
                        Canvas(target).drawPicture(svg.renderToPicture(96, 96))
                    }
                } else {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                    val options = BitmapFactory.Options()
                    while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize.coerceAtLeast(1) > 192) {
                        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                    }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                }
            }.getOrNull()
        }
    }
    Box(Modifier.size(size).background(Dsh.colors.bgLayer2, Radius.md), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.size(size * .73f)) }
            ?: Text(name.take(1).uppercase(), style = DshType.base16m, color = Dsh.colors.business)
    }
}
