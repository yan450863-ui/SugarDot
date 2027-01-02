package io.github.jackwener.dsh.core.capability

import kotlinx.serialization.json.*

internal object ScreenDecision {
    private val payment = Regex("支付|付款|转账|下单|购买|汇款|扣款|发红包|发送红包|\\b(pay|purchase|transfer|buy|checkout)\\b", RegexOption.IGNORE_CASE)
    private val credentials = Regex("密码|验证码|口令|\\b(password|passcode|otp|pin)\\b", RegexOption.IGNORE_CASE)
    private val chatAction = Regex("""发送|\bsend\b""", RegexOption.IGNORE_CASE)
    private val irreversible = Regex("删除|清空|注销|移除|卸载|发布|发表|提交订单|\\b(delete|erase|remove|uninstall|publish)\\b", RegexOption.IGNORE_CASE)

    fun takeover(label: String?, password: Boolean = false, includeChat: Boolean = true): String? {
        val text = label.orEmpty().trim()
        return when {
            password || credentials.containsMatchIn(text) -> "login"
            text in setOf("支付记录", "付款记录", "转账记录", "已删除文件", "最近删除") -> null
            payment.containsMatchIn(text) -> "payment"
            irreversible.containsMatchIn(text) || OutwardAction.matches(text, includeChat) ||
                includeChat && (plainSend(text) || chatAction.containsMatchIn(text)) -> "other"
            else -> null
        }
    }

    fun tapTakeover(label: String?, password: Boolean = false) =
        takeover(label, password, includeChat = false)

    // A native label and its accessibility description can differ by a role suffix.
    // Match the entire value. A recipient, count, payment or other extra words are not a role.
    private val sendLabel = Regex(
        """(?:发[ 　]?送(?:消息)?(?:[，,、 ]? ?按钮)?|send(?: message)?(?:,? button)?)""",
        RegexOption.IGNORE_CASE,
    )

    fun plainSend(label: String?) = label != null && sendLabel.matches(label.trim())

    // Never infer a field's purpose from its value (including the text just typed).
    private val searchIds = setOf("search", "searchbox", "searchbar", "searchfield", "searchinput", "searchedit",
        "searchedittext", "searchsrctext", "searchquery", "etsearch", "editsearch", "inputsearch")
    private val searchLabels = setOf("搜索", "搜索框", "搜索栏", "搜索内容", "请输入搜索内容", "请输入搜索关键词", "搜索商品",
        "search", "search box", "search field", "search here", "search query")
    private val sensitiveField = Regex("聊天|消息|私信|评论|回复|发送|验证码|密码|口令|支付|付款|转账|" +
        "chat|message|reply|comment|compose|send|password|passcode|verification|otp|payment|checkout", RegexOption.IGNORE_CASE)
    private val sendIds = setOf("send", "btnsend", "sendbtn", "sendbutton", "buttonsend", "sendmessage")
    private fun id(value: String?) = value.orEmpty().substringAfterLast('/').lowercase().replace("_", "").replace("-", "")

    fun separateTap(text: String?, desc: String?, resource: String?) =
        id(resource) in sendIds || takeover(text) != null || takeover(desc) != null ||
            listOfNotNull(text, desc).any { it.trim() in setOf("确认", "提交", "完成", "确定", "OK", "Done", "Submit") }

    private val confirmation = Regex("允许|同意|授权|安装|分享|转发|确认|确定|登录|提交|未知来源|\\b(allow|agree|authorize|install|share|forward|confirm|submit|sign in|ok|done)\\b", RegexOption.IGNORE_CASE)

    fun needsTapReview(text: String?, desc: String?, resource: String?) =
        separateTap(text, desc, resource) || listOfNotNull(text, desc).any(confirmation::containsMatchIn) ||
            resource?.substringBefore(':')?.let { it.endsWith(".permissioncontroller") || it.endsWith(".packageinstaller") } == true

    private fun searchLabel(label: String?) = label.orEmpty().trim().lowercase() in searchLabels

    // Shared by explicit action keys and the optional search after typing. Missing evidence is a draft.
    fun keyboardAllowed(
        field: UiElement, hint: String?, password: Boolean, elements: List<UiElement>, searchOnly: Boolean,
        actionLabel: String?,
    ): Boolean {
        if (password || !field.editable || field.system || "disabled" in field.flags) return false
        if (!searchOnly) return listOfNotNull(field.desc, hint, actionLabel).none {
            takeover(it) in listOf("login", "payment")
        }
        if (elements.any { plainSend(it.text) || plainSend(it.desc) || id(it.resId) in sendIds }) return false
        val metadata = listOfNotNull(field.resId?.substringAfterLast('/'), field.cls, field.desc, hint, actionLabel)
        if (metadata.any { sensitiveField.containsMatchIn(it) || takeover(it) != null }) return false
        if (!actionLabel.isNullOrBlank() && !searchLabel(actionLabel)) return false
        return id(field.resId) in searchIds || field.cls in setOf("SearchView", "SearchAutoComplete", "SearchEditText") ||
            searchLabel(hint) || (field.desc != field.text && searchLabel(field.desc))
    }

    // Formatting tolerance in TextInput.differs is for display only. Never submit a changed query.
    fun searchReadbackMatches(expected: String?, typed: String?, focused: String?): Boolean =
        !expected.isNullOrBlank() && expected.none { it.isISOControl() } && typed == expected && focused == expected

    fun ordinaryText(text: String): Boolean =
        text.isNotBlank() && !text.any { it.isISOControl() } &&
            !credentials.containsMatchIn(text) && !payment.containsMatchIn(text) &&
            !privateValue.containsMatchIn(text)

    private val privateValue = Regex("""\d{4,}|密钥|助记词|令牌|银行卡|身份证|红包|https?://|www\.|\b(token|secret|code)\b""", RegexOption.IGNORE_CASE)
}

internal data class CaptureArea(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun checkBounds(w: Int, h: Int): CaptureArea {
        if (x < 0 || y < 0 || width !in 1..w || height !in 1..h || x > w - width || y > h - height)
            throw InvalidArgsException("Crop must be inside the ${w}x$h screen in pixels")
        return this
    }
}

internal data class CaptureMap(
    val id: String, val at: Long, val display: Int, val rotation: Int, val screenWidth: Int, val screenHeight: Int,
    val area: CaptureArea, val width: Int, val height: Int, val page: Frame, val regions: String = "",
) {
    fun current(token: String, now: Long, d: Int, orientation: Int, w: Int, h: Int, fresh: Frame, selecting: Boolean = false,
                recheckRegion: Boolean = false) =
        id == token && (now - at in 0L..20_000L || recheckRegion && now >= at && !selecting) && display == d && rotation == orientation &&
            screenWidth == w && screenHeight == h && page.windowId != null &&
            (if (selecting) SugarDive.sameSelectionPage(page, fresh) else SugarDive.samePage(page, fresh))

    fun selection(args: JsonObject): List<Pair<Int, Int>> {
        val points = args["points"] as? JsonArray
        if (args.keys.any { it !in setOf("screen", "points", "frameId") } || args.reqStr("frameId") != id ||
            points == null || points.size !in 2..12) throw InvalidArgsException("Use frameId and 2–12 selection points alone.")
        return points.map { item ->
            val p = item as? JsonObject ?: throw InvalidArgsException("Each point needs x,y.")
            fun pixel(key: String) = (p[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                ?: throw InvalidArgsException("Use integer screenshot pixels.")
            if (p.size != 2) throw InvalidArgsException("Only x,y per point.")
            point(pixel("x"), pixel("y"))
        }
    }

    fun point(x: Int, y: Int): Pair<Int, Int> {
        if (x !in 0 until width || y !in 0 until height) throw InvalidArgsException("Point outside screenshot")
        return area.x + (x.toLong() * area.width / width).toInt() to area.y + (y.toLong() * area.height / height).toInt()
    }
}
