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

internal fun serviceBrand(host: String): String? = when (host.lowercase()) {
    "api.openai.com", "openai.com" -> "openai"
    "api.deepseek.com" -> "deepseek-color"
    "api.anthropic.com" -> "claude-color"
    "generativelanguage.googleapis.com" -> "gemini-color"
    "openrouter.ai" -> "openrouter"
    "dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com" -> "qwen-color"
    else -> null
}

internal fun serviceNameFromHost(host: String): String {
    val clean = host.trim().lowercase().removePrefix("www.")
    val known = mapOf("api.openai.com" to "OpenAI", "openai.com" to "OpenAI", "api.deepseek.com" to "DeepSeek",
        "api.anthropic.com" to "Anthropic", "openrouter.ai" to "OpenRouter", "generativelanguage.googleapis.com" to "Google",
        "dashscope.aliyuncs.com" to "Qwen", "dashscope-intl.aliyuncs.com" to "Qwen")
    known[clean]?.let { return it }
    val parts = clean.split('.').filter { it.isNotBlank() && it !in setOf("api", "www", "v1", "com", "cn", "org", "net", "ai", "io") }
    val core = parts.lastOrNull().orEmpty().ifBlank { clean.substringBefore('.').ifBlank { "供应商" } }
    if (core.equals("openrouter", true)) return "OpenRouter"
    return core.split('-', '_').filter(String::isNotBlank).joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
}

@Composable
internal fun ProviderMark(icon: String, name: String, size: Dp = 40.dp) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, icon) {
        value = null
        value = withContext(Dispatchers.IO) { decodeProviderIcon(context, icon) }
    }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.size(size * .9f)) }
            ?: Text(name.take(1).uppercase(), style = DshType.base16m, color = Dsh.colors.business)
    }
}

internal fun decodeProviderIcon(context: android.content.Context, icon: String): Bitmap? = runCatching {
    val bytes = when {
        icon.startsWith("builtin:") -> context.assets.open("provider-icons/${icon.substringAfter(':')}.svg").use { it.readBytes() }
        icon.startsWith("data:") && icon.length < 3_000_000 && icon.substringBefore(',').endsWith(";base64") ->
            Base64.decode(icon.substringAfter(','), Base64.DEFAULT)
        else -> return@runCatching null
    }
    if (String(bytes, 0, minOf(bytes.size, 1024), Charsets.UTF_8).contains("<svg", ignoreCase = true)) {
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
        val options = BitmapFactory.Options().apply { inSampleSize = 1 }
        while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize > 192) options.inSampleSize *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}.getOrNull()
