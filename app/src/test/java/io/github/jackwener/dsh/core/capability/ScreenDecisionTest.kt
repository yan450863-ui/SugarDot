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
        for (label in listOf("发送", "发送(2)", "发送给小明", "Send message", "Reply", "回复")) {
            assertNull(label, ScreenDecision.tapTakeover(label))
        }
        assertEquals("other", ScreenDecision.tapTakeover("确认删除"))
        assertEquals("payment", ScreenDecision.tapTakeover("发送红包"))
    }

    private val input = UiElement("EditText", "北京", null, null, 80, 20, editable = true)
    private val search = input.copy(resId = "search_src_text")
    private fun allowed(field: UiElement = search, hint: String? = null, password: Boolean = false,
                        extra: UiElement? = null, searchOnly: Boolean = true, action: String? = null) =
        ScreenDecision.keyboardAllowed(field, hint, password, listOfNotNull(field, extra), searchOnly, action)

    @Test fun onlyFieldMetadataCanIdentifySearch() {
        assertTrue(allowed())
        assertTrue(allowed(input.copy(resId = "example:id/searchInput"), action = "Search"))
        assertTrue(allowed(input.copy(cls = "SearchAutoComplete")))
        assertTrue(allowed(input, hint = "搜索", action = "搜索"))
        assertTrue(allowed(input.copy(desc = "Search field")))
        assertFalse(allowed(input.copy(text = "搜索")))
        assertFalse(allowed(input.copy(text = "Search", desc = "Search")))
        assertFalse(allowed(input.copy(resId = "research_notes")))
        assertFalse(allowed(input, extra = input.copy(cls = "Button", text = "搜索", editable = false)))
        assertFalse(allowed(input, action = "Search"))
        assertFalse(allowed(action = "Go"))
        assertFalse(allowed(search.copy(editable = false)))
        assertFalse(allowed(search.copy(system = true)))
        assertFalse(allowed(search.copy(flags = listOf("disabled"))))
    }

    @Test fun explicitEnterWorksInChatAndSearchRemainsSeparate() {
        val send = UiElement("Button", "发送", null, null, 120, 20)
        for (searchOnly in listOf(true, false)) {
            assertFalse(allowed(password = true, searchOnly = searchOnly))
            assertEquals(!searchOnly, allowed(extra = send, searchOnly = searchOnly))
            assertEquals(!searchOnly, allowed(extra = send.copy(text = "→", desc = "Send message"), searchOnly = searchOnly))
            assertEquals(!searchOnly, allowed(extra = send.copy(text = null, resId = "btn_send"), searchOnly = searchOnly))
            assertEquals(!searchOnly, allowed(search.copy(desc = "输入消息"), searchOnly = searchOnly))
            assertEquals(!searchOnly, allowed(input.copy(resId = "chat_input"), hint = "搜索", searchOnly = searchOnly))
            assertFalse(allowed(hint = "请输入验证码", searchOnly = searchOnly))
            assertEquals(!searchOnly, allowed(action = "Send", searchOnly = searchOnly))
            assertFalse(allowed(action = "确认支付", searchOnly = searchOnly))
        }
    }

    @Test fun normalFieldRequiresSeparateActionAndNeverAutoSubmits() {
        assertFalse(allowed(input))
        assertTrue(allowed(input, searchOnly = false))
    }

    @Test fun searchRequiresTwoExactFullReadbacksIncludingAppendedText() {
        val expected = "北京 上海-1"
        assertTrue(ScreenDecision.searchReadbackMatches(expected, expected, expected))
        for (other in listOf(null, "", "上海-1", "北京 上海", "北京上海1", "北京 上海-1 ", "旧$expected")) {
            assertFalse(ScreenDecision.searchReadbackMatches(expected, other, expected))
            assertFalse(ScreenDecision.searchReadbackMatches(expected, expected, other))
        }
        assertFalse(ScreenDecision.searchReadbackMatches(null, "上海-1", "上海-1"))
        assertFalse(ScreenDecision.searchReadbackMatches(" ", " ", " "))
        val multiline = "北京\n上海"
        assertFalse(ScreenDecision.searchReadbackMatches(multiline, multiline, multiline))
    }

    @Test fun boundedCrop() {
        CaptureArea(50, 40, 50, 60).checkBounds(100, 100)
        for (area in listOf(CaptureArea(Int.MAX_VALUE,0,20,10), CaptureArea(0,-1,1,1), CaptureArea(0,0,0,10), CaptureArea(0,1,10,100))) {
            assertTrue(runCatching { area.checkBounds(100,100) }.exceptionOrNull() is InvalidArgsException)
        }
    }

    @Test fun cropCoordinatesStayOnTheirOriginalDisplayAndFrame() {
        val page = Frame(1, "app", emptyList(), emptyList(), 32)
        val map = CaptureMap("a", 100L, 7, 0, 1220, 2712, CaptureArea(200, 2200, 800, 500), 400, 250, page)
        assertEquals(442 to 2624, map.point(121, 212))
        assertEquals(200 to 2200, map.point(0, 0))
        assertEquals(998 to 2698, map.point(399, 249))
        assertTrue(runCatching { map.point(400, 50) }.isFailure)
        assertTrue(runCatching { map.point(25, -1) }.isFailure)
        fun current(token: String = "a", now: Long = 150, display: Int = 7, rotation: Int = 0, window: Int = 32) =
            map.current(token, now, display, rotation, 1220, 2712, Frame(2, "app", emptyList(), emptyList(), window))
        assertTrue(current())
        assertFalse(current(token = "b"))
        assertFalse(current(now = 21000))
        assertFalse(current(display = 0))
        assertFalse(current(rotation = 2))
        assertFalse(current(window = 33))
    }
}
