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
    @Test fun providerStartupFailureIsSeparateFromGrantState() {
        val pkg = "cn.jianapp.offline"
        assertEquals(PeerStatus.ProviderUnavailable, parsePeerStatus(null, pkg))
        val status = android.os.Bundle().apply {
            putInt("schemaVersion", 1)
            putString("packageName", pkg)
            putString("versionName", "1.8.1")
            putBoolean("enabled", true)
            putString("code", "OK")
        }
        assertTrue(parsePeerStatus(status, pkg) is PeerStatus.Available)
        assertEquals(PeerStatus.Unsupported, parsePeerStatus(status, "other.app"))
        assertEquals(JianPublicDownloadConsent.Unknown, publicAttachmentConsent(status))
        status.putBoolean("publicAttachmentAuthorized", true)
        status.putLong("publicAttachmentExpiresAt", 2000L)
        assertEquals(JianPublicDownloadConsent.NeedsGrant, publicAttachmentConsent(status, 2000L))
        assertEquals(JianPublicDownloadConsent.PerTransfer, publicAttachmentConsent(status, 1000L))
        status.putBoolean("publicAttachmentConfirmationRequired", false)
        assertEquals(JianPublicDownloadConsent.Automatic, publicAttachmentConsent(status, 1000L))
        status.putString("code", "STATE_UNAVAILABLE")
        assertEquals(JianPublicDownloadConsent.Unknown, publicAttachmentConsent(status, 1000L))
        status.putString("enabled", "true")
        assertEquals(PeerStatus.Unsupported, parsePeerStatus(status, pkg))
    }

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
