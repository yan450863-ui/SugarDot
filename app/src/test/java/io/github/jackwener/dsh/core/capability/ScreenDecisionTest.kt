package io.github.jackwener.dsh.core.capability

import org.junit.Assert.*
import org.junit.Test

class ScreenDecisionTest {
    @Test fun sensitiveActions() {
        assertEquals("payment", ScreenDecision.takeover("立即支付 ¥5"))
        assertEquals("login", ScreenDecision.takeover(null, true))
        assertEquals("other", ScreenDecision.takeover("确认删除"))
        assertEquals("other", ScreenDecision.takeover("Send message"))
        assertNull(ScreenDecision.takeover("设置"))
    }
    @Test fun boundedCrop() {
        CaptureArea(50, 40, 50, 60).checkBounds(100, 100)
        for (area in listOf(CaptureArea(Int.MAX_VALUE,0,20,10), CaptureArea(0,-1,1,1), CaptureArea(0,0,0,10), CaptureArea(0,1,10,100))) {
            assertTrue(runCatching { area.checkBounds(100,100) }.exceptionOrNull() is InvalidArgsException)
        }
    }
}
