package io.github.jackwener.dsh.core.capability

/** Only an explicit text message in a verified chat. An OCR hit, share dialog or message bubble is not a recipient. */
internal object DirectMessage {
    internal val titleControls = setOf("聊天信息", "聊天详情", "聊天设置", "Chat Info", "Chat info", "返回", "Back")
    private val filler = Regex("""^(?:嗯|你|请|帮我|麻烦|还是|再|前台屏幕|后台屏幕|前台|后台|主屏|直接|打开|去|在|用|通过|进入|给|向|到|的|上|里|[，, ])+""")
    private val verb = Regex("""^(?:给我|帮我)?(?:发送|发)(?:一条消息|一条信息|一句话|一条|一句|一个|个|条|消息)?[：:，, ]*""")

    enum class Issue(val code: String, val guidance: String) {
        APP("chat_app_mismatch", "应用与指令不符或已切换。重新打开用户指定的应用，再读取聊天页。"),
        TITLE("chat_title_unreadable", "没有读到唯一的聊天标题。收起遮挡或等待页面稳定后重新读屏，不能用消息气泡代替标题。"),
        RECIPIENT("chat_recipient_mismatch", "标题与指定对象不匹配。保留现有草稿，返回会话列表，重新选择指定对象并核对标题。"),
        FIELD("chat_input_unavailable", "找不到唯一可读的正文输入框。关闭弹窗或搜索面板，重新定位聊天输入框。"),
        DRAFT("chat_draft_mismatch", "草稿与原文不一致。核对标题和完整输入框，只修正本轮自己输入的内容，已有草稿先询问。"),
        BUTTON("chat_button_unavailable", "无法核对原生发送控件。请重新读屏，使用输入框旁的控件编号。"),
        BUTTON_SOURCE("chat_button_unavailable", "请重新读取输入框旁唯一的发送按钮，使用当前控件或文字编号。"),
        BUTTON_WINDOW("chat_button_unavailable", "发送控件与当前聊天窗口不一致。重新核对应用和聊天页。"),
        BUTTON_INACTIVE("chat_button_unavailable", "发送控件仍不可见或未启用。请检查输入框状态，保留草稿。"),
        BUTTON_ACTION("chat_button_unavailable", "目标及其父控件都未提供原生点击动作。请核对输入框旁可点击的发送控件。"),
        BUTTON_LABEL("chat_button_unavailable", "控件文字、无障碍描述或点击动作与普通发送不符。请核对控件用途。"),
        BUTTON_POSITION("chat_button_unavailable", "所选发送控件不在正文输入框右侧同一行。请检查是否选中了聊天记录里的文字。"),
        REQUEST("chat_request_unclear", "本轮未能明确识别应用、对象和发送原文。只向用户确认不明确的部分，不能自行推测。"),
        SENSITIVE("chat_sensitive", "正文含连续数字等潜在敏感内容或超出普通文本范围。保留原文，请用户核对后接手，不要改写或拆分。"),
        PROTECTED("chat_protected", "此窗口或输入框需要用户处理。保留现场，请用户接手。"),
        ;

        fun result() = ToolResult.error(code, "未点击发送。$guidance")
    }

    fun issue(request: String, app: String, elements: List<UiElement>, button: UiElement, width: Int, height: Int): Issue? {
        if (width <= 0 || height <= 0 || button.system || !ScreenDecision.plainSend(button.label)) return Issue.BUTTON
        val draft = elements.singleOrNull { it.editable && !it.system } ?: return Issue.FIELD
        val body = draft.text ?: return Issue.FIELD
        if ("disabled" in draft.flags) return Issue.FIELD
        if (button.x <= draft.x || kotlin.math.abs(button.y - draft.y) > width / 8) return Issue.BUTTON_POSITION
        val header = elements.filter { !it.system && !it.editable && it.y in 1..(height / 5) }
        val controls = header.filter { it.label in titleControls && (it.x < width / 4 || it.x > width * 3 / 4) }
        val title = header.singleOrNull { el ->
            el.readable && el !in controls && el.x in width / 7..width * 3 / 4 && el.y < draft.y &&
                controls.any { kotlin.math.abs(it.y - el.y) <= width / 24 }
        }?.label ?: return Issue.TITLE
        return checkMessage(request, app, title, body)
    }

    fun checkMessage(request: String, app: String, title: String, body: String): Issue? {
        if (!ScreenDecision.ordinaryText(body)) return Issue.SENSITIVE
        if (request.length !in 3..256) return Issue.REQUEST
        return requested(request.trim(), app, title, body)
    }

    // Parse only the instruction around the two literal values. Never treat a substring of a
    // longer recipient, quoted instruction, negation or generated paraphrase as authorization.
    private fun requested(request: String, app: String, title: String, body: String): Issue? {
        if (title.length !in 1..32 || title.any { it in "()（）\n" }) return Issue.TITLE
        if (app.length !in 2..40 || app.isBlank() || app.any { it.isISOControl() }) return Issue.APP
        if (app !in request) return Issue.REQUEST
        val at = request.indexOf(title, request.lastIndexOf(app) + app.length)
        if (at < 0) return Issue.RECIPIENT
        val prefix = request.take(at)
        if (app !in prefix || prefix.split(app).any { it.isNotEmpty() && !filler.matches(it) }) return Issue.REQUEST
        val rest = request.drop(at + title.length).trimStart(' ', '，', ',')
        val action = verb.find(rest) ?: return Issue.REQUEST
        val message = rest.drop(action.value.length).trim()
        val literal = message.removeSuffix("。").trimEnd()
        return if (body == message || body == literal || literal == "“$body”" ||
            literal == "「$body」" || literal == "\"$body\"") null else Issue.DRAFT
    }
}
