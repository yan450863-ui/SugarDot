package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionHeaderPanelTest {
    @Test fun balanceRefreshWindowHandlesClockChanges() {
        val last = LastBalance("10", 1234)
        assertEquals(false, last.fresh(1233))
        assertEquals(true, last.fresh(1234 + 179999))
        assertEquals(false, last.fresh(1234 + 180000))
    }

    @Test fun reasoningStepsHaveUniqueExplicitLevels() {
        val levels = listOf("" to "空白", "DEFAULT" to "默认", "low" to "低", "low" to "低", "high" to "高")
        assertEquals(listOf("low" to "低", "high" to "高"), reasoningSteps(levels))
    }

    @Test fun selectedLevelLabelFollowsDraftWithoutDragging() {
        val levels = listOf("low" to "低", "high" to "高")
        val draft = ModelDraft("route", "model", "low")
        assertEquals("低", draft.reasoningLabel(levels))
        assertEquals("高", draft.copy(level = "high").reasoningLabel(levels))
        assertEquals(null, draft.copy(level = "unknown").reasoningLabel(levels))
    }

    @Test fun dockKeepsImeSpaceUntilTheEditorReturns() {
        val dock = ModelPickerDock()
        dock.viewportHeightPx = 1200
        dock.show(460, 320)
        assertEquals(460, dock.heightPx)
        dock.returnToEditor()
        assertEquals(false, dock.open)
        assertEquals(460, dock.reservedHeightPx)
        dock.finishReturn()
        assertEquals(false, dock.returningToEditor)
        dock.show(0, 320)
        assertEquals(600, dock.heightPx)
        dock.dismiss()
        assertEquals(false, dock.open)
    }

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
