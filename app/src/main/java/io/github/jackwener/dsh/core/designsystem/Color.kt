package io.github.jackwener.dsh.core.designsystem

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

// Ported from DeepSeek Harness ui-theme design-platform.css (docs/design-tokens.md).

/** The DSH alias palette. Feature code reads these through [Dsh.colors]; M3 roles are derived from them. */
@Immutable
data class DshColors(
    val isDark: Boolean,
    // labels
    val labelPrimary: Color,
    val labelSecondary: Color,
    val labelTertiary: Color,
    val labelCaption: Color,
    val labelDimmed: Color,
    val labelOnPrimary: Color,
    val labelShimmer: Color,
    val deepDiving: Color,
    val deepDivingShimmer: Color,
    val link: Color,
    val menuIcon: Color,
    // surfaces
    val bgBase: Color,
    val bgLayer1: Color,
    val bgLayer2: Color,
    val bgLayer3: Color,
    val bgModule: Color,
    val bgSkeleton: Color,
    val sidebar: Color,
    val sidebarActive: Color,
    val bubble: Color,
    val inputMajor: Color,
    val selector: Color,
    val codeBlock: Color,
    val codeBanner: Color,
    val inlineCode: Color,
    val menuFill: Color,
    val toastBg: Color,
    // borders
    val borderL1: Color,
    val borderL2: Color,
    val borderL3: Color,
    val borderL4: Color,
    // brand / buttons / interaction
    val brandPrimary: Color,
    val buttonPrimaryDimmed: Color,
    val info: Color,
    val floating: Color,
    val hover: Color,
    val pressed: Color,
    val hoverSolid: Color,
    val hoverDanger: Color,
    val switchThumbOff: Color,
    val business: Color,
    val businessTertiary: Color,
    // status
    val error: Color,
    val errorSecondary: Color,
    val success: Color,
    val successSecondary: Color,
    val successTertiary: Color,
    val warn: Color,
    val warnSecondary: Color,
    val warnLabel: Color,
    val warnTertiary: Color,
    val amber: Color,
    val idle: Color,
    val diffAdded: Color,
    val diffDeleted: Color,
    val scrim: Color,
    // Context meter segment colors
    val kindSystem: Color,
    val kindTools: Color,
    val kindMessages: Color,
    val controlTint: Color = Color.Unspecified,
) {
    // Ink for compact actions on light tinted surfaces. Decorative fills keep their own hues.
    val actionInk: Color get() = if (controlTint != Color.Unspecified) controlTint else if (isDark) link else Color(0xFF194DAF)
    val positiveInk: Color get() = if (isDark) success else Color(0xFF086344)
    val selectionAccent: Color get() = if (controlTint != Color.Unspecified) controlTint else if (isDark) Color(0xFF9EC5FF) else Color(0xFF2459CE)
    val onSelectionAccent: Color get() = if (controlTint != Color.Unspecified) labelOnPrimary else if (isDark) Color(0xFF10254A) else Color.White
    val controlThumb: Color get() = if (controlTint != Color.Unspecified) onSelectionAccent else Color.White
    val selectedFill: Color get() = if (controlTint != Color.Unspecified) lerp(bgLayer1, controlTint, .12f) else if (isDark) Color(0xFF203E69) else Color(0xFFDBEAFE)
    val selectedInk: Color get() = if (controlTint != Color.Unspecified) labelPrimary else if (isDark) Color(0xFFDBEAFE) else Color(0xFF1E40AF)
}

val LightDsh = DshColors(
    isDark = false,
    labelPrimary = Color(0xFF0F1115), labelSecondary = Color(0xFF61666B), labelTertiary = Color(0xFF81858C), labelCaption = Color(0xFFADB2B8),
    labelDimmed = Color(0xFFE1E5EE), labelOnPrimary = Color(0xFFFFFFFF), labelShimmer = Color(0x4D000000),
    deepDiving = Color(0xFF345EBA), deepDivingShimmer = Color(0xFF243D80), link = Color(0xFF4176E6), menuIcon = Color(0xFF353638),
    bgBase = Color(0xFFFFFFFF), bgLayer1 = Color(0xFFFFFFFF), bgLayer2 = Color(0xFFFFFFFF), bgLayer3 = Color(0xFFFFFFFF),
    bgModule = Color(0xFFF5F6F7), bgSkeleton = Color(0x0A000000), sidebar = Color(0xFFF9FAFB), sidebarActive = Color(0xFFEBEEF2),
    bubble = Color(0xFFEDF3FE), inputMajor = Color(0xFFFFFFFF), selector = Color(0xFFF5F6F7),
    codeBlock = Color(0xFFF9FAFB), codeBanner = Color(0xFFF9FAFB), inlineCode = Color(0xFFFAFAFA), menuFill = Color(0xF0F8F9FA),
    toastBg = Color(0xFF353638),
    borderL1 = Color(0x0A000000), borderL2 = Color(0x1A000000), borderL3 = Color(0x1F000000), borderL4 = Color(0x29000000),
    brandPrimary = Color(0xFF0F1115), buttonPrimaryDimmed = Color(0xFFEBEEF2), info = Color(0xFF4176E6), floating = Color(0xFFFFFFFF),
    hover = Color(0x0F263148), pressed = Color(0x1A263148), hoverSolid = Color(0xFFF1F3F5), hoverDanger = Color(0x0DEC1313),
    switchThumbOff = Color(0xFFFFFFFF), business = Color(0xFF4176E6), businessTertiary = Color(0xFFE4EDFD),
    error = Color(0xFFEC1313), errorSecondary = Color(0xFFF25A5A), success = Color(0xFF22C55E), successSecondary = Color(0xFF4ED17E),
    successTertiary = Color(0xFFE6FAED), warn = Color(0xFFF59E0B), warnSecondary = Color(0xFFF7AD31), warnLabel = Color(0xFFDD8629),
    warnTertiary = Color(0xFFFEF5E7), amber = Color(0xFFDD8629), idle = Color(0xFFD4D4D4),
    diffAdded = Color(0x1422C55E), diffDeleted = Color(0x14EC1313), scrim = Color(0x3D000000),
    kindSystem = Color(0xFFADB2B8), kindTools = Color(0xFFA78BFA), kindMessages = Color(0xFF4D93F8),
)

internal val SugarDsh = LightDsh.copy(
    labelPrimary = Color(0xFF14161C), labelSecondary = Color(0xFF424E63), labelTertiary = Color(0xFF515D71),
    labelCaption = Color(0xFF505D73), link = Color(0xFF194DAF),
    bgBase = Color(0xFFF5F7FC), bgLayer1 = Color(0xFFFFFFFF), bgLayer2 = Color(0xFFFFFFFF), bgLayer3 = Color(0xFFEEF2F8),
    sidebar = Color(0xFFF0F3FA), sidebarActive = Color(0xFFE5EDFF), bubble = Color(0xFFE7EEFF),
    selector = Color(0xFFEDF3FF), buttonPrimaryDimmed = Color(0xFFE1E7F2), brandPrimary = Color(0xFF2459CE),
    businessTertiary = Color(0xFFE1EAFF),
    business = Color(0xFF1D54BB), info = Color(0xFF1D54BB), idle = Color(0xFFBAC3D5), inlineCode = Color.White,
    success = Color(0xFF0A7453), warn = Color(0xFF865D20), warnLabel = Color(0xFF865D20), error = Color(0xFFB52D22),
)

/** Opaque chat surfaces from the approved SugarDot frontend direction. */
internal object SugarChatSurface {
    val background = Color(0xFFF3F6FB)
    val title = Color(0xFFFFFFFF)
    val composer = Color(0xFFFFFFFF)
    val detail = Color(0xFFEDF2F9)
}

/** Flat rows and compact typography are specific to the Settings screens. */
internal val LocalSugarSettings = staticCompositionLocalOf { false }

/** A distinct cool canvas separates white settings rows from tinted shortcuts. */
internal val SettingsDsh = SugarDsh.copy(
    borderL1 = Color(0x17203658), borderL2 = Color(0x30203658), borderL3 = Color(0x40203658),
    borderL4 = Color(0x55203658), bgBase = Color(0xFFEAF0F8), bgLayer1 = Color.White, bgLayer2 = Color.White,
    bgLayer3 = Color(0xFFE9EEF6), bgModule = Color.White, inputMajor = Color(0xFFF8FAFD), selector = Color(0xFFE8F0FF),
    sidebarActive = Color(0xFFDDE8FF), buttonPrimaryDimmed = Color(0xFFDCE4F3),
)

val DarkDsh = DshColors(
    isDark = true,
    labelPrimary = Color(0xFFF9FAFB), labelSecondary = Color(0xFFCFD3D6), labelTertiary = Color(0xFFADB2B8), labelCaption = Color(0xFF81858C),
    labelDimmed = Color(0xFF43454A), labelOnPrimary = Color(0xFF0F1115), labelShimmer = Color(0x73FFFFFF),
    deepDiving = Color(0xFF7D9ADF), deepDivingShimmer = Color(0xFF8ABCFE), link = Color(0xFF7AAAFF), menuIcon = Color(0xFFEBEEF2),
    bgBase = Color(0xFF151517), bgLayer1 = Color(0xFF232324), bgLayer2 = Color(0xFF2C2C2E), bgLayer3 = Color(0xFF353638),
    bgModule = Color(0xFF353638), bgSkeleton = Color(0x14FFFFFF), sidebar = Color(0xFF1B1B1C), sidebarActive = Color(0xFF43454A),
    bubble = Color(0xFF2C2C2E), inputMajor = Color(0xFF2C2C2E), selector = Color(0xFF353638),
    codeBlock = Color(0xFF1B1B1C), codeBanner = Color(0xFF2C2C2E), inlineCode = Color(0xFF292929), menuFill = Color(0xF0303136),
    toastBg = Color(0xFF43454A),
    borderL1 = Color(0x0FFFFFFF), borderL2 = Color(0x1FFFFFFF), borderL3 = Color(0x29FFFFFF), borderL4 = Color(0x33FFFFFF),
    brandPrimary = Color(0xFFF9FAFB), buttonPrimaryDimmed = Color(0xFF43454A), info = Color(0xFF7AAAFF), floating = Color(0xFF2C2C2E),
    hover = Color(0x14FFFFFF), pressed = Color(0x24FFFFFF), hoverSolid = Color(0xFF353638), hoverDanger = Color(0x26F25A5A),
    switchThumbOff = Color(0xFFADB2B8), business = Color(0xFF7AAAFF), businessTertiary = Color(0xFF34415B),
    error = Color(0xFFF25A5A), errorSecondary = Color(0xFFF25A5A), success = Color(0xFF22C55E), successSecondary = Color(0xFF4ED17E),
    successTertiary = Color(0xFF233C2C), warn = Color(0xFFF59E0B), warnSecondary = Color(0xFFF7AD31), warnLabel = Color(0xFFDD8629),
    warnTertiary = Color(0xFF27241F), amber = Color(0xFFDD8629), idle = Color(0xFF545557),
    diffAdded = Color(0x1F22C55E), diffDeleted = Color(0x1FF25A5A), scrim = Color(0x80000000),
    kindSystem = Color(0xFFADB2B8), kindTools = Color(0xFFA78BFA), kindMessages = Color(0xFF4D93F8),
)

internal val NightActionFill = Color(0xFF285DBB)
internal val NightActionInk = Color(0xFFDDE6EE)

/** Low-glare reading surfaces, with a separate accent range for controls and code. */
internal val NightSugar = DarkDsh.copy(
    switchThumbOff = Color(0xFFDDE3ED),
    bgBase = Color(0xFF13161B), sidebar = Color(0xFF161C26), sidebarActive = Color(0xFF303C51),
    bgLayer1 = Color(0xFF1D2430), bgLayer2 = Color(0xFF222A37), bgLayer3 = Color(0xFF2A3343),
    bgModule = Color(0xFF1C2330), floating = Color(0xFF222B39), inputMajor = Color(0xFF19212D),
    menuFill = Color(0xFF232C3B), selector = Color(0xFF303D51), bubble = Color(0xFF29384C),
    labelPrimary = Color(0xFFCCD2DB), labelSecondary = Color(0xFFB6BCC6), labelTertiary = Color(0xFFA2ACBA),
    labelCaption = Color(0xFF93A3BD), labelDimmed = Color(0xFF7888A2),
    brandPrimary = Color(0xFF93B1DD), info = Color(0xFF98B7E4), business = Color(0xFF98B7E4),
    link = Color(0xFFA5C4E5), codeBlock = Color(0xFF202B3B), codeBanner = Color(0xFF29364A),
    menuIcon = Color(0xFFC1C9D6), labelShimmer = Color(0x35D6DFED),
    hover = Color(0x1196AFD0), pressed = Color(0x2196AFD0), hoverSolid = Color(0xFF2C3645),
    buttonPrimaryDimmed = Color(0xFF313B4B), toastBg = Color(0xFF303B4C),
    kindTools = Color(0xFFB9A6DE), kindMessages = Color(0xFF94B4E0), kindSystem = Color(0xFFA4B0C0),
    warn = Color(0xFFE1B477), warnLabel = Color(0xFFE3BD88), amber = Color(0xFFDCB176),
    diffAdded = Color(0x247ACBAE), diffDeleted = Color(0x27ED9692),
    inlineCode = Color(0xFF293343), success = Color(0xFF7ACBAE), error = Color(0xFFED9692),
)

internal fun schemeOf(c: DshColors) = if (c.isDark) darkColorScheme(
    primary = c.brandPrimary, onPrimary = c.labelOnPrimary, primaryContainer = c.buttonPrimaryDimmed, onPrimaryContainer = c.labelPrimary,
    secondary = c.business, onSecondary = c.labelOnPrimary, secondaryContainer = c.businessTertiary, onSecondaryContainer = c.labelPrimary,
    tertiary = Color(0xFF5686FE), background = c.bgBase, onBackground = c.labelPrimary, surface = c.bgBase, onSurface = c.labelPrimary,
    onSurfaceVariant = c.labelSecondary, surfaceDim = c.sidebar, surfaceContainerLowest = c.bgBase, surfaceContainerLow = c.bgLayer1,
    surfaceContainer = c.bgLayer2, surfaceContainerHigh = c.bgLayer3, surfaceContainerHighest = c.bgModule, surfaceVariant = c.hoverSolid,
    inverseSurface = c.toastBg, inverseOnSurface = Color.White, inversePrimary = Color(0xFF4176E6), outline = c.borderL4, outlineVariant = c.borderL2,
    error = c.error, onError = c.labelOnPrimary, errorContainer = Color(0xFF570C0C), onErrorContainer = Color(0xFFFEE2E2), scrim = c.scrim,
    surfaceTint = Color.Transparent,
) else lightColorScheme(
    primary = c.brandPrimary, onPrimary = c.labelOnPrimary, primaryContainer = c.buttonPrimaryDimmed, onPrimaryContainer = c.labelPrimary,
    secondary = c.business, onSecondary = Color.White, secondaryContainer = c.businessTertiary, onSecondaryContainer = Color(0xFF0E3074),
    tertiary = Color(0xFF4176E6), background = c.bgBase, onBackground = c.labelPrimary, surface = c.bgBase, onSurface = c.labelPrimary,
    onSurfaceVariant = c.labelSecondary, surfaceDim = c.sidebar, surfaceContainerLowest = c.bgBase, surfaceContainerLow = c.bgLayer1,
    surfaceContainer = c.bgLayer2, surfaceContainerHigh = c.bgLayer3, surfaceContainerHighest = c.bgModule, surfaceVariant = c.hoverSolid,
    inverseSurface = c.toastBg, inverseOnSurface = Color.White, inversePrimary = Color(0xFF7AAAFF), outline = c.borderL4, outlineVariant = c.borderL2,
    error = c.error, onError = Color.White, errorContainer = Color(0xFFFEE2E2), onErrorContainer = Color(0xFF7F1D1D), scrim = c.scrim,
    surfaceTint = Color.Transparent,
)

val LocalDshColors = staticCompositionLocalOf { LightDsh }
