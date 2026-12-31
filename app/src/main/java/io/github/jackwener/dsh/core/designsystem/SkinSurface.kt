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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.*
import io.github.jackwener.dsh.feature.conversation.decodePreview
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

internal val LocalSkin = compositionLocalOf { Skin() }
internal val LocalThemeLibrary = compositionLocalOf<ThemeLibrary?> { null }
internal val Skin.cardShape get() = RoundedCornerShape(corner.dp)
internal fun String.skinColor() = Color(0xff000000L or drop(1).toLong(16))
internal fun Color.contrastInk() = if (luminance() > .179f) Color.Black else Color.White
internal fun Skin.chatStyle(original: TextStyle) = if (id == "glow" && this == Skin(mode = mode)) original else original.copy(
    fontFamily = when (face) { "mono" -> FontFamily.Monospace; "serif" -> FontFamily.Serif; else -> FontFamily.Default },
    fontSize = size.sp, lineHeight = (size * leading / 100f).sp,
)

internal fun Skin.palette(c: DshColors): DshColors {
    var tint = accent.skinColor()
    val ink = if (c.isDark) Color.White else Color.Black
    // Keep accent text legible on neutral surfaces even with extreme user colors.
    for (step in 1..20) {
        if (if (c.isDark) tint.luminance() >= .32f else tint.luminance() <= .118f) break
        tint = lerp(tint, ink, .12f)
    }
    return c.copy(brandPrimary = tint, labelOnPrimary = tint.contrastInk(), business = tint, info = tint,
        link = tint, bubble = bubble.skinColor(), selector = lerp(c.bgLayer1, tint, .12f),
        bgBase = lerp(c.bgBase, tint, .035f), borderL2 = tint.copy(alpha = maxOf(.16f, c.borderL2.alpha)))
}

@Composable
internal fun Modifier.replyBubble(): Modifier {
    val skin = LocalSkin.current
    return if (!skin.boxed) this else clip(RoundedCornerShape(skin.radius.dp)).background(Dsh.colors.bgLayer1.copy(alpha = .94f)).padding(12.dp)
}

private val scenic = mapOf("meadow" to R.drawable.theme_v3_meadow, "lake" to R.drawable.theme_v3_lake,
    "night" to R.drawable.theme_v3_night, "dusk" to R.drawable.theme_v3_dusk, "coast" to R.drawable.theme_v3_coast)

private fun Context.wallFile(key: String): File {
    require(UUID.fromString(key).toString() == key)
    val target = File(filesDir.canonicalFile, "theme-v3/$key.jpg")
    require(target.canonicalFile == target)
    return target
}

internal suspend fun Context.saveSkin(skin: Skin, expected: Skin?, image: Bitmap? = null,
    feedback: FeedbackState? = null): Boolean = try {
    withContext(Dispatchers.IO) {
        var staged: File? = null
        try {
            val record = if (skin.wall != "photo") skin.copy(photo = "") else if (image == null) skin else {
                val key = UUID.randomUUID().toString()
                val file = wallFile(key)
                file.parentFile?.mkdirs()
                check(file.createNewFile())
                staged = file
                file.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 93, it)) }
                skin.copy(photo = key)
            }
            withContext(NonCancellable) {
                changeSkin { book ->
                    val saved = if (record.id in themePresets) book.get(record.id) else book.personal[record.id]
                    check(saved == expected)
                    record
                }
                staged = null
            }
        } finally { staged?.delete() }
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

@Composable
internal fun SkinBackdrop(skin: Skin, dark: Boolean, draft: Bitmap? = null, edge: Int = 1800) {
    val context = LocalContext.current
    val neutral = if (dark) Color(0xff111523) else Color(0xfff8faff)
    val base = lerp(neutral, skin.base.skinColor(), (if (dark) .2f else .42f) * skin.opacity / 100f)
    Box(Modifier.fillMaxSize().background(base)) {
        if (skin.wall == "glow") {
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(
                lerp(base, Color(0xffa6deff), skin.opacity / 250f), base, neutral))))
        } else if (skin.wall != "plain") {
            key(skin.wall, skin.photo, draft, edge) {
                val original by produceState<Bitmap?>(null) {
                    value = withContext(Dispatchers.IO) {
                        runCatching {
                            if (skin.wall == "photo" && draft != null) draft else {
                                val source = if (skin.wall == "photo") ImageDecoder.createSource(context.wallFile(skin.photo))
                                    else ImageDecoder.createSource(context.resources, scenic.getValue(skin.wall))
                                decodePreview(source, edge)
                            }
                        }.getOrNull()
                    }
                }
                original?.let { bitmap ->
                    val blur = skin.blur
                    val image = remember(bitmap, blur) {
                        if (android.os.Build.VERSION.SDK_INT >= 31 || blur == 0) bitmap else
                            Bitmap.createScaledBitmap(bitmap, maxOf(1, bitmap.width / (blur + 1)), maxOf(1, bitmap.height / (blur + 1)), true)
                    }
                    Image(image.asImageBitmap(), null, Modifier.fillMaxSize().blur(blur.dp),
                        contentScale = ContentScale.Crop, alignment = BiasAlignment(skin.position / 50f - 1f, 0f),
                        alpha = skin.opacity / 100f * (if (skin.boxed) .9f else .21f) * (if (dark && skin.wall != "night") .55f else 1f))
                }
            }
        }
    }
}

@Composable
internal fun SkinPreview(skin: Skin, image: Bitmap?, modifier: Modifier, editor: Boolean = false) {
    var home by remember { mutableStateOf(false) }
    var large by remember { mutableStateOf(false) }
    val dark = skin.mode.useDarkPalette(isSystemInDarkTheme())
    val colors = skin.palette(if (dark) NightSugar else SugarDsh)
    val shape = RoundedCornerShape(skin.radius.dp)
    Box(modifier.clip(skin.cardShape), contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize()) { SkinBackdrop(skin, dark, image, 720) }
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (editor) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.background(colors.floating.copy(alpha = .8f), Radius.xl).padding(3.dp)) {
                        listOf(R.string.skin_chat, R.string.skin_home).forEachIndexed { index, label ->
                            val selected = home == (index == 1)
                            Text(stringResource(label), Modifier.background(if (selected) colors.floating else Color.Transparent, Radius.lg)
                                .pressable({ home = index == 1 }, Radius.lg).padding(horizontal = 12.dp, vertical = 7.dp),
                                color = colors.labelPrimary, style = DshType.xs13m)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    IconBtn(if (large) R.drawable.dsw_close_outline else R.drawable.dsw_fullscreen_outline, { large = !large },
                        Modifier.background(colors.floating.copy(alpha = .85f), Radius.xl),
                        stringResource(if (large) R.string.skin_shrink else R.string.skin_expand), tint = colors.labelPrimary)
                }
            }
            if (large) Spacer(Modifier.height(110.dp))
            if (home) {
                DIcon(R.drawable.sugar_mascot, Modifier.align(Alignment.CenterHorizontally), size = 96.dp, tint = Color.Unspecified)
            } else {
                Text(stringResource(R.string.skin_hello), Modifier.align(Alignment.End).background(colors.bubble, shape).padding(10.dp),
                    style = skin.chatStyle(DshType.chatBody), color = colors.bubble.contrastInk())
                Text(stringResource(R.string.skin_reply), Modifier.background(if (skin.boxed) colors.bgLayer1 else Color.Transparent, shape).padding(10.dp),
                    style = skin.chatStyle(DshType.chatBody), color = colors.labelPrimary)
            }
            if (large) Spacer(Modifier.height(110.dp))
            if (editor) Row(Modifier.fillMaxWidth().background(colors.floating, skin.cardShape).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(" ＋  " + stringResource(R.string.skin_input), Modifier.weight(1f), color = colors.labelSecondary, style = skin.chatStyle(DshType.chatInput))
                DIcon(R.drawable.sugar_send_arrow, Modifier.background(colors.brandPrimary, RoundedCornerShape(50)).padding(5.dp), tint = colors.labelOnPrimary)
            }
        }
    }
}
