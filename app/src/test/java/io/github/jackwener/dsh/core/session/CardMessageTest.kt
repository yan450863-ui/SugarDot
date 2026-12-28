package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.Risk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardMessageTest {
    private val a = PendingApproval("a", "chat", "write", null, "edit", null, Risk.write, true)
    private val q = PendingQuestion("q", "chat", emptyList())
    private val live = SessionLive("chat", running = true).withPending(q).withPending(a)

    @Test fun rejectsStaleAndHiddenRequests() {
        assertTrue(live.canReplyTo(a, "换种办法"))
        assertFalse(live.canReplyTo(q, "隐藏问题"))
        assertFalse(live.canReplyTo(a.copy(), "旧卡片"))
        assertFalse(live.canReplyTo(a, "  "))
        assertFalse(live.idle().canReplyTo(a, "结束"))
        assertTrue(live.withoutPending(a.requestKey).canReplyTo(q, "新要求"))
    }

    @Test fun noTakeoverOrSpaceSelectionFromText() {
        val asking = PendingTakeover("t", "chat", "screen_tap", "check")
        val moved = asking.copy(stage = PendingTakeover.Stage.HandedOver)
        assertTrue(live.withPending(asking).canReplyTo(asking, "换种办法"))
        assertFalse(live.withPending(moved).canReplyTo(moved, "不允许"))
        val space = q.copy(jianSpaceCard = true)
        assertFalse(live.withoutAnyPending().withPending(space).canReplyTo(space, "AI"))
    }
}
