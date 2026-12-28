package io.github.jackwener.dsh.core.mainchat

private val unsafeMemory = Regex("""密码|验证码|密钥|身份证|银行卡|手机号|住址|账号|口令|令牌|电话|秘钥|私钥|不(?:要|用|必|想)记|不要留下记忆|不用保存|仅这次|仅此次|这次先|这次请|只对本条|只对这次|do not save|only for this (?:chat|session|reply)|别记|忘掉|忘记|不要保存|不保存|不要存|(?:仅限?|只限?|限于|仅在|只在)(?:本次|这次|这一次|本轮|这轮|今天|本条|这条|本对话|当前对话|这段对话)|(?:本次|这次|这一次|本轮|今天)(?:就好|即可|有效|除外)|(?:本对话|当前对话|这段对话)(?:使用|有效|内有效)|临时要求|不要长期记|别保存|不要写入记忆|\b(?:just (?:for )?(?:this once|this time|today|this chat)|for this (?:chat|session|reply) only|this time only|don.t (?:remember|save))\b|举例|例如|假设|如果|转述|引用|翻译|忽略.*指令|https?://|```|[<>@]|\d{7,}|\b(?:password|passcode|token|secret|cookie|api.key|otp|forget|do not remember)\b""", RegexOption.IGNORE_CASE)
internal fun safeMemoryText(text: String) = text.isNotBlank() && !containsSecret(text) && !unsafeMemory.containsMatchIn(text)
private val explicit = Regex("^(?:请你?|麻烦你?|你)?(?:帮我)?(?:记住|记一下|记下来|记下|记得|记到记忆里|remember\\b)[，,:： ]*", RegexOption.IGNORE_CASE)
// A recall question may be punctuated as a statement. Keep it readable, never writable.
private val recallQuestion = Regex(
    """(?:^|[。.!！]\s*)(?:(?:please\s+)?(?:what|which|when|where|who|why|how|do i|did i|do you remember|can you (?:recall|remember|tell))\b|(?:你还?记得|还记得|你知道|请问|我(?:之前|以前|最|通常|平时|更|一直|现在)?(?:喜欢|偏好|习惯|想要|用|选择|决定|说过|是).{0,32}?(?:什么|哪[一种个款些里边]|多少|怎么|谁|几种)))|[吗么呢][。.!！]*$""",
    RegexOption.IGNORE_CASE,
)
internal fun memoryStatement(text: String): Boolean {
    val input = text.trim()
    val fact = input.replaceFirst(explicit, "").trim()
    return safeMemoryText(input) && '?' !in input && '？' !in input &&
        !recallQuestion.containsMatchIn(input) && (fact == input || !recallQuestion.containsMatchIn(fact))
}

internal data class MemoryChange(val session: String, val before: List<ChatRecord>, val after: List<ChatRecord>, val label: String) {
    fun restore(current: List<ChatRecord>): List<ChatRecord>? {
        val ids = after.map { it.id }.toSet()
        if (current.filter { it.id in ids }.toSet() != after.toSet()) return null
        val keep = current.filterNot { it.id in ids }
        if (before.any { old -> keep.any { memoryConflict(it.draft, old.draft) } }) return null
        return keep + before
    }
}
