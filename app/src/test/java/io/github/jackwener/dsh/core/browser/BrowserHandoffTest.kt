package io.github.jackwener.dsh.core.browser

import io.github.jackwener.dsh.core.session.isBrowserContinue
import org.junit.Assert.*
import org.junit.Test

class BrowserHandoffTest {
    @Test fun onlyStandaloneResumeCommandsReturnControl() {
        listOf("继续", " 继续吧！ ", "交还 AI 控制", "Continue.", "RESUME").forEach {
            assertTrue(it, isBrowserContinue(it))
        }
        listOf("继续？", "不要继续", "继续写文档", "恢复", "retry", "").forEach {
            assertFalse(it, isBrowserContinue(it))
        }
    }

    @Test fun signInCanChangePathButMustReturnToTheSameHttpsOrigin() {
        val origin = browserLoginOrigin("https://GitHub.com:443/login?next=/new")
        assertEquals("https://github.com", origin)
        assertEquals(origin, browserLoginOrigin("https://github.com/new"))
        assertNotEquals(origin, browserLoginOrigin("https://github.com:8443/new"))
        assertNotEquals(origin, browserLoginOrigin("https://other.github.com/new"))
        listOf(null, "http://github.com", "https://user@github.com", "https://", "https://github.com:99999", "about:blank").forEach {
            assertNull(it, browserLoginOrigin(it))
        }
    }

    @Test fun onlyAStableManualPageAtTheOriginalSiteCanReturn() {
        val site = "https://github.com"
        val url = "$site/new"
        val page = BrowserPageState(manualControl = true)
        assertTrue(page.canReturnToAgent(site, url))
        assertFalse(page.canReturnToAgent(null, null))
        assertFalse(page.canReturnToAgent(site, "https://other.github.com/new"))
        assertFalse(page.copy(loading = true).canReturnToAgent(site, url))
        assertFalse(page.copy(error = "offline").canReturnToAgent(site, url))
        assertFalse(page.copy(manualControl = false).canReturnToAgent(site, url))
    }
}
