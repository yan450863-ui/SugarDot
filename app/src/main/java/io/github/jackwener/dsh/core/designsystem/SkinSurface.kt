package io.github.jackwener.dsh.core.designsystem

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.*
import io.github.jackwener.dsh.feature.conversation.decodePreview
import io.github.jackwener.dsh.feature.settings.CoreTiles
import io.github.jackwener.dsh.feature.settings.OverviewGroup
import io.github.jackwener.dsh.feature.settings.OverviewRow
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

internal val LocalSkin = compositionLocalOf { Skin() }
internal val LocalThemeLibrary = compositionLocalOf<ThemeLibrary?> { null }
internal data class SkinTrial(val skin: Skin, val saved: Skin?, val image: Bitmap?)
internal val LocalSkinTrial = compositionLocalOf<MutableState<SkinTrial?>> { error("Missing DshTheme") }
internal val Skin.cardShape get() = RoundedCornerShape(corner.dp)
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

private fun Context.wallFile(key: String, extension: String = "jpg"): File {
    require(UUID.fromString(key).toString() == key)
    val target = File(filesDir.canonicalFile, "theme-v3/$key.$extension")
    require(target.canonicalFile == target)
    return target
}

internal fun Context.iconFile(key: String) = wallFile(key, "png")

internal suspend fun Context.saveSkin(skin: Skin, expected: Skin?, image: Bitmap? = null,
    feedback: FeedbackState? = null): Boolean = try {
    withContext(Dispatchers.IO) {
        val staged = mutableListOf<File>()
        try {
            val withPhoto = if (skin.wall != "photo") skin.copy(photo = "") else if (image == null && skin.photo == expected?.photo) skin else {
                val key = UUID.randomUUID().toString()
                val file = wallFile(key)
                file.parentFile?.mkdirs()
                check(file.createNewFile())
                staged += file
                if (image != null) file.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 93, it)) }
                else wallFile(skin.photo).inputStream().use { source -> file.outputStream().use { source.copyTo(it) } }
                skin.copy(photo = key)
            }
            val icons = (skin.iconImages.keys + skin.draftIcons.keys).associateWith { slot ->
                val bitmap = skin.draftIcons[slot]
                val old = skin.iconImages[slot]
                if (bitmap == null && old != null && expected?.iconImages?.get(slot) == old) return@associateWith old
                val key = UUID.randomUUID().toString()
                val file = iconFile(key)
                file.parentFile?.mkdirs()
                staged += file
                if (bitmap != null) file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                else iconFile(checkNotNull(old)).copyTo(file)
                key
            }
            val record = withPhoto.copy(iconImages = icons, draftIcons = emptyMap())
            withContext(NonCancellable) {
                changeSkin { book ->
                    val saved = if (record.id in themePresets) book.get(record.id) else book.personal[record.id]
                    check(saved == expected)
                    record
                }
                staged.clear()
            }
        } finally { staged.forEach { it.delete() } }
        expected?.iconImages?.forEach { (slot, old) ->
            if (slot in skin.draftIcons || slot !in skin.iconImages) iconFile(old).delete()
        }
        expected?.photo?.takeIf { it.isNotEmpty() && (skin.wall != "photo" || image != null) }?.let { old ->
            // Personal photos are never shared between records.
            runCatching { wallFile(old).delete() }
        }
    }
    true
} catch (e: CancellationException) { throw e } catch (_: Exception) {
    if (feedback != null) feedback.show(getString(R.string.skin_error), error = true)
    else Toast.makeText(this, R.string.skin_error, Toast.LENGTH_LONG).show()
    false
}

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

@Composable
internal fun SkinPreview(skin: Skin, image: Bitmap?, modifier: Modifier, editor: Boolean = false, settingsFirst: Boolean = false) {
    var page by remember(settingsFirst) { mutableIntStateOf(if (settingsFirst) 2 else 0) }
    var large by remember { mutableStateOf(false) }
    val dark = skin.mode.useDarkPalette(isSystemInDarkTheme())
    val chat = skin.palette(if (dark) NightSugar else SugarDsh)
    val settings = page == 2
    val colors = if (settings) skin.settingsPalette(chat) else chat
    Box(modifier.clip(skin.cardShape), contentAlignment = Alignment.TopCenter) {
        val ink = if (settings) {
            Box(Modifier.matchParentSize().background(colors.bgBase))
            WallInk(colors.labelPrimary, colors.labelPrimary)
        } else SkinBackdrop(skin, dark, image, 720, Modifier.matchParentSize())
        CompositionLocalProvider(LocalWallInk provides ink, LocalDshColors provides colors, LocalSkin provides skin,
            LocalSugarSettings provides settings, LocalThemeFont provides themeFont(skin.face)) {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val controls = colors.copy(labelPrimary = ink.top, labelSecondary = ink.top)
                Box(Modifier.fillMaxWidth().padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                    CompositionLocalProvider(LocalDshColors provides controls) {
                        ChoiceStrip(listOf(stringResource(R.string.skin_chat), stringResource(R.string.skin_home),
                            stringResource(R.string.settings)), page, Modifier.padding(horizontal = 48.dp)
                            .widthIn(max = 232.dp).fillMaxWidth(), tabs = true) { page = it }
                    }
                    IconBtn(if (large) R.drawable.dsw_close_outline else R.drawable.dsw_fullscreen_outline, { large = !large },
                        Modifier.align(Alignment.CenterEnd),
                        contentDescription = stringResource(if (large) R.string.skin_shrink else R.string.skin_expand),
                        size = 48.dp, iconSize = 18.dp, tint = controls.labelPrimary)
                }
                if (settings) {
                    Column(Modifier.padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CoreTiles(open = null)
                        OverviewGroup {
                            OverviewRow(stringResource(R.string.skin_title), R.drawable.sugar_palette, null)
                            if (large) OverviewRow(stringResource(R.string.storage_title), R.drawable.dsw_data_outline, null)
                        }
                    }
                    return@Column
                }
                if (large || !editor && (skin.headerFill.isNotEmpty() || skin.header != "capsule")) {
                    TitleCapsule(stringResource(R.string.app_name), Modifier.align(Alignment.CenterHorizontally)
                    .padding(horizontal = 12.dp).titleWidth(skin.header).height(32.dp), plain = skin.header == "plain")
                }
                if (large) Spacer(Modifier.height(110.dp))
                if (page == 1) {
                    DIcon(R.drawable.sugar_mascot, Modifier.align(Alignment.CenterHorizontally), size = 96.dp, tint = Color.Unspecified)
                } else {
                    Column(Modifier.fillMaxWidth().padding(horizontal = skin.margin.dp),
                        verticalArrangement = Arrangement.spacedBy(skin.gap.dp)) {
                        Box(Modifier.align(skin.userAlignment).fillMaxWidth(if (skin.reading) 1f else skin.userWidth / 100f),
                            contentAlignment = if (skin.layout == "chat") Alignment.CenterEnd else Alignment.CenterStart) {
                            Text(stringResource(R.string.skin_hello), Modifier.userSurface(skin, colors), maxLines = 1,
                                style = skin.chatStyle(DshType.chatBody), color = skin.messageInk(true, skin.userFill(), colors))
                        }
                        if (skin.timeline) Text(stringResource(R.string.sugar_activity_tool),
                            Modifier.processIndent(true, false, ink.body), style = DshType.xs13, color = ink.body)
                        ReplySurface {
                            Text(stringResource(R.string.skin_reply), maxLines = 1,
                                style = skin.chatStyle(DshType.chatBody), color = Dsh.colors.labelPrimary)
                        }
                    }
                }
                if (large) Spacer(Modifier.height(110.dp))
                Box(Modifier.padding(horizontal = if (skin.input == "docked") 0.dp else 10.dp)) {
                    ComposerSurface {
                        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            SkinIcon("add", R.drawable.dsw_plus_outline, 18.dp, Dsh.colors.labelPrimary,
                                surface = skin.composerColor(colors))
                            Text(stringResource(R.string.skin_input), Modifier.weight(1f).padding(start = 8.dp), maxLines = 1,
                                color = Dsh.colors.labelSecondary, style = skin.chatStyle(DshType.chatInput))
                            Box(Modifier.size(30.dp).background(Dsh.colors.brandPrimary, androidx.compose.foundation.shape.CircleShape),
                                contentAlignment = Alignment.Center) {
                                SkinIcon("send", R.drawable.sugar_send_arrow, 18.dp, Dsh.colors.labelOnPrimary,
                                    surface = Dsh.colors.brandPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
}
