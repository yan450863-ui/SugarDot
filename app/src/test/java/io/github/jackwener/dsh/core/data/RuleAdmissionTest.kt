package io.github.jackwener.dsh.core.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Exercise the DAO's admission logic without a clock or running any device actions. */
class RuleAdmissionTest {
    private class Rules : RuleDao {
        val records = mutableListOf<RuleRunEntity>()
        var claims = 0
        override suspend fun runsSince(ruleId: Long, since: Long) = records.count { it.ruleId == ruleId && it.firedAt > since }
        override suspend fun claimRun(id: Long, expectedSpec: String, now: Long, notAfter: Long, once: Boolean): Int {
            claims++
            return if (expectedSpec == "current") 1 else 0
        }
        override suspend fun insertRun(r: RuleRunEntity): Long {
            records += r
            return records.size.toLong()
        }
        override fun observe() = error("unused")
        override fun observeOne(id: Long) = error("unused")
        override fun runs(ruleId: Long) = error("unused")
        override suspend fun all() = error("unused")
        override suspend fun get(id: Long) = error("unused")
        override suspend fun insert(r: RuleEntity) = error("unused")
        override suspend fun updateRuleSettings(id: Long, expectedSpec: String, spec: String, enabled: Boolean?, resetFired: Boolean) = error("unused")
        override suspend fun setEnabled(id: Long, enabled: Boolean) = error("unused")
        override suspend fun delete(id: Long) = error("unused")
        override suspend fun finishRun(id: Long, outcome: String) = error("unused")
    }

    private val dao = Rules()
    private suspend fun reserve(now: Long, spec: String = "current", rule: Long = 1) = dao.reserveRun(
        RuleRunEntity(ruleId = rule, firedAt = now, sessionId = null, outcome = "started"), spec, now - 60_000L, false, 50,
    )

    @Test fun pendingRunsCountUntilTheyLeaveTheRollingWindow() = runBlocking {
        repeat(50) { assertEquals(it + 1L, reserve(it * 61_000L)) }
        assertNull(reserve(50 * 61_000L))
        assertEquals(50, dao.claims)
        assertEquals(51L, reserve(50 * 61_000L, rule = 2))
        assertEquals(52L, reserve(86_400_000L))
    }

    @Test fun rejectedClaimDoesNotConsumeQuota() = runBlocking {
        assertNull(reserve(0L, "stale"))
        assertEquals(1L, reserve(0L))
    }
}
