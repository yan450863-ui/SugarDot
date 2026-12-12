package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionHeaderPanelTest {
    @Test fun planPreservesDraft() {
        for (draft in listOf("", "中文\n 第二行 ", " /plan foo", "/planet")) {
            val planned = planDraft(draft, true)
            assertEquals("/plan $draft", planned)
            assertEquals(planned, planDraft(planned, true))
            assertEquals(draft, planDraft(planned, false))
        }
    }

    @Test fun planReplacesGoalOnlyWhenEnabled() {
        assertEquals("/plan task", planDraft("/goal task", true))
        assertEquals("/goal task", planDraft("/goal task", false))
    }

    @Test fun ringHandlesEmptyAndSmallCounts() {
        assertEquals(0, ContextMeter(0, 0).percent)
        assertEquals(1, ContextMeter(1, 128000).percent)
        assertEquals(25, ContextMeter(32000, 128000).percent)
    }

    @Test fun ringCapsAtWindow() {
        assertEquals(100, ContextMeter(110, 100).percent)
        assertEquals(1f, ContextMeter(110, 100).fraction, 0f)
    }
}
