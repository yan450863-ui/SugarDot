package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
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

/** First-response wait (对照稿 v1): the mascot's three corners light up in turn; static under reduced motion. */
@Composable
internal fun WaitingCandies() {
    val reduced = LocalReducedMotion.current
    val transition = if (reduced) null else rememberInfiniteTransition(label = "first response")
    val phase = transition?.animateFloat(0f, 3f, infiniteRepeatable(tween(1500, easing = LinearEasing)), label = "corner")
    val body = SugarCandy.Tool
    val corners = remember { listOf(Color(0xFFE4F6FF), Color(0xFF7AF5CF), Color(0xFFB9A0FF)) }
    Canvas(Modifier.size(18.dp)) {
        val u = size.width / 24f
        val shape = Path().apply {
            moveTo(9f * u, 6.3f * u); lineTo(3.8f * u, 15.1f * u)
            cubicTo(1.8f * u, 18.6f * u, 2.8f * u, 20.3f * u, 6.8f * u, 20.3f * u); lineTo(17.2f * u, 20.3f * u)
            cubicTo(21.2f * u, 20.3f * u, 22.2f * u, 18.6f * u, 20.2f * u, 15.1f * u); lineTo(15f * u, 6.3f * u)
            cubicTo(13f * u, 2.8f * u, 11f * u, 2.8f * u, 9f * u, 6.3f * u); close()
        }
        drawPath(shape, Brush.linearGradient(listOf(body.start, body.end), Offset(size.width * .2f, 0f), Offset(size.width * .8f, size.height)))
        val centres = listOf(Offset(12f * u, 2.2f * u), Offset(2.2f * u, 21.6f * u), Offset(21.8f * u, 21.6f * u))
        val p = phase?.value
        clipPath(shape) {
            centres.forEachIndexed { i, centre ->
                // Distance from the lit corner on a 0..3 ring; the active corner is bright, the others dim.
                val lit = if (p == null) 1f else (1f - minOf(kotlin.math.abs(p - i), 3f - kotlin.math.abs(p - i)).coerceAtMost(1f))
                drawCircle(corners[i].copy(alpha = .28f + .67f * lit), 7.4f * u, centre)
            }
        }
    }
}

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
