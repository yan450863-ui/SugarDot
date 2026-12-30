package io.github.jackwener.dsh.core.remote

import org.junit.Assert.*
import org.junit.Test

class DesktopStateTest {
    @Test fun phoneSelectionIsLocalEvenWhenTheDesktopCannotReceive() {
        val draft = DesktopDraft("keep this", "prior")
        val file = DesktopUpload("content://media/42", "photo.png", 500, image = true)
        val selected = draft.attach(file)
        assertEquals("keep this", selected.text)
        assertNull(selected.requestId)
        assertEquals(file, selected.file)
        assertNull(selected.file?.receipt)
        assertNull(DesktopReply(preview = "outside", uploadAllowed = true).uploadIssue())
        assertEquals("inbox_denied", DesktopReply(preview = "outside", uploadAllowed = false).uploadIssue())
        assertEquals("upload_unsupported", DesktopReply(preview = "outside").uploadIssue())
        assertEquals("inbox_denied", DesktopReply(uploadAllowed = false).uploadIssue())
        assertEquals("upload_unsupported", DesktopReply().uploadIssue())
        assertNull(DesktopReply(uploadAllowed = true).uploadIssue())
        assertEquals(DesktopDraft("keep this"), selected.attach(null))
    }

    @Test fun replacingPhoneAttachmentDropsThePreviousRequestAndReceipt() {
        val first = DesktopUpload("content://documents/1", "first.txt", 1, receipt = "old")
        val next = DesktopUpload("content://documents/2", "next.txt", 2)
        val pending = DesktopDraft("same text", "old-id", first).attach(next).submitting()
        assertNotEquals("old-id", pending.requestId)
        assertEquals(next, pending.file)
        assertEquals(pending, pending.submitting())
    }

    @Test fun liveFramesStayInOneTurnAndNeverDuplicatePersistedText() {
        val user = DesktopMessage(1L, "user", "test")
        val page = DesktopReply(messages = listOf(user), liveTurn = "t", running = true)
        val frame = DesktopLive("codex:x", "t", "i", "abc")
        val partial = page.withLive(frame)
        assertEquals(listOf("test", "abc"), partial.messages.map { it.text })
        assertEquals(partial, partial.withLive(frame.copy(text = "ab")))
        assertEquals(page, page.withLive(frame.copy(turn = "old")))
        assertEquals(2, partial.withLive(frame.copy(text = "abcd")).messages.size)
        val tool = DesktopMessage(3, "tool", "search", itemId = "search", turnId = "t")
        val next = partial.copy(messages = partial.messages + tool).withLive(frame.copy(text = "abcd"))
        assertEquals("abcd", next.messages[1].text)
        assertEquals(tool, next.messages.last())
        assertEquals(page.copy(running = false), page.copy(running = false).withLive(frame))
    }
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
