package io.github.jackwener.dsh.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDataPolicyTest {
    @Test fun sharedSiteDataDoesNotSharePageHistoryKeys() {
        assertTrue(BrowserDataPolicy.DEFAULT_SHARED)
        assertNotEquals(BrowserDataPolicy.pageKey("first", true), BrowserDataPolicy.pageKey("second", true))
        assertNotEquals(BrowserDataPolicy.pageKey("first", true), BrowserDataPolicy.pageKey("first", false))
        assertEquals("url/${BrowserDataPolicy.profileName("first", false)}", BrowserDataPolicy.pageKey("first", false))
    }

    @Test fun sharedProfileIsTheSameForEverySessionAndSeparateFromPlatformDefault() {
        assertEquals(BrowserDataPolicy.SHARED_PROFILE, BrowserDataPolicy.profileName("first", true))
        assertEquals(BrowserDataPolicy.profileName("first", true), BrowserDataPolicy.profileName("second", true))
        assertNotEquals("Default", BrowserDataPolicy.SHARED_PROFILE)
    }

    @Test fun independentProfilesAreStableAndUseTheFullSessionId() {
        val first = BrowserDataPolicy.profileName("parent", false)
        assertEquals(first, BrowserDataPolicy.profileName("parent", false))
        assertNotEquals(first, BrowserDataPolicy.profileName("parent/child", false))
        assertNotEquals(first, BrowserDataPolicy.profileName("other", false))
        assertNotEquals(first, BrowserDataPolicy.SHARED_PROFILE)
    }

    @Test fun unicodeAndPathCharactersProduceSafeProfileNames() {
        val profile = BrowserDataPolicy.profileName("项目/会话:一\\二\n", false)
        assertTrue(profile.matches(Regex("dsh-browser-session-[0-9a-f]{64}")))
        assertFalse(profile.contains("项目"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun missingSessionIdCannotReuseAnIndependentProfile() {
        BrowserDataPolicy.profileName(" ", false)
    }
}
