package io.github.jackwener.dsh.core.designsystem

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalDraftIcons = compositionLocalOf<Map<String, Bitmap>> { emptyMap() }

@Composable
internal fun SkinIcon(
    slot: String?, res: Int, size: Dp, tint: Color, modifier: Modifier = Modifier,
    description: String? = null, enabled: Boolean = true, surface: Color = Dsh.colors.bgLayer1,
    crystal: CrystalGlyph? = null,
) {
    val skin = LocalSkin.current
    val id = skin.iconImages[slot]
    val context = LocalContext.current
    val bitmap = LocalDraftIcons.current[slot] ?: if (id == null) null else key(id) {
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
