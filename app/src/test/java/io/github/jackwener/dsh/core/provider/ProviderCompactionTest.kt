package io.github.jackwener.dsh.core.provider

import io.github.jackwener.dsh.core.engine.EngineRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderCompactionTest {
    @Test fun shrinkingWindowUpdatesAutomaticInputAndOutputAndPreservesManualPreference() {
        val small = ModelLimits(contextWindow = 8192, detectedMaxTokens = 8192)
        val auto = ThirdParty.resolve(small, null, null)
        assertEquals(1024, auto.maxTokens)
        assertEquals(7168L, auto.maxInputTokens)
        val manual = small.copy(maxTokens = 16384)
        assertEquals(4096L, ThirdParty.resolve(manual, null, null).maxInputTokens)
        assertEquals(16384, ThirdParty.resolve(manual.copy(contextWindow = 65536), null, null).maxTokens)
        val p = ProviderConfig("magpie-core-test", "custom", "Test", "http://dsh-magpie.internal/v1", listOf("m"), limits = mapOf("m" to small))
        assertTrue(renderProfilePatch(listOf(p), false).contains("\"contextWindow\":8192,\"maxTokens\":1024,\"defaults\":{\"maxTokens\":1024}"))
    }

    @Test fun manualWindowScalesAutomaticBudgetsRegardlessOfUpstreamOutput() {
        for (window in listOf(4096L, 8192L, 131_072L, 262_144L, 1_000_000L, 10_000_000L)) {
            for (upstreamOutput in listOf(null, 256, 4096, 1_000_000)) {
                val model = ModelLimits(contextWindow = window, detectedContextWindow = 131_072, detectedMaxTokens = upstreamOutput)
                val effective = ThirdParty.resolve(model, null, null)
                assertEquals((window / 8).toInt(), effective.maxTokens)
                assertEquals(window - window / 8, effective.maxInputTokens)
                assertEquals(LimitSource.MANUAL, effective.contextSource)
                assertEquals(LimitSource.DEFAULT, effective.maxTokensSource)
            }
        }
    }

    @Test fun providerWindowAndClearedOutputUseTheSameAutomaticRatioInTheEngineProfile() {
        val model = ModelLimits(detectedContextWindow = 8192, detectedMaxTokens = 4096)
        val provider = ProviderConfig("custom", "custom", "Custom", "https://example.test/v1", listOf("m"),
            contextWindow = 262_144, limits = mapOf("m" to model))
        assertEquals(32_768, provider.limitsOf("m").maxTokens)
        assertEquals(229_376L, provider.limitsOf("m").maxInputTokens)
        assertTrue(renderProfilePatch(listOf(provider), false)
            .contains("\"contextWindow\":262144,\"maxTokens\":32768,\"defaults\":{\"maxTokens\":32768}"))
        assertEquals(8192, provider.copy(maxTokens = 8192).limitsOf("m").maxTokens)
        assertEquals(4096, provider.copy(maxTokens = 8192, limits = mapOf("m" to model.copy(maxTokens = 4096))).limitsOf("m").maxTokens)
        assertEquals(32_768, provider.copy(maxTokens = null).limitsOf("m").maxTokens)
        assertEquals(2048, provider.copy(contextWindow = null).limitsOf("m").maxTokens)
    }
    @Test fun legacyProviderInheritsDefaultAndKeepsOutputReservation() {
        val provider = Json.decodeFromString(ProviderConfig.serializer(),
            """{"id":"custom","preset":"custom","name":"Custom","baseUrl":"https://example.test/v1","models":["test"]}""")
        assertNull(provider.compactionPercent)
        val limits = provider.limitsOf("test")
        assertEquals(85, limits.compactionPercent)
        assertEquals(98_304L, limits.compactionThresholdTokens)
        val policy = parseCompaction(renderProfilePatch(listOf(provider), true))
        assertEquals("0.85", policy.getValue("thresholdRatio").jsonPrimitive.content)
        assertNull(policy.getValue("modelPolicies").jsonArray.single().jsonObject["thresholdRatio"])
    }

    @Test fun defaultAndExplicitEightyRemainDistinctOnLargeWindows() {
        val provider = ProviderConfig("magpie-core-demo", "custom", "Demo", "http://dsh-magpie.internal/v1",
            listOf("demo/m"), contextWindow = 272_000L, maxTokens = 16_384)
        assertEquals(231_200L, provider.limitsOf("demo/m").compactionThresholdTokens)
        // With automatic output on a manually sized window, output and headroom win.
        assertEquals(221_616L, provider.copy(maxTokens = null).limitsOf("demo/m").compactionThresholdTokens)
        val manual = provider.copy(compactionPercent = 80)
        assertEquals(217_600L, manual.limitsOf("demo/m").compactionThresholdTokens)
        val policy = parseCompaction(renderProfilePatch(listOf(manual), true))
        assertEquals("0.8", policy.getValue("modelPolicies").jsonArray.single().jsonObject.getValue("thresholdRatio").jsonPrimitive.content)
    }

    @Test fun modelOverrideTakesPrecedenceAndKeepsOutputReservation() {
        val model = ModelLimits(contextWindow = 100_000, maxTokens = 40_000, compactionPercent = 90)
        val effective = ThirdParty.resolve(model, null, null, 60)
        assertEquals(90, effective.compactionPercent)
        assertEquals(47_500L, effective.compactionThresholdTokens)
        assertEquals(LimitSource.MANUAL, effective.compactionSource)
        assertEquals(60, ThirdParty.resolve(model.copy(compactionPercent = null), null, null, 60).compactionPercent)
        assertEquals(85, ThirdParty.resolve(model.copy(compactionPercent = null), null, null).compactionPercent)
    }

    @Test fun thresholdBoundsKeepRetainedTailBelowTrigger() {
        for (window in listOf(4096L, 8192L, 131_072L, 1_000_000L)) {
            for (percent in listOf(-1, 20, 50, 95, 100)) {
                val effective = ThirdParty.resolve(ModelLimits(contextWindow = window, maxTokens = Int.MAX_VALUE), null, null, percent)
                assertTrue(effective.compactionPercent in 20..95)
                val retained = ((effective.contextWindow - effective.maxTokens) * 0.16).toLong()
                assertTrue(retained < effective.compactionThresholdTokens)
                assertTrue(effective.compactionThresholdTokens <= effective.contextWindow - effective.maxTokens - effective.compactionHeadroom)
            }
        }
    }

    @Test fun generatedPolicyCarriesExactRatioAndHeadroom() {
        val provider = ProviderConfig("custom", "custom", "Custom", "https://example.test/v1", listOf("first", "second"),
            compactionPercent = 60, limits = mapOf("second" to ModelLimits(compactionPercent = 70)))
        val patch = renderProfilePatch(listOf(provider), true)
        assertTrue(patch.contains("\"model\":\"first\",\"headroomTokens\":16384,\"thresholdRatio\":0.6"))
        assertTrue(patch.contains("\"model\":\"second\",\"headroomTokens\":16384,\"thresholdRatio\":0.7"))
        assertFalse(ModelLimits(compactionPercent = 70).isEmpty)
    }

    @Test fun thresholdInputAcceptsBlankAndRejectsMalformedValues() {
        assertNull(parseCompactionPercent("  ").getOrThrow())
        assertEquals(60, parseCompactionPercent("60").getOrThrow())
        listOf("19", "96", "0", "80.5", "80%", "abc").forEach { assertTrue(it, parseCompactionPercent(it).isFailure) }
    }

    @Test fun nativeDeepSeekPolicyWorksWithoutCustomProviders() {
        val native = ProviderConfig("deepseek-native", "deepseek", "DeepSeek", "", emptyList(), compactionPercent = 55)
        val patch = renderProfilePatch(emptyList(), true, nativeDeepSeek = native)
        assertFalse(patch.contains("llm-service-lite"))
        listOf("deepseek-official", "deepseek-account").forEach { route ->
            DEEPSEEK_MODELS.forEach { (model, _) ->
                assertTrue(patch.contains("{\"provider\":\"$route\",\"model\":\"$model\",\"thresholdRatio\":0.55}"))
            }
        }
        assertFalse(patch.contains("headroomTokens"))
        val inherited = parseCompaction(renderProfilePatch(emptyList(), true, nativeDeepSeek = native.copy(compactionPercent = null)))
        assertEquals("0.85", inherited.getValue("thresholdRatio").jsonPrimitive.content)
        assertTrue(inherited.getValue("modelPolicies").jsonArray.isEmpty())
    }

    @Test fun nativeSummaryTargetAloneStillEmitsCompactionRow() {
        val compaction = parseCompaction(renderProfilePatch(emptyList(), true,
            compactionModel = EngineRoute("deepseek-account", "deepseek-flash", "")))
        assertEquals("deepseek-account", compaction.getValue("summarizationProvider").jsonPrimitive.content)
        assertEquals("deepseek-flash", compaction.getValue("summarizationModel").jsonPrimitive.content)
        assertTrue(compaction.getValue("modelPolicies").jsonArray.isEmpty())
    }

    @Test fun summaryRouteCapsOutputWithoutChangingConversationThresholdOrHeadroom() {
        val chat = ProviderConfig("chat", "custom", "Chat", "https://chat.example.test/v1", listOf("main"),
            compactionPercent = 55)
        val summary = ProviderConfig("summary", "custom", "Summary", "https://summary.example.test/v1", listOf("short"),
            maxTokens = 4_096)
        val compaction = parseCompaction(renderProfilePatch(listOf(chat, summary), true,
            compactionModel = EngineRoute(summary.id, "short", "")))
        assertEquals("summary", compaction.getValue("summarizationProvider").jsonPrimitive.content)
        assertEquals("4096", compaction.getValue("maxTokens").jsonPrimitive.content)
        val chatPolicy = compaction.getValue("modelPolicies").jsonArray.map { it.jsonObject }
            .single { it.getValue("provider").jsonPrimitive.content == chat.id }
        assertEquals("4096", chatPolicy.getValue("maxTokens").jsonPrimitive.content)
        assertEquals("16384", chatPolicy.getValue("headroomTokens").jsonPrimitive.content)
        assertEquals("0.55", chatPolicy.getValue("thresholdRatio").jsonPrimitive.content)

        val default = parseCompaction(renderProfilePatch(listOf(chat, summary), true))
        assertNull(default["summarizationProvider"])
        assertNull(default["summarizationModel"])
        assertNull(default["maxTokens"])
    }

    private fun parseCompaction(patch: String) = Json.parseToJsonElement(
        patch.substringAfter("- id: compaction-basic\n  config: ").lineSequence().first(),
    ).jsonObject
}
