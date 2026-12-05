package io.github.jackwener.dsh.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfficialDeepSeekRouteTest {
    @Test fun explicitCredentialNeverFallsBackToTheOther() {
        assertEquals(DEEPSEEK_ACCOUNT_ROUTE, officialDeepSeekRoute("account", hasKey = true, signedIn = true))
        assertNull(officialDeepSeekRoute("account", hasKey = true, signedIn = false))
        assertEquals(DEEPSEEK_API_ROUTE, officialDeepSeekRoute("key", hasKey = true, signedIn = true))
        assertNull(officialDeepSeekRoute("key", hasKey = false, signedIn = true))
    }

    @Test fun legacyAutoPrefersApiKeyAndHidesWhenUnconfigured() {
        assertNull(officialDeepSeekRoute("auto", hasKey = false, signedIn = false))
        assertEquals(DEEPSEEK_ACCOUNT_ROUTE, officialDeepSeekRoute("auto", hasKey = false, signedIn = true))
        assertEquals(DEEPSEEK_API_ROUTE, officialDeepSeekRoute("auto", hasKey = true, signedIn = true))
        assertNull(officialDeepSeekRoute("invalid", hasKey = true, signedIn = true))
    }
}
