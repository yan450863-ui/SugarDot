package io.github.jackwener.dsh.core.data

import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.search.SearchSettings
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.SessionModels
import org.junit.Assert.*
import org.junit.Test

class FunctionPlanReviewTest {
    private val a = FunctionVendor("a", models = listOf(FunctionChoice("a/one", false), FunctionChoice("a/two")))
    private val b = FunctionVendor("b", models = listOf(FunctionChoice("b/three")))
    private val plan = FunctionPlan(true, listOf(a, b))
    private val providers = plan.vendors.map { vendor -> ProviderConfig(vendor.id, "custom", vendor.id,
        "https://example.org/v1", vendor.models.map { it.id }) }

    @Test fun missingLegacyChatRouteDoesNotShowFollowOrAnotherModelAsSelected() {
        val fixed = Settings(providers = providers, followLastConversationModel = false)
        assertNull(fixed.textPlan("chat", native = false).first)
        assertEquals("", fixed.textPlan("chat", native = true).first?.id)
        assertNull(fixed.copy(provider = "deleted").textPlan("chat", false).first)
        assertNull(fixed.copy(provider = "a", model = "removed").textPlan("chat", false).first)
        val valid = fixed.copy(provider = "a", model = "a/two")
        assertEquals(listOf("a" to "a/two"), valid.textPlan("chat", false).targets())
    }

    @Test fun selectingFollowFromAnUnavailableDefaultSurvivesSavingAndReopening() {
        val old = Settings(providers = providers, followLastConversationModel = false,
            lastConversationProvider = "b", lastConversationModel = "b/three")
        val missing = old.textPlan("chat", false)
        val follow = missing.copy(vendors = missing.vendors.map { it.enabled(it.id == FunctionPlan.FOLLOW) })
        val restored = old.copy(functionPlans = mapOf("chat" to follow.encode())).applyFunctionPlans()
        assertTrue(restored.followLastConversationModel)
        assertEquals(FunctionPlan.FOLLOW, restored.textPlan("chat", false).first?.id)
        val resolved = SessionModels.resolveConversation(SessionLive("new"), restored)
        assertEquals("b", resolved.choice.provider?.id)
        assertEquals("b/three", resolved.selection.model)
    }

    @Test fun mediaOnlySendsFieldsAcceptedByMagpie() {
        val media = plan.copy(enabled = false, preferChat = true)
        val payload = kotlinx.serialization.json.Json.parseToJsonElement(media.encodeMedia()) as kotlinx.serialization.json.JsonObject
        assertEquals(setOf("auto", "vendors", "disabled"), payload.keys)
        assertEquals("true", payload["disabled"].toString())
        val route = kotlinx.serialization.json.JsonObject(payload - "disabled")
        assertEquals(plan.targets(), FunctionPlan.decode(route.toString())?.targets())
    }

    @Test fun preferChatPreservesLockedAndAutomaticFallbacks() {
        val preferred = plan.copy(preferChat = true)
        val follow = FunctionPlan.FOLLOW to FunctionPlan.FOLLOW
        assertEquals(listOf(follow) + plan.targets(), preferred.textTargets())
        val locked = preferred.copy(auto = false)
        assertEquals(listOf(follow, "a" to "a/two"), locked.textTargets())
        assertTrue(locked.copy(enabled = false).textTargets().isEmpty())
        val settings = Settings(providers = providers, functionPlans = mapOf("title" to locked.encode(),
            "compress" to preferred.encode())).applyFunctionPlans()
        assertNull(settings.titleProvider)
        assertNull(settings.compactionProvider)
        assertEquals(locked.textTargets(), settings.textPlan("title", false).textTargets())
    }

    @Test fun titleMasterSwitchKeepsOrderAndPerModelFlags() {
        val follow = FunctionVendor(FunctionPlan.FOLLOW, on = false, models = listOf(FunctionChoice(FunctionPlan.FOLLOW)))
        val title = plan.copy(vendors = plan.vendors + follow)
        val settings = Settings(providers = providers, autoTitle = false,
            functionPlans = mapOf("title" to title.encode())).applyFunctionPlans()
        val disabled = settings.textPlan("title", false)
        assertFalse(settings.autoTitle)
        assertTrue(disabled.targets().isEmpty())
        assertEquals("a/two", disabled.preferred?.first?.id)
        val restored = settings.copy(autoTitle = true, functionPlans = mapOf("title" to disabled.encode())).applyFunctionPlans()
        val reopened = restored.textPlan("title", false)
        assertEquals(title.targets(), reopened.targets())
        assertEquals(title.encode(), reopened.encode())
    }

    @Test fun onlyAutomaticPlansPromoteTheRemainingModel() {
        assertEquals(listOf("b" to "b/three"), plan.merge(listOf(b)).targets())
        assertNull(plan.copy(auto = false).merge(listOf(b)).first)
    }

    @Test fun currentSearchPlanOverridesLegacyAndUsesLiveCatalog() {
        val locked = plan.copy(auto = false)
        val search = SearchSettings(routePlan = locked.encode())
        assertNull(search.resolvePlan(plan, listOf(b)).first)
        assertEquals(locked.targets(), search.resolvePlan(null, listOf(b, a)).targets())
        assertNull(search.copy(enabled = false).resolvePlan(null, listOf(a)).first)
        assertEquals(locked.targets(), SearchSettings().resolvePlan(locked, listOf(b, a)).targets())
    }

    @Test fun compressionSkipsInvalidProviderAndBlankModel() {
        val settings = Settings(providers = listOf(providers.first().copy(baseUrl = "invalid"),
            providers.last().copy(models = listOf("", "b/three", "b/three"))))
        val rows = settings.textPlan("compress", false).vendors.drop(1)
        assertEquals(listOf("b/three"), rows.single().models.map { it.id })
    }
}
