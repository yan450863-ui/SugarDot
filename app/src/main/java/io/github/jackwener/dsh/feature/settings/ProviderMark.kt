package io.github.jackwener.dsh.feature.settings

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.ColorFilter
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
import io.github.jackwener.dsh.core.designsystem.hairline
import io.github.jackwener.dsh.core.provider.ProviderPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun serviceBrand(host: String): String? = when (host.lowercase()) {
    "api.openai.com", "openai.com" -> "openai"
    "api.deepseek.com" -> "deepseek-color"
    "api.anthropic.com" -> "claude-color"
    "generativelanguage.googleapis.com" -> "gemini-color"
    "openrouter.ai" -> "openrouter"
    "xhyapi.com" -> "xhyapi"
    "api.x.ai" -> "grok"
    "api.moonshot.cn", "api.moonshot.ai" -> "kimi"
    "open.bigmodel.cn" -> "zhipu-color"
    "ark.cn-beijing.volces.com" -> "doubao-color"
    "api.minimax.cn", "api.minimaxi.com", "api.minimax.io" -> "minimax-color"
    "api.siliconflow.cn", "api.siliconflow.com" -> "siliconcloud-color"
    "api.stepfun.com" -> "stepfun-color"
    "opencode.ai" -> "opencode"
    "dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com" -> "qwen-color"
    else -> null
}

internal fun ProviderPreset.builtinMark() = "builtin:" + (serviceBrand(java.net.URI(baseUrl).host.orEmpty()) ?: id)

internal fun serviceNameFromHost(host: String): String {
    val clean = host.trim().lowercase().removePrefix("www.")
    if (clean.isEmpty()) return ""
    val known = mapOf("xhyapi.com" to "小黄鸭", "api.openai.com" to "OpenAI", "openai.com" to "OpenAI", "api.deepseek.com" to "DeepSeek",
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
    val monochrome = icon in setOf("builtin:openai", "builtin:openrouter", "builtin:grok", "builtin:kimi", "builtin:opencode")
    val bitmap by produceState<Bitmap?>(null, icon) {
        value = null
        value = withContext(Dispatchers.IO) { decodeProviderIcon(context, icon) }
    }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.size(size * .9f),
            colorFilter = if (monochrome) ColorFilter.tint(Dsh.colors.labelPrimary) else null) }
            ?: Box(Modifier.size(size * .9f).background(Dsh.colors.selector, Radius.tile)
                .hairline(Radius.tile, Dsh.colors.borderL2), contentAlignment = Alignment.Center) {
                Text(name.take(1).uppercase(), style = DshType.base16m, color = Dsh.colors.business)
            }
    }
}

internal fun decodeProviderIcon(context: android.content.Context, icon: String): Bitmap? = runCatching {
    val bytes = when {
        icon == "builtin:xhyapi" -> context.assets.open("provider-icons/xhyapi.jpg").use { it.readBytes() }
        icon.startsWith("builtin:") -> {
            val id = icon.substringAfter(':')
            if (!id.matches(Regex("[a-zA-Z0-9_-]{1,64}"))) return@runCatching null
            context.assets.open("provider-icons/$id.svg").use { it.readBytes() }
        }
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
