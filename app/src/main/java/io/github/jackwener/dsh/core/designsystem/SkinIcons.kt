package io.github.jackwener.dsh.core.designsystem

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import io.github.jackwener.dsh.core.data.Skin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

@Composable
internal fun SkinIcon(
    slot: String?, res: Int, size: Dp, tint: Color, modifier: Modifier = Modifier,
    description: String? = null, enabled: Boolean = true, surface: Color = Dsh.colors.bgLayer1,
    crystal: CrystalGlyph? = null,
) {
    val skin = LocalSkin.current
    val id = skin.iconImages[slot]
    val context = LocalContext.current
    val bitmap = skin.draftIcons[slot] ?: if (id == null) null else key(id) {
        produceState<Bitmap?>(null) {
            value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(context.iconFile(id).path) }
        }.value
    }
    if (bitmap != null) {
        Image(bitmap.asImageBitmap(), description, modifier.size(size).clip(Radius.sm).alpha(if (enabled) 1f else .38f),
            contentScale = ContentScale.Crop)
        return
    }
    val color = when {
        !enabled -> tint
        skin.iconTint.isNotEmpty() -> skin.iconTint.skinColor().readableOn(surface, 3f)
        skin.iconStyle == "outline" && LocalSugarSettings.current -> Dsh.colors.labelPrimary
        else -> tint
    }
    if (crystal != null && skin.iconStyle == "original") {
        CrystalIcon(crystal, modifier.size(size), if (skin.iconTint.isEmpty()) Color.Unspecified else color)
    } else DIcon(res, modifier, size, color, description)
}
