package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset.*
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.PUBLIC_FEEDBACK_TOOL
import org.junit.Assert.*
import org.junit.Test

class ApprovalPolicyTest {
    @Test fun repositoryWritesRespectPresetAndStayWithinOneRepositoryAndAction() {
        val tool = "github_work"
        assertEquals(false, automaticToolApproval(ReadOnly, tool, Risk.write))
        assertNull(automaticToolApproval(Ask, tool, Risk.write))
        assertEquals(true, automaticToolApproval(Full, tool, Risk.write))
        fun scope(repo: String, action: String) = turnApprovalScope(tool, """{"repo":"$repo","action":"$action"}""")
        assertNotEquals(scope("a/b", "commit_pr"), scope("a/c", "commit_pr"))
        assertNotEquals(scope("a/b", "commit_pr"), scope("a/b", "release"))
    }

    private fun message(seq: Long, text: String, kind: String = "user") = LoggedEvent(seq, "user/message", seq,
        requireNotNull(parseArgs("""{"source":{"kind":"$kind"},"content":[{"type":"text","text":"$text"}]}""")))

    @Test fun notebookPromptSkipsAnInternalContinuationAfterTheUserMessage() {
        val history = listOf(message(1, "打开微信"), message(2, "查看表情"))
        assertEquals("查看表情", history.notebookPromptText())
        val resumed = history + message(3, "[DSH] 继续任务") + message(4, "[DSH] 恢复任务")
        assertEquals("查看表情", resumed.notebookPromptText())
        assertEquals("停止", (resumed + message(5, "停止")).notebookPromptText())
    }

    @Test fun notebookPromptDoesNotTreatAnInternalOnlyHistoryAsUserWork() {
        val events = listOf(message(1, "自动任务", "system"), message(2, "[DSH] 继续任务"))
        assertNull(events.notebookPromptText())
    }

    @Test fun extensionChangesArePerActionAndRemovalAlwaysAsks() {
        val tool = "extension_manage"
        assertEquals(false, automaticToolApproval(ReadOnly, tool, Risk.write))
        assertNull(automaticToolApproval(Ask, tool, Risk.write))
        assertEquals(true, automaticToolApproval(Full, tool, Risk.write))
        assertNull(automaticToolApproval(Full, tool, Risk.write, explicitAsk = true))
        assertFalse(canGrantToolForTurn(tool, Risk.write, explicitAsk = false))
    }

    @Test fun fullAppliesToBrowserShellAndAuthorizedFileTransfers() {
        for (name in listOf("bash", "adb_shell", "jian_browser_click", "file_export_to_agent", "file_move_to_agent")) {
            assertEquals(name, true, automaticToolApproval(Full, name, Risk.dangerous))
            assertEquals(name, false, automaticToolApproval(ReadOnly, name, Risk.write))
            assertNull(name, automaticToolApproval(Ask, name, Risk.write))
        }
    }

    @Test fun outwardMessagesStillAskAndReadOnlyCannotBorrowTurnGrants() {
        for (name in listOf("sms_send", "notification_reply")) {
            assertNull(automaticToolApproval(Full, name, Risk.write))
            assertNull(automaticToolApproval(Ask, name, Risk.write))
            assertEquals(false, automaticToolApproval(ReadOnly, name, Risk.write))
            assertFalse(canGrantToolForTurn(name, Risk.write, explicitAsk = false))
        }
        assertEquals(true, automaticToolApproval(Ask, "location_get", Risk.sensitive))
        assertEquals(true, automaticToolApproval(Ask, "browser_read", Risk.read))
    }

    @Test fun explicitExtensionAskAlwaysRequiresAPerCallCard() {
        val tool = "mcp__git__write"
        val reason = "$tool: {}"
        val marker = "@sugardot/approval:extension-confirm/v1\n"
        assertEquals(reason, extensionApprovalReason(marker + reason, tool))
        assertNull(extensionApprovalReason(marker + reason, "mcp__git__read"))
        assertNull(extensionApprovalReason(reason, tool))
        assertNull(automaticToolApproval(Full, tool, Risk.write, explicitAsk = true))
        assertNull(automaticToolApproval(Ask, tool, Risk.sensitive, explicitAsk = true))
        assertEquals(false, automaticToolApproval(ReadOnly, tool, Risk.write, explicitAsk = true))
        assertFalse(canGrantToolForTurn(tool, Risk.write, explicitAsk = true))
        assertTrue(canGrantToolForTurn(tool, Risk.write, explicitAsk = false))
    }

    @Test fun publicIssueInAskCannotReuseTurnApproval() {
        assertNull(automaticToolApproval(Ask, PUBLIC_FEEDBACK_TOOL, Risk.write))
        assertNull(automaticToolApproval(Full, PUBLIC_FEEDBACK_TOOL, Risk.write))
        assertEquals(false, automaticToolApproval(ReadOnly, PUBLIC_FEEDBACK_TOOL, Risk.write))
        assertFalse(canGrantToolForTurn(PUBLIC_FEEDBACK_TOOL, Risk.write, explicitAsk = false))
    }

    @Test fun anExplicitReviewIsNeverApprovedByTheCurrentPreset() {
        for (mode in listOf(Full, Ask)) {
            assertNull(automaticToolApproval(mode, "browser_act", Risk.write, explicitAsk = true))
            assertNull(automaticToolApproval(mode, "sms_send", Risk.write))
        }
        assertEquals(false, automaticToolApproval(ReadOnly, "browser_act", Risk.write, explicitAsk = true))
    }

    @Test fun destructiveTransactionsAndBrowserSubmissionAreAlwaysReviewed() {
        for (name in listOf("file_delete", "setting_put", "rule_delete")) {
            assertNull(automaticToolApproval(Full, name, Risk.dangerous))
            assertFalse(canGrantToolForTurn(name, Risk.write, false))
        }
        assertTrue(browserRequiresReview("click", "支付"))
        assertTrue(browserRequiresReview("press", "删除"))
        assertTrue(browserRequiresReview("submit", ""))
        assertFalse(browserRequiresReview("click", "下一页"))
    }

    @Test fun screenGrantCoversOnlyOrdinaryActionsOnTheApprovedDisplay() {
        val main = turnApprovalScope("screen_tap", """{"screen":"main","node":"e350"}""")
        assertEquals("screen:main", main)
        assertEquals(main, turnApprovalScope("screen_type", """{"node":"e391","screen":"main","text":"喜鹊"}"""))
        assertEquals(main, turnApprovalScope("screen_swipe", """{"screen":"main"}"""))
        assertNotEquals(main, turnApprovalScope("screen_scroll", """{"direction":"up"}"""))
        assertNotEquals(main, turnApprovalScope("file_write", null))
        assertNull(turnApprovalScope("screen_type", null))
        assertNull(turnApprovalScope("screen_tap", """{"kind":"long","node":"e1"}"""))
        assertNull(turnApprovalScope("screen_tap", """{"routeId":"r1"}"""))
        assertNull(turnApprovalScope("screen_tap", """{"text":"发送"}"""))
        assertNull(turnApprovalScope("screen_type", """{"screen":"main","submit":true}"""))
        assertNull(turnApprovalScope("screen_tap", """{"screen":"main","text":"支付"}"""))
    }

    @Test fun keyGrantsStayOnOneDisplayAndOneNavigationKey() {
        val back = turnApprovalScope("screen_key", """{"screen":"main","key":"back"}""")
        assertEquals("key:screen:main:back", back)
        assertNotEquals(back, turnApprovalScope("screen_key", """{"key":"back"}"""))
        assertNotEquals(back, turnApprovalScope("screen_key", """{"screen":"main","key":"home"}"""))
        assertNull(turnApprovalScope("screen_key", """{"screen":"main","key":"enter"}"""))
        assertNull(turnApprovalScope("screen_key", null))
    }

    @Test fun turnGrantsExpireAtTheEndEvenIfTheConversationKeepsRunning() {
        fun event(seq: Long, type: String) = LoggedEvent(seq, type, 0, kotlinx.serialization.json.JsonObject(emptyMap()))
        val first = SessionLive("a", running = true, events = listOf(event(1, "turn/start"), event(2, "tool/call")))
        assertEquals(1L, first.approvalTurn())
        assertNull(first.copy(running = false).approvalTurn())
        val done = first.copy(events = first.events + event(3, "turn/end"))
        assertNull(done.approvalTurn())
        assertEquals(4L, done.copy(events = done.events + event(4, "turn/start")).approvalTurn())
    }

    @Test fun approvalPurposeIsBoundToOnePublicCall() {
        fun event(type: String, data: String) = LoggedEvent(1, type, 0, requireNotNull(parseArgs(data)))
        val call = """{"type":"tool-call","name":"screen_type","id":"c"}"""
        fun reply(parts: String) = event("assistant/message", """{"message":{"content":[$parts]}}""")
        val text = """{"type":"text","text":"查找喜鹊网关入口。"}"""
        val sample = listOf(reply("$text,$call"), event("tool/call", """{"callId":"c"}"""))
        assertEquals("查找喜鹊网关入口。", sample.approvalPurpose("screen_type", "c"))
        assertNull(sample.approvalPurpose("screen_type", "other"))
        assertNull(sample.approvalPurpose("screen_tap", "c"))
        assertNull((sample + event("turn/end", "{}")).approvalPurpose("screen_type", "c"))
        assertNull((sample + reply(call)).approvalPurpose("screen_type", "c"))
        assertNull(listOf(reply("$text,$call,$call")).approvalPurpose("screen_type", "c"))
        assertNull(listOf(reply("""{"type":"reasoning","text":"hidden"},$call""")).approvalPurpose("screen_type", "c"))
        assertNull(listOf(reply("""{"type":"text","text":"{}"},$call""")).approvalPurpose("screen_type", "c"))
    }
}
