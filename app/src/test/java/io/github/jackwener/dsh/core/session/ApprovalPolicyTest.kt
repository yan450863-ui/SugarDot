package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset.*
import io.github.jackwener.dsh.core.model.Risk
import org.junit.Assert.*
import org.junit.Test

class ApprovalPolicyTest {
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
        }
        assertEquals(true, automaticToolApproval(Ask, "location_get", Risk.sensitive))
        assertEquals(true, automaticToolApproval(Ask, "browser_read", Risk.read))
    }

    @Test fun modeChangeSettlesPendingOrdinaryApprovalButCannotGrantCompanionAccess() {
        val click = PendingApproval("one", "chat", "jian_browser_click", "call", null, null, Risk.write, true)
        assertNull(presetApprovalOutcome(Ask, click))
        assertEquals(ApprovalOutcome.AllowOnce, presetApprovalOutcome(Full, click))
        assertEquals(ApprovalOutcome.Reject, presetApprovalOutcome(ReadOnly, click))
        val download = click.copy(toolName = "browser_download", followsPreset = false)
        assertNull(presetApprovalOutcome(Full, download))
        assertEquals(ApprovalOutcome.Reject, presetApprovalOutcome(ReadOnly, download))
        assertNull(presetApprovalOutcome(Full, click.copy(toolName = "sms_send")))
    }
}
