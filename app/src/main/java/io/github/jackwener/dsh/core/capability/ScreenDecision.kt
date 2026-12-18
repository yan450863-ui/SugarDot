package io.github.jackwener.dsh.core.capability

internal object ScreenDecision {
    private val payment = Regex("支付|付款|转账|下单|购买|汇款|扣款|\\b(pay|purchase|transfer|buy|checkout)\\b", RegexOption.IGNORE_CASE)
    private val credentials = Regex("密码|验证码|口令|\\b(password|passcode|otp|pin)\\b", RegexOption.IGNORE_CASE)
    private val irreversible = Regex("删除|清空|注销|移除|卸载|发送|发布|发表|提交订单|\\b(delete|erase|remove|uninstall|send|publish)\\b", RegexOption.IGNORE_CASE)

    fun takeover(label: String?, password: Boolean = false): String? {
        val text = label.orEmpty().trim()
        return when {
            password || credentials.containsMatchIn(text) -> "login"
            payment.containsMatchIn(text) -> "payment"
            irreversible.containsMatchIn(text) || OutwardAction.matches(text) -> "other"
            else -> null
        }
    }
}

internal data class CaptureArea(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun checkBounds(w: Int, h: Int): CaptureArea {
        if (x < 0 || y < 0 || width !in 1..w || height !in 1..h || x > w - width || y > h - height)
            throw InvalidArgsException("Crop must be inside the ${w}x$h screen in pixels")
        return this
    }
}
