package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.designsystem.FeedbackPosition
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class BusyHintPositionTest {
    @Test fun movingTheRowDoesNotMoveTheHint() {
        val window = IntSize(400, 800)
        val hint = IntSize(260, 80)
        for (row in listOf(IntRect(190, 40, 380, 90), IntRect(10, 690, 200, 740))) {
            for (direction in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
                assertEquals(IntOffset(70, 520), FeedbackPosition.calculatePosition(row, window, direction, hint))
            }
        }
    }

    @Test fun tallHintStaysInsideShortWindow() {
        val row = IntRect(0, 0, 120, 48)
        assertEquals(IntOffset(140, 40), FeedbackPosition.calculatePosition(
            row, IntSize(600, 200), LayoutDirection.Ltr, IntSize(320, 160)))
        assertEquals(IntOffset.Zero, FeedbackPosition.calculatePosition(
            row, IntSize(200, 100), LayoutDirection.Ltr, IntSize(240, 140)))
    }
}
