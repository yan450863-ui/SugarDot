package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.unit.*
import androidx.compose.ui.window.PopupPositionProvider

/** Align to the logical end, flipping to the side with room when needed. */
internal data class AnchoredMenuPosition(val aboveFirst: Boolean, val gap: Int, val margin: Int = 0) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                                   popupContentSize: IntSize): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val edgeX = margin.coerceAtMost(maxX / 2)
        val edgeY = margin.coerceAtMost(maxY / 2)
        val x = if (layoutDirection == LayoutDirection.Rtl) anchorBounds.left else anchorBounds.right - popupContentSize.width
        val above = anchorBounds.top - gap - popupContentSize.height
        val below = anchorBounds.bottom + gap
        val up = above >= edgeY
        val down = below <= maxY - edgeY
        val useAbove = when {
            up && down -> aboveFirst
            up || down -> up
            else -> anchorBounds.top > windowSize.height - anchorBounds.bottom
        }
        return IntOffset(x.coerceIn(edgeX, maxX - edgeX),
            (if (useAbove) above else below).coerceIn(edgeY, maxY - edgeY))
    }
}
