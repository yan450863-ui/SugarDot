package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.designsystem.AnchoredMenuPosition
import io.github.jackwener.dsh.core.designsystem.FeedbackState
import io.github.jackwener.dsh.core.designsystem.FeedbackBounds
import io.github.jackwener.dsh.core.designsystem.FeedbackPosition
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class BusyHintPositionTest {
    @Test fun keyboardAlreadyRemovedFromWindowIsNotSubtractedTwice() {
        val safe = FeedbackBounds(30, 20, 390, 420, 80)
        for (height in listOf(420, 800)) {
            val window = IntSize(400, height)
            assertEquals(IntOffset(110, 300), safe.calculatePosition(IntRect.Zero, window, LayoutDirection.Ltr, IntSize(200, 40)))
            assertEquals(IntOffset(30, 160), safe.calculatePosition(IntRect.Zero, window, LayoutDirection.Rtl, IntSize(360, 180)))
        }
    }

    @Test fun lateSwitchAndOldTimerDoNotCoverNewerReceipt() {
        val state = FeedbackState()
        state.show("first")
        val first = requireNotNull(state.current)
        val request = state.begin()
        state.show("newest", error = true)
        state.show("late", request = request)
        state.clear(first)
        assertEquals("newest", state.current?.text)
        assertEquals(true, state.current?.error)
    }

    @Test fun menuFlipsAtEdgesAndMirrorsInRtl() {
        val menu = IntSize(130, 100)
        val window = IntSize(360, 640)
        val down = AnchoredMenuPosition(false, 6, 4)
        val up = down.copy(aboveFirst = true)
        val top = IntRect(160, 10, 200, 58)
        val bottom = IntRect(160, 580, 200, 628)
        assertEquals(IntOffset(70, 64), up.calculatePosition(top, window, LayoutDirection.Ltr, menu))
        assertEquals(IntOffset(160, 474), down.calculatePosition(bottom, window, LayoutDirection.Rtl, menu))
        assertEquals(IntOffset.Zero, up.calculatePosition(top, IntSize(100, 70), LayoutDirection.Ltr, menu))
    }

    @Test fun movingTheRowDoesNotMoveTheHint() {
        val window = IntSize(400, 800)
        val hint = IntSize(260, 80)
        for (row in listOf(IntRect(190, 40, 380, 90), IntRect(10, 690, 200, 740))) {
            for (direction in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
                assertEquals(IntOffset(70, 560), FeedbackPosition.calculatePosition(row, window, direction, hint))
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
