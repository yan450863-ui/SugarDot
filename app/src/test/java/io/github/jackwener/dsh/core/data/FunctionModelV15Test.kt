package io.github.jackwener.dsh.core.data

import org.junit.Assert.*
import org.junit.Test

class FunctionModelV15Test {
    private val follow = FunctionVendor(FunctionPlan.FOLLOW, models = listOf(FunctionChoice(FunctionPlan.FOLLOW)))
    private val vendor = FunctionVendor("magpie-core-demo", models = listOf(
        FunctionChoice("demo/a"), FunctionChoice("demo/b"), FunctionChoice("demo/c")))
    private val catalog = listOf(follow, vendor)
    private val initial = FunctionPlan(false, catalog, strategy = MODEL_DECIDES)
    private fun reopen(plan: FunctionPlan) = requireNotNull(FunctionPlan.decode(plan.encode())).merge(catalog)

    @Test fun decideRemembersForcedSelectionAndFollowStaysAReference() {
        assertEquals(MODEL_DECIDES, initial.delegationTarget())
        val forced = reopen(initial.withDelegation("demo/b", vendor.id))
        assertEquals(listOf(vendor.id to "demo/b"), forced.targets())
        val decide = reopen(forced.withDelegation(MODEL_DECIDES))
        assertEquals(MODEL_DECIDES, decide.delegationTarget())
        assertEquals("demo/b", decide.preferred?.first?.id)
        assertEquals(FunctionPlan.FOLLOW, reopen(decide.withDelegation(FunctionPlan.FOLLOW)).delegationTarget())
    }

    @Test fun existingFixedSelectionDoesNotFallBackWhenRemoved() {
        val old = FunctionPlan(false, listOf(vendor))
        assertEquals("demo/a", reopen(old).delegationTarget())
        assertNull(old.merge(listOf(follow)).delegationTarget())
    }

    @Test fun followAndCurrentChatAreMutuallyExclusiveWithoutRemovingOtherProviders() {
        val plan = FunctionPlan(true, catalog, strategy = "order")
        val rows = plan.rows()
        val reference = rows.first()
        val concrete = rows[1]
        val other = rows[2]
        val chat = vendor.id to concrete.model.id
        val selected = plan.toggleTarget(rows, setOf(reference.key, other.key), concrete, chat)
        assertEquals(setOf(concrete.key, other.key), selected)
        assertEquals(setOf(reference.key, other.key), plan.toggleTarget(rows, selected, reference, chat))
        assertEquals(selected + reference.key, plan.toggleTarget(rows, selected, reference, null))
    }

    @Test fun hiddenSlotsSurviveFilteredMovesAndSave() {
        val plan = FunctionPlan(true, listOf(vendor), strategy = "order")
        val rows = plan.rows()
        val visible = listOf(rows.first(), rows.last())
        val moved = rows.moveVisible(visible, 1, 0)
        assertEquals(listOf("demo/c", "demo/b", "demo/a"), moved.map { it.model.id })
        val saved = plan.arranged(moved, moved.map { it.key }.toSet(), emptyMap())
        val reopened = requireNotNull(FunctionPlan.decode(saved.encode())).merge(listOf(vendor))
        assertEquals(moved.map { it.key }, reopened.rows().map { it.key })
        assertEquals(moved.map { it.model.id }, reopened.targets().map { it.second })
    }

    @Test fun automaticOrderMatchesDispatchAndUnknownStatsComeLast() {
        val stats = mapOf("demo/a" to RouteStat(false, 4.0, 2.0), "demo/c" to RouteStat(true, 0.0, 5.0))
        for (strategy in listOf("free", "cheap", "fast")) {
            val plan = FunctionPlan(true, listOf(vendor), strategy = strategy)
            val rows = plan.rows()
            val display = plan.sortedRows(rows, stats)
            val saved = plan.arranged(rows, rows.map { it.key }.toSet(), stats)
            assertEquals(if (strategy == "fast") "demo/a" else "demo/c", display.first().model.id)
            assertEquals("demo/b", display.last().model.id)
            assertEquals(display.map { it.model.id }, saved.targets().map { it.second })
        }
    }
}
