package io.github.jackwener.dsh.core.browser

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class BrowserReceiptTest {
    private fun receipt() = JSONObject().put("dispatched", true).put("before",
        JSONObject().put("url", "https://example.test/edit").put("documentId", "doc"))

    @Test fun turboNavigationUpdatesReceipt() {
        val page = JSONObject().put("url", "https://example.test/result").put("documentId", "doc")
        val result = browserActionResult(page, receipt(), "click")
        assertTrue(result.getBoolean("verified"))
        assertEquals("page_navigated", result.getString("actionStatus"))
    }

    @Test fun timeoutIsTerminalAndDoesNotClaimSubmissionFailed() {
        val result = browserActionTimeout("超时", receipt(), "click", "jian_browser", "test")
        assertFalse(result.getBoolean("ok"))
        assertTrue(result.getBoolean("actionDispatched"))
        assertFalse(result.getBoolean("loading"))
        assertFalse(result.getBoolean("verified"))
        assertEquals("browser_navigation_timeout", result.getString("actionStatus"))
        assertTrue(result.getString("nextAction").contains("不要重复提交"))
    }

    @Test fun pendingSnapshotKeepsPendingStatus() {
        val result = browserActionResult(JSONObject().put("status", "navigation_pending"), receipt(), "click")
        assertEquals("navigation_pending", result.getString("status"))
    }
}
