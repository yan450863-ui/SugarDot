package io.github.jackwener.dsh.core.privacy

import android.app.Notification
import androidx.core.app.NotificationCompat
import java.text.Normalizer

internal const val HIDDEN_VERIFICATION_NOTIFICATION = "[Verification notification hidden]"

private val codeNotice = Regex(
    "验证码|驗證碼|校验码|校驗碼|动态口令|動態口令|动态密码|动[态態]码|一次性(?:密码|密碼|口令|代码)|登录代码|登入代碼|" +
        "\\b(?:otp|2fa|mfa|one[ -]time (?:code|passcode|password)|(?:verification|security|authentication|login|sign[ -]in|confirmation|access) code|passcode)\\b|" +
        "код (?:подтверждения|проверки|входа)|одноразовый (?:код|пароль)", RegexOption.IGNORE_CASE,
)
private val genericCode = Regex("\\b(?:your code is|use code)\\s*[:：]?\\s*[a-z0-9-]{4,12}\\b", RegexOption.IGNORE_CASE)

internal fun isVerificationNotification(parts: Sequence<CharSequence>): Boolean = parts.any { value ->
    val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).replace(Regex("\\p{Cf}"), "")
    codeNotice.containsMatchIn(normalized) || genericCode.containsMatchIn(normalized)
}

internal fun Notification.hidesVerificationCode(): Boolean {
    val fields = listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TITLE_BIG, Notification.EXTRA_CONVERSATION_TITLE,
        Notification.EXTRA_BIG_TEXT, Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT, Notification.EXTRA_SUMMARY_TEXT, Notification.EXTRA_INFO_TEXT)
    return isVerificationNotification(sequence {
        for (field in fields) extras.getCharSequence(field)?.let { yield(it) }
        extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { yield(it) }
        tickerText?.let { yield(it) }
        actions.orEmpty().forEach { it.title?.let { title -> yield(title) } }
        val messages = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(this@hidesVerificationCode) }.getOrNull()
        for (message in messages?.messages.orEmpty() + messages?.historicMessages.orEmpty()) {
            message.text?.let { yield(it) }
            message.person?.name?.let { yield(it) }
        }
    })
}
