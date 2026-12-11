package io.github.jackwener.dsh.core.browser

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDownloadSignalTest {
    @Test fun callbackEndsWaitingAndCancelsUnfinishedPageCheck() = runBlocking {
        val signal = BrowserDownloadSignal()
        val started = CompletableDeferred<Unit>()
        var pageCheckStopped = false
        val result = async {
            runCatching {
                signal.awaitOr(fresh = true) {
                    try {
                        started.complete(Unit)
                        awaitCancellation()
                    } finally {
                        pageCheckStopped = true
                    }
                }
            }.exceptionOrNull()
        }
        withTimeout(1000) {
            started.await()
            signal.post(BrowserFailure("download_unsupported", "No file was saved"))
            assertEquals("download_unsupported", (result.await() as BrowserFailure).code)
        }
        assertTrue(pageCheckStopped)
        assertEquals("old page", signal.awaitOr(fresh = false) { "old page" })
    }

    @Test fun delayedAttachmentSettlesNextWaitButNotAnExplicitNewNavigation() = runBlocking {
        val signal = BrowserDownloadSignal()
        assertEquals("pending", signal.awaitOr(fresh = true) { "pending" })
        signal.post(BrowserFailure("download_unsupported", "No file was saved"))
        assertEquals("download_unsupported", runCatching {
            signal.awaitOr(fresh = false) { error("No page check needed") }
        }.exceptionOrNull().let { (it as BrowserFailure).code })
        signal.post(BrowserFailure("download_unsupported", "No file was saved"))
        assertEquals("fresh page", signal.awaitOr(fresh = true) { "fresh page" })
    }

    @Test fun handoffUsesOnlyKnownDirectLinksWithoutCredentialsOrParameters() {
        val direct = "http://127.0.0.1:8765/attachment.zip"
        assertEquals(direct, browserDownloadHandoff(direct, direct))
        assertNull(browserDownloadHandoff(direct, "https://example.test/before-redirect"))
        assertNull(browserDownloadHandoff(direct, null))
        for (url in listOf("https://example.test/file?secret=123", "https://example.test/file#token", "https://user@example.test/file",
            "file:///tmp/attachment.zip", "blob:https://example.test/id")) {
            assertNull(browserDownloadHandoff(url, url))
        }
    }
}
