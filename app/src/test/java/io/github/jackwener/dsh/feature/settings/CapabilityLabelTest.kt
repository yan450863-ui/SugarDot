package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.data.FunctionChoice
import io.github.jackwener.dsh.core.data.FunctionPlan
import io.github.jackwener.dsh.core.data.FunctionVendor
import org.junit.Assert.*
import org.junit.Test

class CapabilityLabelTest {
    private val follow = FunctionVendor(FunctionPlan.FOLLOW, models = listOf(FunctionChoice(FunctionPlan.FOLLOW)))
    private val vendor = FunctionVendor("p", models = listOf(FunctionChoice("llm", name = "My model")), icon = "brand")
    private val recent = FunctionPlan(false, listOf(follow, vendor.copy(on = false)))

    @Test fun fixedUsesConfiguredModelAndIcon() {
        val label = defaultChatLabel(FunctionPlan(false, listOf(vendor)), "other", "other")
        assertEquals("My model", label?.name)
        assertEquals("brand", label?.vendor?.icon)
    }

    @Test fun recentResolvesWithinItsProvider() {
        assertEquals("My model", defaultChatLabel(recent, "p", "llm")?.name)
        assertNull(defaultChatLabel(recent, "other", "llm"))
        assertNull(defaultChatLabel(recent, "p", "gone"))
    }

    @Test fun missingHistoryDoesNotChooseAnArbitraryModel() {
        assertNull(defaultChatLabel(recent, null, null))
        assertNull(defaultChatLabel(null, "p", "llm"))
    }
}
