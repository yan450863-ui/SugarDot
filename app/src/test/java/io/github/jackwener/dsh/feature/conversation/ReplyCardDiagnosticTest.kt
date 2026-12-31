package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ReplyCardDiagnosticTest {
    @Test fun cardsDoNotAcceptActionsOrInventReceipts() {
        val json = """{"type":"card","variant":"progress","title":"用量","progress":23,"fallback":"23%"}"""
        assertTrue(resolveVisual(json) is ReplyPart.Cards)
        assertTrue(resolveVisual(json.replace("23", "201")) is ReplyPart.Unrendered)
        assertTrue(resolveVisual(json.replace("\"variant\"", "\"action\":\"retry\",\"variant\"")) is ReplyPart.Unrendered)
        val battery = resolveVisual("""{"type":"card","source":"device_status.battery","fallback":"快照"}""") as ReplyPart.Cards
        assertNull(battery.boundTo(null, null))
        val tool = Block.Tool("k", "id", "device_status", "{}", null, ToolState.Done, "battery: 76%, charging\nnetwork: wifi", null, null, 1, 2)
        val turn = Turn("t", 1, null, listOf(tool, Block.Text("b", "", false)), 1, 3, TurnStatus.Completed, null, Usage())
        assertEquals(76f, battery.boundTo(turn, "b")!!.cards.single().progress!!, 0f)
        assertNull(battery.boundTo(turn, "k"))
        assertNull(battery.boundTo(turn.copy(blocks = listOf(tool.copy(state = ToolState.Error), turn.blocks.last())), "b"))
    }
    @Test fun htmlOnlyInDedicatedClosedFence() {
        val text = "```sugardot-html\n<style>b{color:red}</style><b>示例</b>\n```"
        assertTrue(replyParts(text).single() is ReplyPart.Html)
        assertEquals("示例", replyTextForCopy(text).trim())
        assertTrue(replyParts(text.replace("sugardot-html", "html")).single() is ReplyPart.Markdown)
        assertEquals(ReplyPart.Loading, replyParts(text.dropLast(3), true).single())
        for (bad in listOf("<script>x</script>", "<img src='x'>", "<svg onload='x'/>", "<iframe/>", "<meta http-equiv='refresh'>", "<div style='background:url(x)'>")) assertFalse(validFragment(bad))
    }
    @Test fun diagnosticsUseEvidenceAndNeverEchoSecrets() {
        val interrupted = TurnError("engine_lost", "PermissionHelper", null, null)
        assertTrue(diagnoseTurn(interrupted).cause.contains("尚未确认"))
        assertEquals("Android", diagnoseTurn(interrupted.copy(code = "PERMISSION_CHANGE")).source)
        fun issue(code: String, text: String = "") = diagnoseTurn(TurnError("llm", text, code, null))
        assertEquals("原因待确认", issue("403").source)
        assertFalse(issue("409").retry)
        assertEquals("账户与配置", issue("403", "MODEL_NOT_AVAILABLE").source)
        assertTrue(issue("HTTP_502").suspect)
        assertEquals("原因待确认", issue("other", "token count 502").source)
        assertFalse(issue("other", "HTTP 503 Authorization: Bearer secret").toString().contains("secret"))
        assertFalse(issue("sk-private-value").toString().contains("private"))
    }
    @Test fun noReplayAfterToolDispatch() {
        val start = LoggedEvent(1, "turn/start", 1, buildJsonObject {})
        val user = LoggedEvent(2, "user/message", 2, buildJsonObject {
            putJsonObject("source") { put("kind", "user") }; put("content", "hello")
        })
        assertTrue(safeForAutomaticRecovery(listOf(start,user)))
        assertFalse(safeForAutomaticRecovery(listOf(user)))
        assertFalse(safeForAutomaticRecovery(listOf(start,user,start.copy(type = "tool/call"))))
        assertFalse(safeForAutomaticRecovery(listOf(start,user,start.copy(type = "tool/result"))))
    }
    @Test fun svgSubsetHasFixedBounds() {
        assertEquals(3, canvasPath("M0 0 Q50 50 100 0 Z")?.size)
        assertNull(canvasPath("M0 0 L101 0")); assertNull(canvasPath("<svg/>"))
        assertNull(canvasPath("M0 0" + "L1 2".repeat(80)))
    }
}
