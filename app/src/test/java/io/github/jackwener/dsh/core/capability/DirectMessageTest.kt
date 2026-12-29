package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.core.model.PermissionPreset.*
import io.github.jackwener.dsh.core.session.ChatSendGate
import io.github.jackwener.dsh.core.session.LoggedEvent
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.SteerMessage
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DirectMessageTest {
    private val spoken = "嗯，你还是去还是去微信还是去微信上文件传输助手给我发一个早晨好。"
    private val back = UiElement("ImageView", null, "返回", null, 64, 147)
    private val title = UiElement("TextView", "文件传输助手", null, null, 540, 156)
    private val draft = UiElement("EditText", "早晨好", null, null, 447, 1268, editable = true)
    private val send = UiElement("Button", "发送", null, null, 970, 1270)
    private val start = LoggedEvent(1, "turn/start", 0, buildJsonObject { put("turn", 1) })
    private fun message(text: String, source: String = "user", seq: Long = 2) =
        LoggedEvent(seq, "user/message", 0, buildJsonObject {
            putJsonObject("source") { put("kind", source) }
            putJsonArray("content") { addJsonObject { put("type", "text"); put("text", text) } }
        })
    private val live = SessionLive("chat", running = true, events = listOf(start, message(spoken)), preset = Full)
    private fun checkChat(request: String = spoken, header: UiElement = title, input: UiElement = draft,
                          button: UiElement = send, extras: List<UiElement> = emptyList(), app: String = "微信") =
        DirectMessage.issue(request, app, listOf(back, header, input, button) + extras, button, 1080, 2340) == null

    @Test fun correctionDoesNotConsumeSendOrLeakTheDraft() {
        val gate = ChatSendGate()
        val pending = requireNotNull(gate.pending(Full) { live })
        fun inspect(h: UiElement = title, d: UiElement = draft) =
            DirectMessage.issue(pending.text, "微信", listOf(back, h, d, send), send, 1080, 2340)
        assertEquals(DirectMessage.Issue.RECIPIENT, inspect(title.copy(text = "另一个人")))
        assertEquals(DirectMessage.Issue.TITLE, inspect(title.copy(y = 620)))
        assertEquals(DirectMessage.Issue.DRAFT, inspect(d = draft.copy(text = "问好")))
        val sensitive = requireNotNull(inspect(d = draft.copy(text = "1234567")))
        assertEquals(DirectMessage.Issue.SENSITIVE, sensitive)
        assertFalse(sensitive.guidance.contains("1234567"))
        assertNull(inspect())
        assertTrue(pending.claim())
        assertFalse(pending.claim())
    }

    @Test fun reportedVoiceRequestCanTapExactlyOnceInFull() {
        val gate = ChatSendGate()
        val request = requireNotNull(gate.pending(Full) { live })
        assertTrue(checkChat(request.text))
        assertTrue(request.claim())
        assertFalse(request.claim())
        assertFalse(requireNotNull(gate.pending(Full) { live }).claim())
        assertEquals("other", ScreenDecision.takeover("发送"))
    }

    @Test fun literalMessageAndNamedChat() {
        assertTrue(checkChat("帮我在微信给小明发一句“早晨好”。", header = title.copy(text = "小明")))
        assertTrue(checkChat("请用微信给文件传输助手发个早晨好", header = title.copy(x = 208)))
        assertTrue(checkChat("微信给文件传输助手发送：早晨好", button = send.copy(text = null, desc = "Send")))
        assertFalse(checkChat("请在微信给小明发一句早晨好", header = title.copy(text = "小明(12)")))
        assertFalse(checkChat("微信给王小明发早晨好", header = title.copy(text = "小明")))
    }

    @Test fun requiresTheRequestedAppEvenWhenRecipientNamesCoincide() {
        assertTrue(checkChat("用聊天助手给小明发早晨好", header = title.copy(text = "小明"), app = "聊天助手"))
        assertFalse(checkChat("微信给小明发早晨好", header = title.copy(text = "小明"), app = "聊天助手"))
        assertFalse(checkChat("给小明发早晨好", header = title.copy(text = "小明")))
        assertFalse(checkChat(app = ""))
    }

    @Test fun changedTargetOrDraftStaysManual() {
        assertFalse(checkChat(header = title.copy(text = "另一个人"), extras = listOf(title.copy(y = 610))))
        assertFalse(checkChat(input = draft.copy(text = "早晨好，顺便帮个忙")))
        assertFalse(checkChat(input = draft.copy(text = "早晨")))
        assertFalse(checkChat(button = send.copy(y = 900)))
        assertFalse(checkChat(extras = listOf(draft)))
        assertFalse(checkChat(header = title.copy(system = true)))
        assertFalse(checkChat(header = title.copy(y = 610)))
        assertFalse(checkChat(extras = listOf(title.copy(text = "其他用户"))))
    }

    @Test fun noImplicitApprovalForNegationsSensitiveValuesOrOtherButtons() {
        for (prefix in listOf("不要", "只起草，别", "如果我说", "举例：", "明天再", "等我确认后"))
            assertFalse(prefix, checkChat(prefix + "微信给文件传输助手发早晨好"))
        for (text in listOf("验证码 123456", "转账", "密码", "红包", "998812", "https://example.com"))
            assertFalse(text, checkChat("微信给文件传输助手发$text", input = draft.copy(text = text)))
        for (label in listOf("发送验证码", "发送红包", "确认转账", "确认删除", "发表", "发布", "发送给朋友", "回复", "发送(2)")) {
            assertNotNull(label, ScreenDecision.takeover(label))
            assertFalse(label, checkChat(button = send.copy(text = label)))
        }
    }

    @Test fun onlyTheActiveLocalFullConversationCanSend() {
        for (preset in listOf(Ask, ReadOnly)) {
            assertNull(ChatSendGate().pending(preset) { live })
            assertNull(ChatSendGate().pending(Full) { live.copy(preset = preset) })
        }
        for (invalid in listOf(live.idle(), live.copy(hostId = "desktop"), live.copy(sessionId = "chat/child"),
            live.copy(sessionId = "auto_77_chat"), live.copy(waitingForNetwork = true),
            live.copy(steers = listOf(SteerMessage("new", "别发了"))))) {
            assertNull(ChatSendGate().pending(Full) { invalid })
        }
    }

    @Test fun neverUsePreviousTurnOrGeneratedInstructions() {
        val end = start.copy(seq = 3, type = "turn/end")
        for (events in listOf(live.events + end, live.events + end + start.copy(seq = 4),
            listOf(start, message(spoken, "plugin")), listOf(start, message("[DSH] $spoken")),
            listOf(start, message(spoken).copy(type = "tool/result"))))
            assertNull(ChatSendGate().pending(Full) { live.copy(events = events) })
        val steered = live.copy(events = live.events + message("不要发送", seq = 3))
        assertFalse(checkChat(requireNotNull(ChatSendGate().pending(Full) { steered }).text))
    }

    @Test fun recheckPermissionAndSteeringAfterPacing() {
        val gate = ChatSendGate()
        var state = live
        val pending = requireNotNull(gate.pending(Full) { state })
        state = live.copy(preset = ReadOnly)
        assertFalse(pending.claim())
        state = live.copy(events = live.events + message("别发了", seq = 3))
        assertFalse(pending.claim())
    }
}
