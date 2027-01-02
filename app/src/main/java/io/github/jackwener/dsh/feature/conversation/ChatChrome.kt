package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*

internal object ChatPalette {
    val background: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.bgBase else SugarChatSurface.background
    val title: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.bgLayer1 else SugarChatSurface.title
    val composer: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.floating else SugarChatSurface.composer
    val detail: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.bgModule else SugarChatSurface.detail
    val processInk: Color @Composable get() = LocalWallInk.current.body.takeOrElse {
        if (Dsh.colors.isDark) Color(0xFFB5B5B5) else Color(0xFF686868)
    }
    val mutedInk: Color @Composable get() = LocalWallInk.current.body.takeOrElse { Dsh.colors.labelSecondary }
    val usageIcon: Color @Composable get() = LocalWallInk.current.body.takeOrElse { Dsh.colors.labelTertiary }
    val topIcon: Color @Composable get() = LocalWallInk.current.top.takeOrElse { Dsh.colors.labelSecondary }

    @Composable
    fun wallStyle(style: TextStyle): TextStyle {
        val ink = LocalWallInk.current.body
        if (ink == Color.Unspecified) return style
        val shadow = if (ink == Color.White) Color(0x80000000) else Color(0x80FFFFFF)
        val px = LocalDensity.current.density
        return style.copy(shadow = Shadow(shadow, Offset(0f, .5f * px), 1.5f * px))
    }
    val userBubble: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.bubble else Color(0xFF333B4A)
    val userInk: Color @Composable get() = if (Dsh.colors.isDark) Dsh.colors.labelPrimary else Color(0xFFE0E5EF)
}

@Composable
internal fun HomeMascot(size: Dp, modifier: Modifier = Modifier) {
    SugarMascotMotion(size, modifier)
}

@Composable
internal fun WaitingCandies() = SugarMascotAction(MascotAction.Loading)

@Composable
internal fun Modifier.chatBackground(): Modifier = background(ChatPalette.background)

@Composable
internal fun ChatTopBar(title: String, onMenu: () -> Unit, onTitle: (() -> Unit)? = null,
                        plainTitle: Boolean = false, trailing: @Composable RowScope.() -> Unit = {},
                        right: @Composable RowScope.() -> Unit = {}) {
    val c = Dsh.colors
    val header = LocalSkin.current.header
    val anchor = LocalPreviewCapsuleAnchor.current
    SideEffect { anchor?.title = title }
    Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconBtn(R.drawable.sugar_menu, onMenu,
            size = 48.dp, iconSize = 22.dp, tint = LocalWallInk.current.top.takeOrElse { c.labelPrimary },
            contentDescription = stringResource(R.string.open_sidebar))
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            TitleCapsule(title, Modifier.titleWidth(header).height(38.dp)
            .onGloballyPositioned { coordinates ->
                anchor?.bounds = coordinates.boundsInWindow()
            }.alpha(anchor?.titleVisibility ?: 1f), onTitle, plain = plainTitle || header == "plain", trailing = trailing)
        }
        right()
    }
}
