package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset.*
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.PUBLIC_FEEDBACK_TOOL
import org.junit.Assert.*
import org.junit.Test

class ApprovalPolicyTest {
    @Test fun extensionChangesArePerActionAndRemovalAlwaysAsks() {
        val tool = "extension_manage"
        assertEquals(false, automaticToolApproval(ReadOnly, tool, Risk.write))
        assertNull(automaticToolApproval(Ask, tool, Risk.write))
        assertEquals(true, automaticToolApproval(Full, tool, Risk.write))
        assertNull(automaticToolApproval(Full, tool, Risk.write, explicitAsk = true))
        assertFalse(canGrantToolForSession(tool, Risk.write, explicitAsk = false))
    }

    @Test fun fullAppliesToBrowserShellAndAuthorizedFileTransfers() {
        for (name in listOf("bash", "adb_shell", "jian_browser_click", "file_export_to_agent", "file_move_to_agent")) {
            assertEquals(name, true, automaticToolApproval(Full, name, Risk.dangerous))
            assertEquals(name, false, automaticToolApproval(ReadOnly, name, Risk.write))
            assertNull(name, automaticToolApproval(Ask, name, Risk.write))
        }
    }

    @Test fun outwardMessagesStillAskAndReadOnlyCannotBorrowSessionGrants() {
        for (name in listOf("sms_send", "notification_reply")) {
            assertNull(automaticToolApproval(Full, name, Risk.write))
            assertNull(automaticToolApproval(Ask, name, Risk.write))
            assertEquals(false, automaticToolApproval(ReadOnly, name, Risk.write))
            assertFalse(canGrantToolForSession(name, Risk.write, explicitAsk = false))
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
        assertFalse(canGrantToolForSession(tool, Risk.write, explicitAsk = true))
        assertTrue(canGrantToolForSession(tool, Risk.write, explicitAsk = false))
    }

    @Test fun publicIssueInAskCannotReuseSessionApproval() {
        assertNull(automaticToolApproval(Ask, PUBLIC_FEEDBACK_TOOL, Risk.write))
        assertNull(automaticToolApproval(Full, PUBLIC_FEEDBACK_TOOL, Risk.write))
        assertEquals(false, automaticToolApproval(ReadOnly, PUBLIC_FEEDBACK_TOOL, Risk.write))
        assertFalse(canGrantToolForSession(PUBLIC_FEEDBACK_TOOL, Risk.write, explicitAsk = false))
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
            assertFalse(canGrantToolForSession(name, Risk.write, false))
        }
        assertTrue(browserRequiresReview("click", "支付"))
        assertTrue(browserRequiresReview("press", "删除"))
        assertTrue(browserRequiresReview("submit", ""))
        assertFalse(browserRequiresReview("click", "下一页"))
    }
}
