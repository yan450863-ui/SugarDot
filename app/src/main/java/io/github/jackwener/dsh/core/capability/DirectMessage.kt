package io.github.jackwener.dsh.core.capability

/** Only an explicit text message in a native chat. An OCR hit, share dialog or message bubble is not a recipient. */
internal object DirectMessage {
    private val titleControls = setOf("聊天信息", "聊天详情", "聊天设置", "Chat Info", "Chat info", "返回", "Back")
    private val filler = Regex("""^(?:嗯|你|请|帮我|麻烦|还是|再|直接|打开|去|在|用|通过|进入|给|向|到|的|上|里|[，, ])+""")
    private val verb = Regex("""^(?:给我|帮我)?(?:发送|发)(?:一条消息|一条信息|一句话|一条|一句|一个|个|条|消息)?[：:，, ]*""")

    fun matches(request: String, app: String, elements: List<UiElement>, button: UiElement, width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0 || request.length !in 3..256 ||
            button.system || !ScreenDecision.plainSend(button.label)) return false
        val draft = elements.singleOrNull { it.editable && !it.system } ?: return false
        val body = draft.text ?: return false
        if (!ScreenDecision.ordinaryText(body) || "disabled" in draft.flags ||
            button.x <= draft.x || kotlin.math.abs(button.y - draft.y) > width / 8) return false
        val header = elements.filter { !it.system && !it.editable && it.y in 1..(height / 5) }
        val controls = header.filter { it.label in titleControls && (it.x < width / 4 || it.x > width * 3 / 4) }
        val title = header.singleOrNull { el ->
            el.readable && el !in controls && el.x in width / 7..width * 3 / 4 && el.y < draft.y &&
                controls.any { kotlin.math.abs(it.y - el.y) <= width / 24 }
        }?.label ?: return false
        return requested(request.trim(), app, title, body)
    }

    // Parse only the instruction around the two literal values. Never treat a substring of a
    // longer recipient, quoted instruction, negation or generated paraphrase as authorization.
    private fun requested(request: String, app: String, title: String, body: String): Boolean {
        if (title.length !in 1..32 || title.any { it in "()（）\n" }) return false
        if (app.length !in 2..40 || app.isBlank() || app.any { it.isISOControl() }) return false
        val at = request.indexOf(title, request.lastIndexOf(app) + app.length)
        if (at < 0) return false
        val prefix = request.take(at)
        if (app !in prefix || prefix.split(app).any { it.isNotEmpty() && !filler.matches(it) }) return false
        val rest = request.drop(at + title.length).trimStart(' ', '，', ',')
        val action = verb.find(rest) ?: return false
        val message = rest.drop(action.value.length).trim()
        val literal = message.removeSuffix("。").trimEnd()
        return body == message || body == literal || literal == "“$body”" ||
            literal == "「$body」" || literal == "\"$body\""
    }
}
