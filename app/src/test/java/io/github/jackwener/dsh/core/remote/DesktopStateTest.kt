package io.github.jackwener.dsh.core.remote

import org.junit.Assert.*
import org.junit.Test

class DesktopStateTest {
    private fun page(vararg ids: Long, more: Boolean = true) = DesktopReply(
        messages = ids.map { DesktopMessage(it, "assistant", "reply $it") }, more = more, cursor = ids.lastOrNull())

    @Test fun onlyRemoveTheMultiplexerLabel() {
        val row = DesktopRow("id", "title", "DSH · demo", false, 0L)
        assertEquals("demo", row.withoutBridgePrefix().project)
        assertEquals("DSH · demo", row.copy(assistant = "codex").withoutBridgePrefix().project)
        assertEquals("folder/DSH · demo", row.copy(project = "folder/DSH · demo").withoutBridgePrefix().project)
    }

    @Test fun unconfirmedPromptRetainsIdentityUntilEdited() {
        val sent = DesktopDraft("hello").submitting()
        assertNotNull(sent.requestId)
        assertEquals(sent.requestId, sent.edit(" hello ").submitting().requestId)
        assertNotEquals(sent.requestId, sent.edit("changed").submitting().requestId)
        assertNull(sent.edit("").requestId)
    }

    @Test fun olderPageDoesNotOverrideRouteOrDuplicateMessages() {
        val current = page(30, 40).copy(running = true, selected = DesktopModel("test", "chosen"))
        val merged = current.mergePage(page(10, 20, 30, more = false), older = true)
        assertEquals(listOf(10L, 20L, 30L, 40L), merged.messages.map { it.seq })
        assertTrue(merged.running)
        assertFalse(merged.more)
        assertEquals(current.selected, merged.selected)
        assertEquals(current.cursor, merged.cursor)
    }

    @Test fun disconnectedPagesPreserveTheOlderMessagesEntryPoint() {
        val old = page(10, 20, more = false)
        val recent = page(200, 210)
        assertEquals(recent, old.mergePage(recent, older = false))
        assertTrue(old.mergePage(recent, older = false).more)
    }

    @Test fun refreshReplacesOverlappingTailAndHonorsTruncation() {
        val current = page(10, 20, 30, more = false)
        val merged = current.mergePage(page(20, 30, 40), older = false)
        assertEquals(listOf(10L, 20L, 30L, 40L), merged.messages.map { it.seq })
        assertFalse(merged.more)
        val reset = page(30, more = false)
        assertEquals(reset, merged.mergePage(reset, older = false))
        assertEquals(emptyList<DesktopMessage>(), merged.mergePage(page(), older = false).messages)
    }
}
