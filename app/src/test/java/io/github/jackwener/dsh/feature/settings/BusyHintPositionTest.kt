package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.designsystem.AnchoredMenuPosition
import io.github.jackwener.dsh.core.designsystem.FeedbackState
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test

class BusyHintPositionTest {
    @Test fun newNoticeReplacesEarlierOneAndClearsAfterDelivery() {
        val state = FeedbackState()
        state.show("first")
        state.show("latest")
        val notice = requireNotNull(state.current)
        assertEquals("latest", notice.text)
        state.clear(notice)
        assertEquals(null, state.current)
    }

    @Test fun lateSwitchAndOldDeliveryDoNotCoverNewerReceipt() {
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
}
