package io.github.jackwener.dsh.core.data

import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.search.SearchSettings
import org.junit.Assert.*
import org.junit.Test

class FunctionPlanReviewTest {
    private val a = FunctionVendor("a", models = listOf(FunctionChoice("a/one", false), FunctionChoice("a/two")))
    private val b = FunctionVendor("b", models = listOf(FunctionChoice("b/three")))
    private val plan = FunctionPlan(true, listOf(a, b))
    private val providers = plan.vendors.map { vendor -> ProviderConfig(vendor.id, "custom", vendor.id,
        "https://example.org/v1", vendor.models.map { it.id }) }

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
