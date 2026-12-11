package io.github.jackwener.dsh.core.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.provider.ProviderConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class CompactionProviderSettingsTest {
    @Test fun aChangedEndpointOrDeletedProviderClearsOnlyItsOwnSummarySelection() = runBlocking {
        val settings = SettingsRepository(ApplicationProvider.getApplicationContext<Application>())
        val provider = ProviderConfig("summary-config-test", "custom", "Summary", "https://example.test/v1", listOf("short"))
        val other = provider.copy(id = "summary-other-test")
        settings.saveProvider(provider)
        settings.saveProvider(other)
        settings.setCompactionModel(provider.id, "short")

        settings.saveProvider(provider.copy(baseUrl = " HTTPS://EXAMPLE.test:443/v1/chat/completions/ "))
        settings.updateProvider(provider.id) { it.copy(name = "Renamed") }
        settings.deleteProvider(other.id)
        assertEquals(provider.id, settings.current().compactionProvider)
        assertEquals("short", settings.current().compactionModel)

        settings.saveProvider(provider.copy(baseUrl = "https://different.test/v1"))
        assertCleared(settings.current())

        settings.setCompactionModel(provider.id, "short")
        settings.updateProvider(provider.id) { it.copy(baseUrl = "https://different.test/v2") }
        assertCleared(settings.current())

        settings.setCompactionModel(provider.id, "short")
        settings.deleteProvider(provider.id)
        settings.saveProvider(provider)
        assertCleared(settings.current())
    }

    private fun assertCleared(settings: Settings) {
        assertNull(settings.compactionProvider)
        assertNull(settings.compactionModel)
    }
}
