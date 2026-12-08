package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*

internal object ChatPalette {
    val title = Color(0xFFE9E6F1)
    val composer = Color(0xFFE5EBF4)
    val detail = Color(0xFFE3E8F0)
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
internal fun Modifier.chatBackground(): Modifier = paint(
    painter = painterResource(R.drawable.sugar_chat_background),
    sizeToIntrinsics = false,
    contentScale = ContentScale.Crop,
)

@Composable
internal fun ChatTopBar(title: String, onMenu: () -> Unit, onTitle: (() -> Unit)? = null,
                        plainTitle: Boolean = false, right: @Composable RowScope.() -> Unit = {}) {
    val c = Dsh.colors
    val anchor = LocalPreviewCapsuleAnchor.current
    SideEffect { anchor?.title = title }
    BoxWithConstraints(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp)) {
        // Reserve two independent 48 dp targets for records and browser on the main chat.
        val side = (maxWidth * .24f).coerceIn(96.dp, 110.dp)
        IconBtn(R.drawable.sugar_menu, onMenu, modifier = Modifier.align(Alignment.CenterStart),
            size = 48.dp, iconSize = 24.dp, tint = c.labelPrimary, contentDescription = stringResource(R.string.open_sidebar))
        Row(Modifier.align(Alignment.CenterEnd).widthIn(max = side),
            horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically,
            content = right)
        TitleCapsule(title, Modifier.align(Alignment.Center)
            .width((maxWidth - side * 2).coerceIn(1.dp, 152.dp)).height(40.dp)
            .onGloballyPositioned { coordinates ->
                anchor?.bounds = coordinates.boundsInWindow()
            }.alpha(anchor?.titleVisibility ?: 1f), onTitle, plain = plainTitle)
    }
}
