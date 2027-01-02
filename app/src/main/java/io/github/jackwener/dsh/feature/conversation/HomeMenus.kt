package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import kotlinx.coroutines.launch

internal enum class HomeMenu { Left, Closed, Right }

@Composable
internal fun rememberHomeMenus() = rememberSaveable(saver = AnchoredDraggableState.Saver<HomeMenu>()) {
    AnchoredDraggableState(HomeMenu.Closed)
}

internal suspend fun AnchoredDraggableState<HomeMenu>.show(menu: HomeMenu) = animateTo(menu, tween(240))

/** One horizontal gesture owns both sides. Positive displacement reveals the left sheet. */
@Composable
internal fun HomeMenus(
    state: AnchoredDraggableState<HomeMenu>, leftActive: Boolean, rightActive: Boolean, _details: Boolean,
    dismissLayer: () -> Boolean,
    onBeginSwipe: (Boolean, Boolean) -> Unit,
    left: @Composable () -> Unit, right: @Composable () -> Unit, content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val interaction = remember { MutableInteractionSource() }
    val dragging by interaction.collectIsDraggedAsState()
    val colors = Dsh.colors
    val close = stringResource(R.string.close)
    val dismissMenu by rememberUpdatedState<() -> Unit> {
        if (!leftActive || !dismissLayer()) scope.launch { state.show(HomeMenu.Closed) }
    }
    // Only the left drawer dismisses on a blank tap. The right Surface shields its content from the scrim.
    val leftBlankTap = Modifier.fillMaxSize().pointerInput(state) {
        detectTapGestures(onTap = { dismissMenu() })
    }
    val latestBegin by rememberUpdatedState(onBeginSwipe)
    LaunchedEffect(dragging, leftActive, rightActive) {
        if (dragging && (leftActive || rightActive)) latestBegin(state.settledValue == HomeMenu.Closed, rightActive)
    }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val density = LocalDensity.current
        val leftWidth = minOf(maxWidth, 326.dp) * .91f
        // Keep the right sheet's anchor stable while a menu item opens a details page.
        // Recomputing the anchor from the current page made the whole sheet jump wider
        // as soon as the workspace viewer was opened.
        val rightWidth = minOf(maxWidth, 354.dp) * .93f
        val leftPx = with(density) { leftWidth.roundToPx().coerceAtLeast(1).toFloat() }
        val rightPx = with(density) { rightWidth.roundToPx().coerceAtLeast(1).toFloat() }
        val anchors = remember(leftPx, rightPx) {
            DraggableAnchors { HomeMenu.Right at -rightPx; HomeMenu.Closed at 0f; HomeMenu.Left at leftPx }
        }
        SideEffect { if (state.anchors != anchors) state.updateAnchors(anchors, state.targetValue) }
        // The first layout may precede anchor installation, including on state restoration.
        fun displacement() = state.offset.takeUnless { it.isNaN() } ?: 0f
        val fling = AnchoredDraggableDefaults.flingBehavior(state, positionalThreshold = { it * (if (state.settledValue == HomeMenu.Right) .2f else .35f) }, animationSpec = tween(220))
        val visible = leftActive || rightActive
        Box(Modifier.fillMaxSize().anchoredDraggable(state, reverseDirection = false,
            orientation = Orientation.Horizontal, interactionSource = interaction, flingBehavior = fling)) {
            Box(if (visible) Modifier.clearAndSetSemantics {} else Modifier) { content() }
            if (visible) {
                Canvas(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null,
                    onClickLabel = close, onClick = dismissMenu).semantics { contentDescription = close }) {
                    val x = displacement()
                    val fraction = if (x >= 0f) x / leftPx else -x / rightPx
                    drawRect(colors.scrim, alpha = fraction.coerceIn(0f, 1f))
                }
            }
            val sessions = stringResource(R.string.sessions)
            Surface(Modifier.align(AbsoluteAlignment.CenterLeft).width(leftWidth).fillMaxHeight()
                .graphicsLayer { translationX = -leftPx + displacement().coerceIn(0f, leftPx) }
                .then(if (leftActive) Modifier.semantics { paneTitle = sessions; dismiss { dismissMenu(); true } }
                    else Modifier.clearAndSetSemantics {}),
                shape = AbsoluteRoundedCornerShape(topRight = 20.dp, bottomRight = 20.dp), color = colors.sidebar) { Box(leftBlankTap) { left() } }
            if (rightActive) {
                val info = stringResource(R.string.header_info)
                Surface(Modifier.align(AbsoluteAlignment.CenterRight).width(rightWidth).fillMaxHeight()
                    .graphicsLayer { translationX = rightPx + displacement().coerceIn(-rightPx, 0f) }
                    .semantics { paneTitle = info; dismiss { dismissMenu(); true } },
                    shape = AbsoluteRoundedCornerShape(topLeft = 20.dp, bottomLeft = 20.dp), color = workBase) { Box(Modifier.fillMaxSize()) { right() } }
            }
        }
    }
}
