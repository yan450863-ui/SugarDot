package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.data.subagentPlan
import io.github.jackwener.dsh.core.magpie.MAGPIE_API
import io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET
import io.github.jackwener.dsh.core.magpie.UNAVAILABLE_MODEL
import io.github.jackwener.dsh.core.magpie.UNAVAILABLE_PROVIDER
import io.github.jackwener.dsh.core.provider.ModelChoice
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.session.SessionModel
import io.github.jackwener.dsh.core.session.SessionModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationRoutesTest {
    private val old = ProviderConfig("magpie-core-group", MAGPIE_PRESET, "Old", MAGPIE_API, listOf("group/x", "alias"))
    private val vendor = old.copy(id = "magpie-core-v", name = "Vendor", models = listOf("v/a", "group/x", "v/group/x"))
    private val direct = ProviderConfig("custom", "custom", "Direct", "https://example.org/v1", listOf("group/x"))

    @Test fun pickerDropsSyntheticOwnersAndOnlyReservedModelsFromMixedCatalogs() {
        val filtered = listOf(old, vendor, direct).directChatProviders()
        assertEquals(listOf(vendor.id, direct.id), filtered.map { it.id })
        assertEquals(listOf("v/a", "v/group/x"), filtered.first().models)
        assertEquals(3, vendor.models.size)
        assertSame(direct, filtered.last())
        assertTrue(listOf(old, vendor.copy(models = listOf("group/x"))).directChatProviders().isEmpty())
    }

    @Test fun oldSelectionAndMigratedPlaceholderBothRequireExplicitReselection() {
        val settings = Settings(provider = direct.id, model = "group/x", providers = listOf(old, direct))
        for (saved in listOf(SessionModel(old.id, "alias"), SessionModel(old.id, "group/x"),
            SessionModel(UNAVAILABLE_PROVIDER, UNAVAILABLE_MODEL))) {
            val resolved = SessionModels.resolve(saved, settings)
            assertTrue(resolved.retiredRoute)
            assertTrue(resolved.choice.retiredRoute)
            assertFalse(resolved.fellBack)
        }
        assertTrue(ModelChoice(null, "group/x").retiredRoute)
        assertFalse(ModelChoice(null, "deepseek-chat").retiredRoute)
        assertFalse(ModelChoice(direct, "group/x").retiredRoute)
        assertFalse(ModelChoice(vendor, "v/group/x").retiredRoute)
    }

    @Test fun subagentPickerDoesNotReintroduceOldOptions() {
        val plan = Settings(providers = listOf(old, vendor)).subagentPlan().withoutRetiredRoutes()
        assertFalse(plan.vendors.any { it.id == old.id })
        assertEquals(listOf("v/a", "v/group/x"), plan.vendors.single { it.id == vendor.id }.models.map { it.id })
    }
}
