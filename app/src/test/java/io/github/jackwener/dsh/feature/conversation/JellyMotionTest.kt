package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.designsystem.jellySpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JellyMotionTest {
    @Test fun restingPositionMatchesEveryTab() {
        for (count in 2..4) for (index in 0 until count) {
            val x = index.toFloat()
            val span = jellySpan(x, x, count, false)
            assertEquals(x, span.left, .0001f)
            assertEquals(1f, span.width, .0001f)
            assertEquals(count - 1f - x, jellySpan(x, x, count, true).left, .0001f)
        }
    }

    @Test fun overshootAndReversalsStayWithinTrack() {
        for (count in 2..4) for (a in -2..35) for (b in -2..35) {
            val span = jellySpan(a / 10f, b / 10f, count, false)
            val rtl = jellySpan(a / 10f, b / 10f, count, true)
            assertTrue(span.width in .8f..1.6f)
            assertTrue(span.left >= 0f && span.left + span.width <= count + .0001f)
            assertEquals(count.toFloat(), rtl.left + span.width + span.left, .0001f)
        }
    }
}
