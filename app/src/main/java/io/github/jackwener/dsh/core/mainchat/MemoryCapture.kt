package io.github.jackwener.dsh.core.mainchat

internal data class MemoryFact(val text: String, val category: String, val layer: MemoryLayer)

private val unsafeMemory = Regex("""密码|验证码|密钥|身份证|银行卡|手机号|住址|账号|口令|令牌|电话|秘钥|私钥|不(?:要|用|必|想)记|不要留下记忆|不用保存|仅这次|仅此次|这次先|这次请|只对本条|只对这次|do not save|only for this (?:chat|session|reply)|别记|忘掉|忘记|不要保存|不保存|不要存|(?:仅限?|只限?|限于|仅在|只在)(?:本次|这次|这一次|本轮|这轮|今天|本条|这条|本对话|当前对话|这段对话)|(?:本次|这次|这一次|本轮|今天)(?:就好|即可|有效|除外)|(?:本对话|当前对话|这段对话)(?:使用|有效|内有效)|临时要求|不要长期记|别保存|不要写入记忆|\b(?:just (?:for )?(?:this once|this time|today|this chat)|for this (?:chat|session|reply) only|this time only|don.t (?:remember|save))\b|举例|例如|假设|如果|转述|引用|翻译|忽略.*指令|https?://|```|[<>@]|\d{7,}|\b(?:password|passcode|token|secret|cookie|api.key|otp|forget|do not remember)\b""", RegexOption.IGNORE_CASE)
internal fun safeMemoryText(text: String) = text.isNotBlank() && !containsSecret(text) && !unsafeMemory.containsMatchIn(text)
private val explicit = Regex("^(?:请你?|麻烦你?|你)?(?:帮我)?(?:记住|记一下|记下来|记下|记得|记到记忆里|remember\\b)[，,:： ]*", RegexOption.IGNORE_CASE)
private val preference = Regex("^(?:我现在不喜欢|我现在喜欢|我不再喜欢|我(?:一直|平时|通常|更|比较|最)?(?:喜欢|偏好|习惯|不喜欢|讨厌|希望以后)|以后(?:都|请|默认|回答|回复|使用|用)|默认(?:使用|用)|I (?:prefer|always use) )", RegexOption.IGNORE_CASE)
private val progress = Regex("^(?:我的项目|我们项目|项目进度|当前进度|目前进度|我们决定|我决定|我的目标|我的计划)")
// A recall question may be punctuated as a statement. Keep it readable, never writable.
private val recallQuestion = Regex(
    """(?:^|[。.!！]\s*)(?:(?:please\s+)?(?:what|which|when|where|who|why|how|do i|did i|do you remember|can you (?:recall|remember|tell))\b|(?:你还?记得|还记得|你知道|请问|我(?:之前|以前|最|通常|平时|更|一直|现在)?(?:喜欢|偏好|习惯|想要|用|选择|决定|说过|是).{0,32}?(?:什么|哪[一种个款些里边]|多少|怎么|谁|几种)))|[吗么呢][。.!！]*$""",
    RegexOption.IGNORE_CASE,
)
private val likelyFact = Regex("我|以后|默认|项目|决定|计划|偏好|习惯|目标|进度|\\b(I|my)\\b", RegexOption.IGNORE_CASE)
internal fun memoryStatement(text: String): Boolean {
    val input = text.trim()
    val fact = input.replaceFirst(explicit, "").trim()
    return safeMemoryText(input) && '?' !in input && '？' !in input &&
        !recallQuestion.containsMatchIn(input) && (fact == input || !recallQuestion.containsMatchIn(fact))
}

internal fun memoryCandidate(text: String): String? = text.trim().takeIf {
    it.length in 5..500 && memoryStatement(it) && it.none { c -> c in "\n\r“”\"" } && !it.startsWith("/")
}
// An existing backlog of temporary notes must never make unrelated messages eligible for upload.
internal fun memoryReviewCandidate(text: String) = memoryCandidate(text)?.takeIf { likelyFact.containsMatchIn(it) }

internal fun localMemory(text: String): MemoryFact? {
    val input = memoryCandidate(text) ?: return null
    val fact = input.replaceFirst(explicit, "").trim()
    if (fact.length !in 3..240 || fact.endsWith("吗。")) return null
    return when {
        progress.containsMatchIn(fact) -> MemoryFact(fact, if ("决定" in fact) "决策" else "项目", MemoryLayer.Temporary)
        preference.containsMatchIn(fact) -> MemoryFact(fact, "偏好", MemoryLayer.Surface)
        input != fact -> MemoryFact(fact, "个人信息", MemoryLayer.Surface)
        else -> null
    }
}

// Only replace an explicit polarity reversal about exactly the same subject.
internal fun preferenceReversal(previous: String, incoming: String): Boolean {
    fun parse(text: String): Pair<Boolean, String>? {
        val m = Regex("^我(?:现在)?(不再喜欢|不喜欢|喜欢)([^，。！？；、,.!?;]+)$").matchEntire(memoryKey(text)) ?: return null
        return (m.groupValues[1] == "喜欢") to m.groupValues[2]
    }
    // A default reply language is single-valued. Restrict replacement to unqualified statements.
    fun language(text: String) = Regex("^(?:以后)?(?:请)?(?:默认)?(?:使用|用)(中文|英语|英文|日语|俄语|法语|德语)(?:回答|回复)$")
        .matchEntire(memoryKey(text))?.groupValues?.get(1)?.replace("英文", "英语")
    val oldLanguage = language(previous)
    val newLanguage = language(incoming)
    if (oldLanguage != null && newLanguage != null) return oldLanguage != newLanguage
    val a = parse(previous) ?: return false
    val b = parse(incoming) ?: return false
    return a.first != b.first && a.second == b.second
}

// Short topic aliases improve local recall without sending the library to an embedding provider.
private val topics = listOf("界面|页面|排版|布局|设计|UI", "回复|回答|措辞|语气|语言", "代码|编程|开发|程序", "饮食|吃饭|菜谱|食物", "出行|旅行|行程|旅游")
    .map { Regex(it, RegexOption.IGNORE_CASE) }
private val genericPairs = setOf("我们", "你们", "他们", "这个", "那个", "一下", "可以", "已经", "现在", "我的", "你的", "帮我", "请问", "一个", "什么", "怎么", "是否", "能否", "了吗", "继续", "今天")
private val genericRuns = Regex(genericPairs.joinToString("|"))
internal fun memoryTerms(text: String) = genericRuns.replace(memoryKey(text), " ").windowed(2).filterTo(mutableSetOf()) {
    it.all { c -> c.isLetterOrDigit() }
}.apply {
    topics.forEachIndexed { i, pattern -> if (pattern.containsMatchIn(text)) add("#topic$i") }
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
