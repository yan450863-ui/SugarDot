package io.github.jackwener.dsh.core.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.data.Skin

internal val Skin.cardShape get() = cardShape(26)
internal fun Skin.cardShape(default: Int) = cardFrame.shape(RoundedCornerShape((corner ?: default).dp))

internal fun Skin.settingsPalette(base: DshColors): DshColors {
    val colors = if (base.isDark) base else palette(SettingsDsh)
    if (settingsFill.isEmpty()) return colors
    val fill = settingsFill.skinColor()
    return barPalette(colors, fill).copy(bgBase = fill)
}

@Composable
internal fun SkinCardContent(content: @Composable () -> Unit) {
    val skin = LocalSkin.current
    val c = Dsh.colors
    if (skin.cardFill.isEmpty()) {
        content()
        return
    }
    val fill = skin.cardFill.skinColor()
    val colors = skin.barPalette(c, fill).let {
        it.copy(bgLayer1 = fill, labelTertiary = it.labelTertiary.readableOn(fill, 3f),
            borderL2 = fill.contrastInk().copy(alpha = .18f))
    }
    CompositionLocalProvider(LocalDshColors provides colors, LocalContentColor provides colors.labelPrimary, content = content)
}
