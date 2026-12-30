package io.github.jackwener.dsh.core.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape

/** Anchor the fully expanded sheet to its measured content. Keep downward dismissal
 * and normal nested scrolling, without stretching the sheet or its lists at the end. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BoundedBottomSheet(
    onDismissRequest: () -> Unit,
    containerColor: Color,
    contentColor: Color = contentColorFor(containerColor),
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.windowInsets },
    dragHandle: @Composable () -> Unit = { BottomSheetDefaults.DragHandle() },
    content: @Composable ColumnScope.() -> Unit,
) {
    CompositionLocalProvider(LocalOverscrollFactory provides null) {
        val dismissSheet by rememberUpdatedState(onDismissRequest)
        var height by remember { mutableIntStateOf(0) }
        var pull by remember { mutableFloatStateOf(0f) }
        var dragging by remember { mutableStateOf(false) }
        val offset by animateFloatAsState(pull, tween(if (dragging) 0 else 160), label = "sheet return")
        val threshold = with(LocalDensity.current) { 96.dp.toPx() }
        // The surface can only travel down from its measured resting position.
        // Child scrollables and long-press reorder gestures consume their own drags first.
        val drag = rememberDraggableState { delta ->
            pull = (pull + delta).coerceIn(0f, height.toFloat())
        }
        ModalBottomSheet(
            sheetGesturesEnabled = false,
            modifier = Modifier.onSizeChanged { height = it.height }
                .graphicsLayer { translationY = if (dragging) pull else offset.coerceAtLeast(0f) }
                .draggable(drag, Orientation.Vertical,
                    onDragStarted = { pull = offset.coerceAtLeast(0f); dragging = true },
                    onDragStopped = { velocity ->
                        val dismiss = pull > 0f && (pull >= minOf(height * .33f, threshold) || velocity > threshold * 10)
                        dragging = false
                        pull = 0f
                        if (dismiss) dismissSheet()
                    }),
            onDismissRequest = onDismissRequest,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = containerColor, contentColor = contentColor, shape = shape,
            scrimColor = scrimColor, contentWindowInsets = contentWindowInsets,
            dragHandle = {
                Box(Modifier.clickable(onClickLabel = androidx.compose.ui.res.stringResource(io.github.jackwener.dsh.R.string.close)) {
                    dismissSheet()
                }) { dragHandle() }
            }, content = {
                // A modal sheet owns a separate Android window. Keep its notices above the scrim.
                CompositionLocalProvider(LocalFeedback provides null) { FeedbackHost { content() } }
            },
        )
    }
}
