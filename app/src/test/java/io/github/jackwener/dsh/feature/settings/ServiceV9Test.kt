package io.github.jackwener.dsh.feature.settings

import android.app.Application
import io.github.jackwener.dsh.core.provider.ModelLimits
import io.github.jackwener.dsh.core.provider.ThirdParty
import io.github.jackwener.dsh.core.provider.defaultContextWindow
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class ServiceV9Test {
    @Test fun keyRateUsesActiveKeyAndKeepsZeroDistinctFromUnknown() {
        val vendor = JSONObject("""{"id":"relay","keys":[{"id":"backup"},{"id":"current","active":true}]}""")
        assertEquals("current", magpieProviderRows(listOf(vendor)).single().activeKeyId)
        assertEquals("0.2x", serviceRateLabel(.2))
        assertEquals("0x", serviceRateLabel(0.0))
        assertNull(serviceRateLabel(null))
    }

    @Test fun catalogBackfillsManualModelsWithoutOverridingTheProvider() {
        val id = "relay/minimax/MiniMax-M4"
        val facts = JSONObject().put("vision", true).put("tools", true).put("thinking", true)
        val tags = modelDefaults(emptySet(), facts)
        assertTrue(tags.containsAll(listOf("tools", "thinking", "vision")))
        fun sees(limit: ModelLimits) = ServiceAbility.Vision in serviceKinds(id, mapOf(id to tags), emptySet(), limit)
        assertTrue(sees(ModelLimits()))
        assertFalse(sees(ModelLimits(detectedImages = false)))
        assertTrue(sees(ModelLimits(images = true, detectedImages = false)))
        assertFalse(sees(ModelLimits(images = false)))
        val blocked = modelDefaults(setOf("noTools", "noThinking", "textOnly"), facts)
        assertEquals(setOf("textOnly"), blocked)
    }

    @Test fun knownTextOnlyBeatsFamilyGuessButExplicitInputWins() {
        val id = "kimi-test"
        val tags = modelDefaults(emptySet(), JSONObject().put("vision", false))
        fun kinds(limit: ModelLimits) = serviceKinds(id, mapOf(id to tags), emptySet(), limit)
        assertEquals(listOf(ServiceAbility.Chat), kinds(ModelLimits()))
        assertTrue(ServiceAbility.Vision in kinds(ModelLimits(detectedImages = true)))
    }

    @Test fun headersPreserveCustomValuesAndRejectCaseDuplicates() {
        assertNull(parseServiceHeaders("""{"User-Agent":"a","user-agent":"b"}"""))
        assertNull(parseServiceHeaders("""{"key":123}"""))
        assertNull(parseServiceHeaders("[]"))
        assertEquals("manual", parseServiceHeaders("""{"User-Agent":"manual"}""")?.getString("User-Agent"))
    }

    @Test fun searchUsesOnlyHostname() {
        val data = JSONObject().put("chat", "https://example.org/v1?request=hidden").put("id", "test")
        val row = magpieProviderRows(listOf(data)).single()
        assertTrue(row.matches("EXAMPLE.ORG"))
        assertFalse(row.matches("hidden"))
    }

    @Test fun mediaExcludedFromChatWindowEdits() {
        val tags = mapOf("movie" to setOf("video"), "picture" to setOf("image"), "reader" to setOf("vision"))
        val eligible = tags.keys.filter { ServiceAbility.Chat in serviceKinds(it, tags, emptySet(), null) }
        assertEquals(listOf("reader"), eligible)
        assertFalse(ServiceAbility.Vision in serviceKinds("picture", tags, emptySet(), null))
    }

    @Test fun quickWindowPreservesDetectedFactsAndClearsOnlyRuntimeOverrides() {
        val old = ModelLimits(contextWindow = 200000L, maxTokens = 4096, compactionPercent = 74, detectedContextWindow = 131072L, images = true)
        val changed = old.withRuntimeWindow(272000)
        assertEquals(34000, ThirdParty.resolve(changed, null, null).maxTokens)
        assertNull(changed.compactionPercent)
        assertNull(changed.maxTokens)
        assertEquals(true, changed.images)
        assertEquals(131072L, ThirdParty.resolve(changed.withRuntimeWindow(null), null, null).contextWindow)
    }

    @Test fun smoothLinePreservesPeaksAndNeverOvershoots() {
        assertEquals(0f, usageSlope(1f, 10f, 2f), 0f)
        for (a in listOf(-50f, 0f, 1f, 200f)) for (b in listOf(-80f, 0f, 7f, 99f)) {
            val l = usageSlope(a, 0f, 1f)/3
            val r = 1f - usageSlope(0f, 1f, b)/3
            assertTrue(l in 0f..1f && r in 0f..1f)
        }
    }

    @Test fun contextPresetValuesAreExact() {
        assertEquals(listOf(272000L to "272K", 512000L to "512K", 1000000L to "1M"), contextPresets)
        contextPresets.forEach { (n, _) -> assertEquals(n, ThirdParty.resolve(ModelLimits(contextWindow = n), null, null).contextWindow) }
    }

    @Test fun primaryEditLeavesOlderSecondaryKeysAlone() {
        val old = listOf(ServiceKey("old", "", "", "", true), ServiceKey("second", "", "", "", false))
        assertSame(old, primaryKeyDraft(old, ""))
        val changed = primaryKeyDraft(old, "new")
        assertEquals("new", changed.first().secret)
        assertEquals("", changed.first().ref)
        assertSame(old.last(), changed.last())
        assertFalse(sameServiceOrigin("https://service.test/v1", "https://another.test/v1"))
        assertTrue(sameServiceOrigin("https://service.test/v1", "https://service.test/v2"))
    }

    @Test fun channelAndModelBrandAreIndependent() {
        assertEquals("openrouter", serviceBrand("openrouter.ai"))
        assertNull(serviceBrand("openrouter.ai.example.com"))
        assertEquals("Anthropic", modelCompany("openrouter/anthropic/claude-sonnet"))
        assertEquals("OpenAI", modelCompany("relay/openai/gpt-6.3-astra"))
    }

    @Test fun providerPresentationUsesHostNameAndGptPricingWindow() {
        assertEquals("OpenRouter", serviceNameFromHost("api.openrouter.ai"))
        assertEquals("Example", serviceNameFromHost("api.example.com"))
        assertEquals(272_000L, defaultContextWindow("gpt-6.3-astra"))
        assertEquals(131_072L, defaultContextWindow("claude-sonnet"))
    }
}
