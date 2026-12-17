package io.github.jackwener.dsh.core.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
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
                // Observe after child controls. Never turn a scroll or a long press into a tap.
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        while (true) {
                            val point = awaitPointerEvent().changes.singleOrNull() ?: break
                            if (point.id != down.id || point.isConsumed ||
                                (point.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                                point.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                            if (point.changedToUp()) {
                                point.consume()
                                dismissSheet()
                                break
                            }
                        }
                    }
                }
                .draggable(drag, Orientation.Vertical,
                    onDragStarted = { pull = offset.coerceAtLeast(0f); dragging = true },
                    onDragStopped = { velocity ->
                        val dismiss = pull > 0f && (pull >= minOf(height * .33f, threshold) || velocity > threshold * 10)
                        dragging = false
                        pull = 0f
                        if (dismiss) onDismissRequest()
                    }),
            onDismissRequest = onDismissRequest,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = containerColor, contentColor = contentColor, shape = shape,
            scrimColor = scrimColor, contentWindowInsets = contentWindowInsets,
            dragHandle = dragHandle, content = content,
        )
    }
}
