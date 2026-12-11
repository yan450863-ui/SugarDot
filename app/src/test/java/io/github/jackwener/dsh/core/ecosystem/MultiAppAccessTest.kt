package io.github.jackwener.dsh.core.ecosystem

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.browser.BrowserFailure
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class MultiAppAccessTest {
    @Test fun `saved connectivity and model sharing are separate and enforced`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences(MultiAppAccess.PREFERENCES, 0).edit().clear().commit()
        val access = MultiAppAccess(context)
        assertFalse(access.enabled.value)
        assertFalse(access.modelSharing.value)
        assertThrows(BrowserFailure::class.java) { access.requireEnabled() }
        access.setEnabled(true)
        access.setModelSharing(true)
        access.requireEnabled()
        val reopened = MultiAppAccess(context)
        assertTrue(reopened.enabled.value)
        assertTrue(reopened.modelSharing.value)
        reopened.setEnabled(false)
        assertThrows(BrowserFailure::class.java) { reopened.requireEnabled() }
        assertTrue(reopened.modelSharing.value)
    }
}
