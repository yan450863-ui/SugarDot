package io.github.jackwener.dsh.core.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserNavigationTest {
    @Test fun turboMovesOnSameDocumentOnlyWhenUrlChanges() {
        val from = "https://github.com/example/project/edit"
        val attempt = BrowserNavigation("doc", from, 5, expected = true)
        assertTrue(attempt.sameDocumentMove("doc", "https://github.com/example/project"))
        assertFalse(attempt.sameDocumentMove("doc", from))
        assertFalse(attempt.sameDocumentMove("doc", "about:blank"))
        assertFalse(attempt.sameDocumentMove("other", "https://github.com/example/project"))
    }

    @Test fun anchorClickKeepsOldDocumentPendingBeforeWebViewCallsBack() {
        val attempt = BrowserNavigation("old", "https://example.test/start", 7, expected = true)
        assertTrue(attempt.started(7, false))
        assertFalse(attempt.hasCurrentDocument("old", "https://example.test/start"))
        assertTrue(attempt.hasCurrentDocument("new", "https://example.test/redirected"))
    }

    @Test fun observedNavigationAndSameDocumentUpdatesAreDistinguished() {
        val attempt = BrowserNavigation("old", "https://example.test/start", 7, expected = false)
        assertFalse(attempt.started(7, false))
        assertTrue(attempt.started(8, false))
        assertTrue(attempt.started(7, true))
        assertTrue(attempt.hasCurrentDocument("old", "https://example.test/start#section"))
        assertFalse(attempt.hasCurrentDocument("temp", "about:blank"))
    }
}
