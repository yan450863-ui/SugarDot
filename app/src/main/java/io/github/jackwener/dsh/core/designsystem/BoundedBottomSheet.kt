package io.github.jackwener.dsh.core.designsystem

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = containerColor, contentColor = contentColor, shape = shape,
            scrimColor = scrimColor, contentWindowInsets = contentWindowInsets,
            dragHandle = dragHandle, content = content,
        )
    }
}
