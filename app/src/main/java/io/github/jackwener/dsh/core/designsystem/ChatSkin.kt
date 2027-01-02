package io.github.jackwener.dsh.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.data.Skin

internal val Skin.userAlignment get() = if (layout == "chat") Alignment.End else Alignment.Start
// In reversed chats, keep short replies against the right edge even at 100% maximum width.
internal val replyContentWidth @Composable get() =
    if (LocalSkin.current.layout == "reverse") Modifier else Modifier.fillMaxWidth()
internal val Skin.userMaxWidth @Composable get() =
    (LocalConfiguration.current.screenWidthDp * (if (reading) 1f else userWidth / 100f)).dp
internal val Skin.composerRadius get() = inputRadius ?: if (input == "docked") 0 else 26
internal val Skin.composerShadow get() = when (input) { "floating" -> 9.dp; "docked" -> 0.dp; else -> 2.dp }
internal fun Skin.composerColor(c: DshColors) = when {
    inputFill.isNotEmpty() -> inputFill.skinColor()
    c.isDark -> c.floating
    else -> SugarChatSurface.composer
}.copy(alpha = inputAlpha / 100f)

internal fun Skin.titleColor(c: DshColors, plain: Boolean) = when {
    plain -> Color.Transparent
    headerFill.isNotEmpty() -> headerFill.skinColor()
    c.isDark -> c.bgLayer1
    else -> SugarChatSurface.title
}

internal fun Skin.barPalette(c: DshColors, fill: Color): DshColors {
    val surface = fill.compositeOver(wallColor(c.isDark))
    val dark = surface.contrastInk() == Color.White
    val colors = if (dark == c.isDark) c else palette(if (dark) NightSugar else SugarDsh)
    return colors.copy(labelPrimary = colors.labelPrimary.readableOn(surface),
        labelSecondary = colors.labelSecondary.readableOn(surface), info = colors.info.readableOn(surface))
}
internal fun Modifier.composerPadding(skin: Skin, action: Boolean = false) =
    if (skin.input == "docked" && !action) this else padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
private fun Modifier.composerInset(skin: Skin) =
    if (skin.input == "floating") padding(horizontal = 8.dp, vertical = 6.dp) else this
internal fun Modifier.titleWidth(header: String) =
    if (header == "wide") fillMaxWidth() else widthIn(max = 248.dp).fillMaxWidth(.9f)

@Composable
internal fun ComposerSurface(modifier: Modifier = Modifier, active: Boolean = false, content: @Composable () -> Unit) {
    val skin = LocalSkin.current
    val c = Dsh.colors
    val fill = skin.composerColor(c)
    val colors = if (skin.inputFill.isEmpty()) c else skin.barPalette(c, fill)
    Surface(Modifier.composerInset(skin).then(modifier), shape = RoundedCornerShape(skin.composerRadius.dp), color = fill,
        contentColor = colors.labelPrimary, shadowElevation = skin.composerShadow,
        border = BorderStroke(Hairline, if (active) colors.info.copy(alpha = .4f) else colors.borderL1)) {
        CompositionLocalProvider(LocalDshColors provides colors, content = content)
    }
}

internal fun Modifier.processIndent(timeline: Boolean, grouped: Boolean, ink: Color): Modifier {
    if (!grouped && !timeline) return this
    return drawBehind {
        val x = 8.dp.toPx()
        drawLine(ink.copy(alpha = .3f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
        if (timeline) drawCircle(ink, if (grouped) 2.dp.toPx() else 3.dp.toPx(),
            Offset(x, minOf(size.height / 2f, 16.dp.toPx())))
    }.padding(start = if (timeline && grouped) 34.dp else 22.dp)
}

internal fun Color.readableOn(fill: Color, minimum: Float = 4.5f): Color {
    val a = luminance() + .05f
    val b = fill.luminance() + .05f
    return if (maxOf(a, b) / minOf(a, b) >= minimum) this else fill.contrastInk()
}

internal fun Skin.userFill() = if (showUserBox) bubble.skinColor().copy(alpha = userAlpha / 100f) else Color.Transparent
internal fun Skin.messageInk(user: Boolean, fill: Color, colors: DshColors): Color {
    val hex = if (user) userInk else replyInk
    val background = fill.compositeOver(wallColor(colors.isDark))
    val normal = when {
        !user || !showUserBox -> colors.labelPrimary
        colors.isDark -> Color(0xFFDDE3ED)
        else -> background.contrastInk()
    }
    return (if (hex.isEmpty()) normal else hex.skinColor()).readableOn(background)
}

@Composable
internal fun Modifier.userSurface(skin: Skin, c: DshColors): Modifier {
    if (skin.reading) return drawBehind {
        drawLine(c.selectionAccent, Offset.Zero, Offset(0f, size.height), 4.dp.toPx())
    }.padding(start = 12.dp, top = 3.dp, bottom = 3.dp)
    if (!skin.showUserBox) return this
    val r = skin.radius.dp
    val tail = minOf(6, skin.radius).dp
    val shape = skin.userFrame.shape(if (skin.layout == "reverse") RoundedCornerShape(r, r, r, tail) else RoundedCornerShape(r, r, tail, r))
    return clip(shape).background(skin.userFill()).skinFrame("user", skin.userFrame, shape, 16, 8, opacity = skin.userAlpha / 100f)
}

@Composable
internal fun ReplySurface(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val skin = LocalSkin.current
    val c = Dsh.colors
    val fill = if (!skin.showReplyBox) Color.Transparent else
        (if (skin.replyFill.isEmpty()) c.bgLayer1 else skin.replyFill.skinColor()).copy(alpha = skin.replyAlpha / 100f)
    val shape = skin.replyFrame.shape(RoundedCornerShape((skin.replyRadius ?: skin.radius).dp))
    val ink = skin.messageInk(false, fill, c)
    val palette = when {
        ink == c.labelPrimary -> c
        fill.alpha > 0f && (ink.luminance() > .5f) != c.isDark ->
            skin.palette(if (ink.luminance() > .5f) NightSugar else SugarDsh).copy(labelPrimary = ink, link = ink)
        else -> c.copy(labelPrimary = ink)
    }
    Box(modifier.fillMaxWidth(), contentAlignment = if (skin.layout == "reverse") Alignment.TopEnd else Alignment.TopStart) {
        CompositionLocalProvider(LocalDshColors provides palette) {
            Column(Modifier.fillMaxWidth(if (skin.reading) 1f else skin.replyWidth / 100f)
                .then(if (skin.layout == "reverse") Modifier.wrapContentWidth(Alignment.End) else Modifier)
                .then(if (skin.showReplyBox) Modifier.clip(shape).background(fill)
                    .skinFrame("reply", skin.replyFrame, shape, 12, opacity = skin.replyAlpha / 100f) else Modifier),
                content = content)
        }
    }
}
