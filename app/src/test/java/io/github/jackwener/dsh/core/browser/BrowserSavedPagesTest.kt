package io.github.jackwener.dsh.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSavedPagesTest {
    @Test fun bookmarkRemovesTransientAndCredentialParameters() {
        assertEquals("https://example.com/a%2Fb", bookmarkAddress(" HTTPS://Example.com:443/a%2Fb?code=secret#token "))
        assertEquals("http://example.com:8080/", bookmarkAddress("http://example.com:8080"))
        assertNull(bookmarkAddress("https://username:secret@example.com"))
        assertNull(bookmarkAddress("javascript:alert(1)"))
        assertNull(bookmarkAddress("file:///data/test"))
        assertNull(bookmarkAddress("https://example.com:65536"))
        assertNull(bookmarkAddress("https://example.com/" + "a".repeat(2048)))
    }

    @Test fun siteManagementNeverUsesPathsPortsOrCookieValues() {
        assertEquals("www.example.com", browserSiteHost("https://WWW.Example.com.:443/form?password=secret#fragment"))
        assertEquals("example.com", browserSiteHost("example.com"))
        assertNull(browserSiteHost("https://user@example.com"))
        assertNull(browserSiteHost("file:///etc/test"))
        assertTrue(belongsToBrowserSite("https://mail.example.com/home", "example.com"))
        assertTrue(belongsToBrowserSite("http://EXAMPLE.COM:8080/", "example.com"))
        assertFalse(belongsToBrowserSite("https://notexample.com/", "example.com"))
        assertFalse(belongsToBrowserSite("https://example.com.attacker.example/", "example.com"))
    }
}
