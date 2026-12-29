package io.github.jackwener.dsh.feature.settings

import android.app.Application
import io.github.jackwener.dsh.core.provider.CUSTOM
import io.github.jackwener.dsh.core.provider.PRESETS
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class ProviderPresetUpgradeTest {
    @Test fun allCommonProvidersResolveRealIcons() {
        val context = RuntimeEnvironment.getApplication()
        PRESETS.filterNot { it.id == CUSTOM }.forEach { item ->
            val draft = servicePresetDraft(item.id)
            val icon = serviceBrand(serviceHost(draft))
            assertEquals(item.id, icon, draft.getString("icon"))
            assertNotNull(item.id, decodeProviderIcon(context, item.builtinMark()))
        }
    }

    @Test fun setupAcceptsDuckKeyWithoutListingRequest() {
        assertNull(initialSetupListing("xhyapi", false))
        assertNull(initialSetupListing("openai", true))
        val initial = checkNotNull(initialSetupListing("xhyapi", true))
        assertEquals("gpt-6.3-astra", initial.strings("enabledModels").single())
        assertEquals(initial.strings("enabledModels"), initial.strings("models"))
    }

    @Test fun duckStartsWithOneEnabledResponsesModelAndNoCredentials() {
        val draft = servicePresetDraft("xhyapi")
        assertEquals("小黄鸭", draft.getString("name"))
        assertEquals("https://xhyapi.com/v1", draft.getString("responses"))
        assertFalse(draft.has("chat"))
        assertEquals("gpt-6.3-astra", draft.getJSONArray("enabledModels").getString(0))
        assertEquals(draft.getJSONArray("models").toString(), draft.getJSONArray("enabledModels").toString())
        assertFalse(draft.has("key") || draft.has("keys") || draft.has("keyDraft"))
        assertTrue(primaryKeyDraft(emptyList(), " test-key ").single().on)
        assertNull(serviceBrand("xhyapi.com.example.org"))
        assertEquals(0, servicePresetDraft("lmstudio").length())
        assertEquals(0, servicePresetDraft("ollama").length())
        assertEquals(0, servicePresetDraft("deepseek").getJSONArray("enabledModels").length())
    }
}
