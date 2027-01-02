package io.github.jackwener.dsh.core.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.jackwener.dsh.core.data.ThemeMode
import io.github.jackwener.dsh.core.data.skinBooks
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember

private fun style(size: Int, line: Int, weight: Int = 400, family: FontFamily = FontFamily.Default) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = FontWeight(weight), fontFamily = family)

/** dsh `--dsw-font-*` scale plus the markdown/code tokens (docs/design-tokens.md). */
object DshType {
    val display30 = style(30, 38, 650)
    val xl24 = style(24, 32, 600)
    val l20 = style(20, 28, 500)
    val base16 = style(16, 24)
    val base16m = style(16, 24, 500)
    val s14 = style(14, 22)
    val s14m = style(14, 22, 500)
    val xs13 = style(13, 20)
    val xs13m = style(13, 20, 500)
    val xxs12 = style(12, 18)
    val xxs12m = style(12, 18, 500)
    val xxxs11 = style(11, 14)
    val xxxs11m = style(11, 14, 500)
    val tiny10 = style(10, 16)
    /** Process rows (DisclosureRow): 13/24. */
    val row13 = style(13, 24)
    val body = style(16, 26)
    val chatBody = body
    val chatInput = style(15, 23)
    val mono11 = style(11, 16, family = FontFamily.Monospace)
    val mono12 = style(12, 19, family = FontFamily.Monospace)
    val mono13 = style(13, 20, family = FontFamily.Monospace)
}

// Keep keyboard focus, hover and drag feedback on Material controls without the tap flash.
private val ControlFeedback = RippleConfiguration(
    rippleAlpha = RippleAlpha(draggedAlpha = .16f, focusedAlpha = .12f, hoveredAlpha = .08f, pressedAlpha = 0f),
)

private val M3Typography = Typography(
    headlineMedium = style(28, 36, 600),
    headlineSmall = DshType.xl24,
    titleLarge = DshType.l20,
    titleMedium = DshType.base16m,
    titleSmall = DshType.s14m,
    bodyLarge = DshType.base16,
    bodyMedium = DshType.s14,
    bodySmall = DshType.xs13,
    labelLarge = DshType.s14m,
    labelMedium = DshType.xxs12m,
    labelSmall = DshType.xxxs11m,
)

/** dsh radius tiers (docs/ui-radius.md). */
object Radius {
    val xs = RoundedCornerShape(4.dp)
    val sm = RoundedCornerShape(8.dp)
    val tile = RoundedCornerShape(10.dp)
    val md = RoundedCornerShape(12.dp)
    val lg = RoundedCornerShape(16.dp)
    val xl = RoundedCornerShape(22.dp)
    val panel = RoundedCornerShape(30.dp)
}

private val M3Shapes = Shapes(extraSmall = Radius.xs, small = Radius.sm, medium = Radius.md, large = Radius.lg, extraLarge = Radius.panel)

/** The DSH hairline: 0.5 px borders become 0.5 dp. */
val Hairline = 0.5.dp

internal fun ThemeMode.useDarkPalette(systemDark: Boolean): Boolean = when (this) {
    ThemeMode.System -> systemDark
    ThemeMode.Light -> false
    ThemeMode.Dark -> true
}

@Composable
fun DshTheme(mode: ThemeMode = ThemeMode.System, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val library = remember(context) { context.skinBooks() }.collectAsState(initial = null).value
    val trial = remember(library?.current) { androidx.compose.runtime.mutableStateOf<SkinDraft?>(null) }
    val skin = trial.value?.skin ?: library?.current ?: io.github.jackwener.dsh.core.data.Skin(mode = mode)
    val dark = skin.mode.useDarkPalette(androidx.compose.foundation.isSystemInDarkTheme())
    val colors = remember(skin, dark) { skin.palette(if (dark) NightSugar else SugarDsh) }
    // System-bar icons follow the in-app theme, not the system night mode (enableEdgeToEdge's default).
    val prefs = context.getSharedPreferences("visual-web", 0)
    val night = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(prefs.getBoolean("readingNight", false)) }
    val preset = androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(prefs.getInt("reading", 1)) }
    androidx.compose.runtime.DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (key == "readingNight") night.value = p.getBoolean(key, false)
            if (key == "reading") preset.intValue = p.getInt(key, 1)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val view = LocalView.current
    if (!view.isInEditMode) DisposableEffect(view, dark) {
        context.findActivity()?.window?.let { w ->
            WindowCompat.getInsetsController(w, view).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        }
        onDispose { }
    }
    CompositionLocalProvider(
        LocalRippleConfiguration provides ControlFeedback,
        LocalThemeLibrary provides library,
        LocalSkinTrial provides trial,
        LocalSkinImages provides skinImages(skin.images, trial.value?.images.orEmpty()),
        LocalSkin provides skin,
        LocalThemeFont provides themeFont(skin.face),
        LocalDshColors provides colors,
        LocalReading provides preset.intValue,
        LocalReadingNight provides night.value,
        LocalTextSelectionColors provides TextSelectionColors(colors.business, Color(0x663B82F6)),
    ) {
        MaterialTheme(colorScheme = schemeOf(colors), typography = M3Typography, shapes = M3Shapes, content = content)
    }
}

internal val LocalReadingNight = androidx.compose.runtime.compositionLocalOf { false }
internal val LocalReading = androidx.compose.runtime.compositionLocalOf { 1 }
internal val replyGap @Composable get() = LocalSkin.current.paragraph.dp
internal fun headingExtra(level: Int) = when (level) {
    1 -> 13.dp
    2 -> 11.dp
    3 -> 9.dp
    4 -> 6.dp
    else -> 0.dp
}

internal fun readingStyle(index: Int) = when (index) {
    0 -> DshType.body.copy(fontSize = 15.sp, lineHeight = 24.sp)
    2 -> DshType.body.copy(fontSize = 17.sp, lineHeight = 28.sp)
    else -> DshType.body.copy(lineHeight = 26.sp)
}

object Dsh {
    val colors: DshColors
        @Composable @ReadOnlyComposable get() = LocalDshColors.current
}

@Composable
internal fun SettingsTheme(content: @Composable () -> Unit) {
    val colors = LocalSkin.current.settingsPalette(Dsh.colors)
    CompositionLocalProvider(LocalDshColors provides colors, LocalSugarSettings provides true) {
        MaterialTheme(colorScheme = schemeOf(colors), content = content)
    }
}

fun android.content.Context.findActivity(): android.app.Activity? {
    var c: android.content.Context? = this
    while (c is android.content.ContextWrapper) { if (c is android.app.Activity) return c; c = c.baseContext }
    return null
}
