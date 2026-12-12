package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*

internal object ChatPalette {
    val background = SugarChatSurface.background
    val title = SugarChatSurface.title
    val composer = SugarChatSurface.composer
    val detail = SugarChatSurface.detail
    val mutedInk = Color(0xFF4F5567)
    val usageInk = Color(0xFF52576A)
    val usageIcon = Color(0xFF6B7286)
    val userBubble = Color(0xFF333B4A)
    val userInk = Color(0xFFE0E5EF)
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
    val anchor = LocalPreviewCapsuleAnchor.current
    SideEffect { anchor?.title = title }
    Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconBtn(R.drawable.sugar_menu, onMenu,
            size = 48.dp, iconSize = 22.dp, tint = c.labelPrimary, contentDescription = stringResource(R.string.open_sidebar))
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            TitleCapsule(title, Modifier.widthIn(max = 248.dp).fillMaxWidth(.9f).height(38.dp)
            .onGloballyPositioned { coordinates ->
                anchor?.bounds = coordinates.boundsInWindow()
            }.alpha(anchor?.titleVisibility ?: 1f), onTitle, plain = plainTitle, trailing = trailing)
        }
        right()
    }
}
