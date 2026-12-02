package io.github.jackwener.dsh.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserUrlTest {
    @Test fun acceptsWebsitesAndLocalDevelopmentAddresses() {
        assertEquals("https://example.com/path", normalizeBrowserUrl(" example.com/path "))
        assertEquals("http://127.0.0.1:8080/demo", normalizeBrowserUrl("http://127.0.0.1:8080/demo"))
        assertEquals("https://example.com/?query=test", normalizeBrowserUrl("https://example.com/?query=test"))
    }

    @Test fun rejectsPrivilegedSchemesAndEmbeddedCredentials() {
        listOf("file:///sdcard/test.html", "content://contacts/people", "javascript:alert(1)",
            "https://name:password@example.com", "", "https://").forEach { value ->
            assertThrows(BrowserFailure::class.java) { normalizeBrowserUrl(value) }
        }
    }

    @Test fun popupAcceptsAnEmptyInitialDocumentAndWebRedirectsButNotExternalProtocols() {
        listOf("about:blank", "https://login.example/authorize?state=demo", "http://127.0.0.1:8080/return").forEach {
            assertTrue(it, popupAddressAllowed(it))
        }
        listOf("https://login.example@different.example/", "file:///sdcard/sample.html", "content://contacts/people",
            "intent://login", "data:text/html,example", "javascript:void(0)", "about:srcdoc", "").forEach {
            assertFalse(it, popupAddressAllowed(it))
        }
    }
}
