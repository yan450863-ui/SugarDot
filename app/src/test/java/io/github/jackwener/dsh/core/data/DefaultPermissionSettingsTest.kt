package io.github.jackwener.dsh.core.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.session.SessionLive
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class DefaultPermissionSettingsTest {
    @Test fun learningDefaultsOnAndKeepsExplicitChoicesAcrossReopens() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val settings = SettingsRepository(context)
        assertEquals(true, settings.current().reflectExperience)
        settings.setReflectExperience(false)
        assertEquals(false, SettingsRepository(context).current().reflectExperience)
        settings.setReflectExperience(true)
        assertEquals(true, SettingsRepository(context).current().reflectExperience)
    }

    @Test fun freshSettingsAskAndExplicitSelectionsStaySaved() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val settings = SettingsRepository(context)
        assertEquals(PermissionPreset.Ask, settings.current().defaultPreset)

        settings.setDefaultPreset(PermissionPreset.Full)
        assertEquals(PermissionPreset.Full, SettingsRepository(context).current().defaultPreset)

        settings.setDefaultPreset(PermissionPreset.ReadOnly)
        assertEquals(PermissionPreset.ReadOnly, SettingsRepository(context).current().defaultPreset)
    }

    @Test fun sessionFallbackAndExistingPermissionIdsRemainSafe() {
        assertEquals(PermissionPreset.Ask, SessionLive("new-session").preset)
        assertEquals(PermissionPreset.Ask, PermissionPreset.of(null))
        assertEquals(PermissionPreset.Ask, PermissionPreset.of("unknown-preset"))
        assertEquals(PermissionPreset.Ask, PermissionPreset.of("workspace-write"))
        assertEquals(PermissionPreset.ReadOnly, PermissionPreset.of("read-only"))
        assertEquals(PermissionPreset.Full, PermissionPreset.of("danger-full-access"))
    }
}
