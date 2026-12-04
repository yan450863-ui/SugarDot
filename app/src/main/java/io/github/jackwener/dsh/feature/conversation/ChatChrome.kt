package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.*

@Composable
internal fun HomeMascot(size: Dp) {
    SugarMascotMotion(size)
}

@Composable
internal fun WaitingCandies() = SugarMascotAction(MascotAction.Loading)

@Composable
internal fun Modifier.chatBackground(full: Boolean): Modifier {
    val base = Dsh.colors.bgBase
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    return drawBehind {
        drawRect(Brush.verticalGradient(
            0f to Color(if (full) 0xFFE9E3FB else 0xFFF1EDFC),
            (if (full) .48f else .32f) to base,
            (if (full) .64f else .80f) to base,
            1f to Color(if (full) 0xFFDCEAFA else 0xFFEAF2FF),
            endY = maxOf(size.height, screenHeight.toPx()),
        ))
    }
}

@Composable
internal fun ChatTopBar(title: String, onMenu: () -> Unit, onTitle: (() -> Unit)? = null, right: @Composable () -> Unit = {}) {
    val c = Dsh.colors
    BoxWithConstraints(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp)) {
        val side = (maxWidth * .24f).coerceIn(48.dp, 110.dp)
        IconBtn(R.drawable.sugar_menu, onMenu, modifier = Modifier.align(Alignment.CenterStart),
            size = 48.dp, iconSize = 24.dp, tint = c.labelPrimary, contentDescription = stringResource(R.string.open_sidebar))
        Box(Modifier.align(Alignment.CenterEnd).widthIn(max = side), contentAlignment = Alignment.CenterEnd) { right() }
        Box(Modifier.align(Alignment.Center).width((maxWidth - side * 2).coerceIn(1.dp, 152.dp)).height(40.dp)
            .clip(CircleShape).background(c.floating.copy(alpha = .90f))
            .then(if (onTitle != null) Modifier.clickable(role = Role.Button, onClick = onTitle) else Modifier)
            .padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Text(title, style = DshType.s14m, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
