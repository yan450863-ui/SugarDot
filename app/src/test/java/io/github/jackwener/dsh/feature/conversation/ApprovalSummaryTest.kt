package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApprovalSummaryTest {
    @Test fun extensionCardsShowTheRequestedTargetEvenForReasonOnlyReceipts() {
        val reason = """extension_manage: {"action":"remove","kind":"skill","name":"opt5-check-731"}"""
        val remove = requireNotNull(approvalDisplayArgs("extension_manage", "{}", reason))
        assertEquals(R.string.ext_uninstall, extensionApprovalAction(remove))
        assertEquals("opt5-check-731", extensionApprovalTarget(remove))
        val raw = """{"action":"update","kind":"plugin","name":"demo","version":"1.1.0"}"""
        val update = requireNotNull(approvalDisplayArgs("extension_manage", raw, reason))
        assertEquals(R.string.upd_update, extensionApprovalAction(update))
        assertEquals(R.string.mp_update_enable, extensionApprovalAction(Json.parseToJsonElement(raw.replace("plugin", "magpie")).jsonObject))
        assertEquals(R.string.mp_install_enable, extensionApprovalAction(Json.parseToJsonElement(raw.replace("plugin", "magpie").replace("update", "install")).jsonObject))
        assertEquals("demo · 1.1.0", extensionApprovalTarget(update))
        assertNull(approvalDisplayArgs("extension_manage", null, reason.dropLast(1)))
    }

    @Test fun missingWriteArgumentsMayUseOnlyTheMatchingCompleteReceiptForDisplay() {
        val reason = """write: {"file_path":"ux3-before.svg","content":"<svg/>"}"""
        assertEquals("ux3-before.svg", approvalDisplayArgs("write", null, reason)?.approvalString("file_path"))
        assertEquals("primary", approvalDisplayArgs("write", """{"file_path":"primary"}""", reason)?.approvalString("file_path"))
        assertNull(approvalDisplayArgs("write", "{truncated", reason))
        assertNull(approvalDisplayArgs("write", null, reason.dropLast(1)))
        assertNull(approvalDisplayArgs("edit", null, reason))
    }
    @Test fun newFoldersAndWritesIdentifyOnlyTheirTargets() {
        val dirs = Json.parseToJsonElement("""{"paths":["docs","design"]}""").jsonObject
        val write = Json.parseToJsonElement("""{"path":"docs/t.txt","content":"text"}""").jsonObject
        assertEquals(listOf("docs", "design"), approvalFileSummary("file_mkdir", dirs)?.paths?.map { it.first })
        assertEquals(listOf("docs/t.txt" to null), approvalFileSummary("file_write", write)?.paths)
        val malformed = Json.parseToJsonElement("""{"paths":["a",null,"b"]}""").jsonObject
        assertNull(approvalFileSummary("file_delete", malformed))
    }

    @Test fun structuredCopyShowsEverySourceAndDestination() {
        val args = Json.parseToJsonElement("""{"copy":true,"items":[{"from":"one.txt","to":"archive/"},{"from":"two.txt","to":"other.txt"}]}""").jsonObject
        val result = checkNotNull(approvalFileSummary("file_move", args))
        assertEquals(R.string.approval_copy_files, result.action)
        assertEquals(listOf("one.txt" to "archive/", "two.txt" to "other.txt"), result.paths)
    }

    @Test fun literalShellMovePreservesPathQuotingAndDestination() {
        val args = buildJsonObject { put("command", """mv -- '"quoted".txt' "notes folder/"""") }
        val result = checkNotNull(approvalFileSummary("bash", args))
        assertEquals(R.string.tool_file_move, result.action)
        assertEquals(listOf("\"quoted\".txt" to "notes folder/"), result.paths)
    }

    @Test fun incompleteMoveAndCompoundOrExpandedShellUseOriginalDetails() {
        val incomplete = Json.parseToJsonElement("""{"items":[{"from":"a","to":"b"},{"from":"c"}]}""").jsonObject
        assertNull(approvalFileSummary("file_move", incomplete))
        for (command in listOf("mv a b; echo c", "mv -f a b", "mv \"\$HOME/a\" b", "mv *.txt b", "mv 'a'b c")) {
            assertNull(command, approvalFileSummary("bash", buildJsonObject { put("command", command) }))
        }
    }

    @Test fun deviceReceiptIsOnlyADisplayFallbackForTheMatchingAction() {
        val json = """{"node":"e391","screen":"main","text":"喜鹊"}"""
        val reason = """Android screen tool "screen_type" (risk: write, needs unlock) wants to run with $json"""
        assertEquals(json, deviceApprovalPayload("screen_type", reason))
        assertEquals("喜鹊", approvalDisplayArgs("screen_type", null, reason)?.approvalString("text"))
        assertNull(approvalDisplayArgs("screen_tap", null, reason))
        assertNull(approvalDisplayArgs("screen_type", null, reason.dropLast(1)))
        assertEquals("新值", approvalDisplayArgs("screen_type", """{"text":"新值"}""", reason)?.approvalString("text"))
    }
}
