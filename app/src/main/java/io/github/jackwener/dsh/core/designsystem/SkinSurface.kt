package io.github.jackwener.dsh.core.designsystem

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.*
import io.github.jackwener.dsh.feature.conversation.decodePreview
import kotlinx.coroutines.*

internal val LocalSkin = compositionLocalOf { Skin() }
internal val LocalThemeLibrary = compositionLocalOf<ThemeLibrary?> { null }
internal val LocalSkinTrial = compositionLocalOf<MutableState<SkinDraft?>> { error("Missing DshTheme") }
internal fun Skin.controlShape(default: Shape) = controlRadius?.let { RoundedCornerShape(it.dp) } ?: default
internal fun String.skinColor() = Color(0xff000000L or drop(1).toLong(16))
internal fun Color.contrastInk() = if (luminance() > .179f) Color.Black else Color.White
internal val LocalThemeFont = compositionLocalOf<FontFamily?> { null }

@Composable
internal fun themeFont(face: String): FontFamily? {
    if (face in themeFaces) return null
    val context = LocalContext.current
    return key(face) {
        produceState<FontFamily?>(null) {
            value = withContext(Dispatchers.IO) {
                val file = context.themeFontFile(face)
                if (file.isFile) android.graphics.Typeface.Builder(file).build()?.let { FontFamily(it) } else null
            }
        }.value
    }
}

@Composable
internal fun Skin.chatStyle(original: TextStyle) = chatStyle(original, LocalThemeFont.current)

internal fun Skin.chatStyle(original: TextStyle, installed: FontFamily?): TextStyle {
    val defaults = themePresets.getValue("glow")
    val keepSize = size == defaults.size && leading == defaults.leading
    if (keepSize && face == defaults.face && weight == defaults.weight && tracking == defaults.tracking) return original
    return original.copy(
        fontFamily = when (face) {
            "mono" -> FontFamily.Monospace
            "serif" -> FontFamily.Serif
            "system" -> original.fontFamily
            else -> installed ?: original.fontFamily
        },
        fontSize = if (keepSize) original.fontSize else size.sp,
        lineHeight = if (keepSize) original.lineHeight else (size * leading / 100f).sp,
        fontWeight = FontWeight(weight), letterSpacing = tracking.sp,
    )
}

internal fun Skin.palette(c: DshColors): DshColors {
    var tint = accent.skinColor()
    val ink = if (c.isDark) Color.White else Color.Black
    // Keep accent text legible on neutral surfaces even with extreme user colors.
    for (step in 1..20) {
        if (if (c.isDark) tint.luminance() >= .32f else tint.luminance() <= .118f) break
        tint = lerp(tint, ink, .12f)
    }
    return c.copy(brandPrimary = tint, labelOnPrimary = tint.contrastInk(), business = tint, info = tint,
        controlTint = if (accent == themePresets.getValue("glow").accent) Color.Unspecified else tint,
        link = tint, bubble = bubble.skinColor(), selector = lerp(c.bgLayer1, tint, .12f),
        bgBase = lerp(c.bgBase, tint, .035f), borderL2 = tint.copy(alpha = maxOf(.16f, c.borderL2.alpha)))
}

private val scenic = mapOf("meadow" to R.drawable.theme_v3_meadow, "lake" to R.drawable.theme_v3_lake,
    "night" to R.drawable.theme_v3_night, "dusk" to R.drawable.theme_v3_dusk, "coast" to R.drawable.theme_v3_coast)

private fun neutralWall(dark: Boolean) = if (dark) Color(0xff111523) else Color(0xfff8faff)

internal fun Skin.wallColor(dark: Boolean, position: Float = .5f): Color {
    if (imageWall && wallFill.isNotEmpty()) return wallFill.skinColor()
    val neutral = neutralWall(dark)
    val strength = opacity / 100f
    val start = base.skinColor()
    return when {
        wall == "plain" -> lerp(neutral, start, strength)
        wall == "glow" && gradientEnd.isNotEmpty() ->
            lerp(neutral, lerp(start, gradientEnd.skinColor(), position), strength)
        else -> lerp(neutral, start, (if (dark) .2f else .42f) * strength)
    }
}

private fun Skin.imageAlpha(dark: Boolean) =
    opacity / 100f * (if (showReplyBox && showUserBox && minOf(userAlpha, replyAlpha) >= 85) .9f else .21f) *
        (if (dark && wall != "night") .55f else 1f)

internal data class WallInk(val top: Color = Color.Unspecified, val body: Color = Color.Unspecified)
internal val LocalWallInk = compositionLocalOf { WallInk() }

// Sample the same crop and opacity as the wallpaper. A few bright stars should not flip the text.
internal fun Skin.wallInk(dark: Boolean, bitmap: Bitmap?, size: IntSize): WallInk {
    val base = wallColor(dark, 0f)
    if (bitmap == null || size == IntSize.Zero) return WallInk(base.contrastInk(), wallColor(dark).contrastInk())
    val scale = maxOf(size.width.toFloat() / bitmap.width, size.height.toFloat() / bitmap.height)
    val width = size.width / scale
    val height = size.height / scale
    val left = (bitmap.width - width) * position / 100f
    val top = (bitmap.height - height) / 2f
    val alpha = imageAlpha(dark)
    fun ink(rows: IntRange): Color {
        var darkSamples = 0
        for (y in rows) for (x in 0..8) {
            val pixel = bitmap.getPixel((left + width * (x + .5f) / 9).toInt(), (top + height * (y + .5f) / 16).toInt())
            if (Color(pixel).copy(alpha = alpha).compositeOver(base).contrastInk() == Color.White) darkSamples++
        }
        return if (darkSamples * 2 >= rows.count() * 9) Color.White else Color.Black
    }
    return WallInk(ink(0..1), ink(2..15))
}

@Composable
internal fun SkinBackdrop(skin: Skin, dark: Boolean, draft: Bitmap? = null, edge: Int = 1800,
                          modifier: Modifier = Modifier): WallInk {
    val context = LocalContext.current
    val base = skin.wallColor(dark, 0f)
    val original = if (!skin.imageWall) null else key(skin.wall, skin.photo, draft, edge) {
        produceState<Bitmap?>(null) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    if (skin.wall == "photo" && draft != null) draft else {
                        val source = if (skin.wall == "photo") ImageDecoder.createSource(context.wallFile(skin.photo))
                            else ImageDecoder.createSource(context.resources, scenic.getValue(skin.wall))
                        decodePreview(source, edge)
                    }
                }.getOrNull()
            }
        }.value
    }
    var size by remember { mutableStateOf(IntSize.Zero) }
    Box(modifier.fillMaxSize().background(base).onSizeChanged { size = it }) {
        if (skin.wall == "glow" && skin.gradientEnd.isNotEmpty()) {
            val end = skin.wallColor(dark, 1f)
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(base, end))))
        } else if (skin.wall == "glow") {
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(
                lerp(base, Color(0xffa6deff), skin.opacity / 250f), base, neutralWall(dark)))))
        } else if (original != null) {
            val blur = skin.blur
            val image = remember(original, blur) {
                if (android.os.Build.VERSION.SDK_INT >= 31 || blur == 0) original else
                    Bitmap.createScaledBitmap(original, maxOf(1, original.width / (blur + 1)), maxOf(1, original.height / (blur + 1)), true)
            }
            Image(image.asImageBitmap(), null, Modifier.fillMaxSize().blur(blur.dp),
                contentScale = ContentScale.Crop, alignment = BiasAlignment(skin.position / 50f - 1f, 0f),
                alpha = skin.imageAlpha(dark))
        }
    }
    return remember(skin, dark, original, size) { skin.wallInk(dark, original, size) }
}
