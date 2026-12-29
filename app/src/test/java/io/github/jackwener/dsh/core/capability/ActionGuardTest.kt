package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.core.capability.LoopGuard.Signal
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.ToolGroup
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ActionGuardTest {
    private fun tool(name: String, risk: Risk = Risk.write) = object : Tool(name, ToolGroup.Screen, risk, true, "", {}) {
        override suspend fun invoke(args: JsonObject, call: CallContext) = ToolResult.text("")
    }
    private val scroll = tool("screen_scroll")
    private val down = JsonObject(mapOf("direction" to JsonPrimitive("down")))

    private fun ActionGuard.call(t: Tool, args: JsonObject, screen: Int, outcome: ActionOutcome = ActionOutcome.Effective) =
        after("s1", t, args, ToolResult.text("done").withOutcome(outcome, screen))

    private fun ToolResult.message() = (content.single() as Content.Text).text

    @Test fun signatureIncludesTheScreen() {
        assertNotEquals(ActionGuard.signature(scroll, down, 1), ActionGuard.signature(scroll, down, 2))
        assertEquals(ActionGuard.signature(scroll, down, 1), ActionGuard.signature(scroll, down, 1))
        assertNull(ActionGuard.signature(tool("screen_read", Risk.read), JsonObject(emptyMap()), 1))
    }

    @Test fun scrollingAFeedIsNotARepeat() {
        val g = ActionGuard()
        repeat(30) { i -> assertEquals("done", g.call(scroll, down, screen = i).message()) }
    }

    @Test fun repeatOnlyAddsHintsAtThresholds() {
        val g = ActionGuard()
        g.call(tool("screen_read", Risk.read), down, 7, ActionOutcome.ReadChanged)
        val hits = (1..16).filter {
            val r = g.call(scroll, down, 7)
            assertTrue(r.ok && r.message().startsWith("done"))
            assertEquals(ActionOutcome.Effective, r.outcome)
            r.message().contains("[Navigation hint]")
        }
        assertEquals(listOf(3, 6, 12), hits)
        assertEquals("done", g.call(tool("screen_tap"), down, 8).message())
    }

    @Test fun noEffectAndRereadsNeverLockTheNextAction() {
        val g = ActionGuard()
        val read = tool("screen_read", Risk.read)
        repeat(14) { g.call(read, down, 1, ActionOutcome.ReadUnchanged) }
        repeat(14) { assertTrue(g.call(scroll, down, 1, ActionOutcome.NoEffect).ok) }
        assertTrue(g.call(read, down, 2, ActionOutcome.ReadChanged).ok)
        assertEquals("done", g.call(tool("screen_tap"), down, 3).message())
        g.reset("s1")
        assertEquals("done", g.call(scroll, down, 1).message())
    }

    @Test fun targetErrorSurvivesAndCorrectionCanRunWithoutUserMessage() {
        val g = ActionGuard()
        val tap = tool("screen_tap")
        val hits = (1..10).filter { i ->
            val r = g.after("s1", tap, JsonObject(mapOf("node" to JsonPrimitive("e$i"))),
                ToolResult.error("stale_target", "No tap"))
            assertTrue(!r.ok && r.errorCode == "stale_target")
            assertEquals(r.message(), r.errorMessage)
            r.message().contains("[Navigation hint]")
        }
        assertEquals(listOf(2, 4, 8), hits)
        assertEquals("done", g.call(tap, down, 7).message())
    }

    @Test fun refusalsUnknownSubmissionsAndHandoffsNeverGainRetryHints() {
        val g = ActionGuard()
        for (code in listOf("not_authorized", "permission_missing", "result_unknown", "user_took_over", "user_declined",
                "input_unconfirmed", "chat_sensitive", "chat_send_inactive", "screen_not_visible")) {
            val error = ToolResult.error(code, "already handled")
            repeat(14) { assertSame(error, g.after("s1", scroll, down, error)) }
        }
        for (name in listOf("app_note", "app_guide", "hand_to_user", "screen_find")) {
            val success = ToolResult.text("found")
            repeat(14) { assertSame(success, g.after("s1", tool(name), down, success)) }
        }
    }

    @Test fun repeatCountsOnlyTheLast16AndTracksEachTarget() {
        val g = LoopGuard()
        val hits = (1..40).mapNotNull { i -> g.record(if (i % 4 == 0) "tap e1" else "other $i", true, null) }
        assertEquals(listOf(Signal.Repeat to 3), hits)
        repeat(2) { g.record("tap e2", true, null) }
        assertEquals(Signal.Repeat to 3, g.record("tap e2", true, null))
    }

    @Test fun noEffectLadder() {
        val g = LoopGuard()
        val hits = (1..16).mapNotNull { g.record("a$it", true, ActionOutcome.NoEffect)?.second }
        assertEquals(listOf(3, 6, 9, 12), hits)
    }

    @Test fun anEffectiveActionResetsNoEffect() {
        val g = LoopGuard()
        repeat(2) { g.record("a$it", true, ActionOutcome.NoEffect) }
        g.record("b", true, ActionOutcome.Effective)
        assertNull(g.record("c", true, ActionOutcome.NoEffect))
        assertNull(g.record("d", true, ActionOutcome.NoEffect))
        assertEquals(Signal.NoEffect to 3, g.record("e", true, ActionOutcome.NoEffect))
    }

    @Test fun rereadsAndFailures() {
        val g = LoopGuard()
        assertEquals(listOf(5, 8, 12), (1..12).mapNotNull { g.record(null, true, ActionOutcome.ReadUnchanged)?.second })
        val f = LoopGuard()
        assertEquals(listOf(2, 4, 8), (1..8).mapNotNull { f.record("x$it", false, null)?.second })
        val ok = LoopGuard()
        ok.record("a", false, null); ok.record("b", true, null)
        assertNull(ok.record("c", false, null))
    }

    @Test fun pacingFirstFreeThenSpaced() {
        val p = OutwardPacing(Random(1))
        assertEquals(0, p.waitBefore("wx", 0))
        p.noteDone("wx", 0)
        val w = p.waitBefore("wx", 1_000)
        assertTrue("$w", w in 7_000..19_000)
        assertEquals("other apps are separate", 0, p.waitBefore("qq", 1_000))
        assertEquals("time already spent counts", 0, p.waitBefore("wx", 21_000))
    }

    @Test fun pacingGrowsButIsCapped() {
        val p = OutwardPacing(Random(7))
        var now = 0L
        repeat(40) { p.noteDone("app", now); now += 31_000 }
        // 39 earlier ones in the window: 8–20 s grew by 0.5/1 s each, capped at 30 s.
        val gap = p.waitBefore("app", now - 31_000)
        assertTrue("$gap", gap in 27_500..OutwardPacing.MAX_GAP_MS)
    }
}
