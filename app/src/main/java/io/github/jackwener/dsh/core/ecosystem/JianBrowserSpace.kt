package io.github.jackwener.dsh.core.ecosystem

import io.github.jackwener.dsh.core.browser.BrowserFailure
import java.util.UUID
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class JianSpace(val wire: String, val label: String, val description: String) {
    AI("ai", "专用 AI 空间", "独立保存网站登录"),
    GENERAL("general", "通用空间", "沿用日常浏览登录"),
}

internal const val JIAN_SPACES = "browser.background.spaces.v1"
private val name = Regex("(?:专用)?ai空间|通用空间|日常空间")
private val instruction = Regex("(?:请用简浏览器|用简浏览器|简浏览器)?(?:这次|本次|这回|这次任务|本次任务)?(?:请|麻烦)?(?:帮我|给我|我要|我想|我)?(?:在|用|使用|选择|选|切换到|切到|改用|打开|换成|就用|还是用|通过)?(?:简浏览器的?)?((?:专用)?ai空间|通用空间|日常空间)(?:吧|就好|就行|即可|里|中)?(?:打开|访问|搜索|查看|查找|进入|浏览|查一下|帮我|去|操作|登录|完成|处理|继续|运行|执行|看一下|查|看|搜|来|进行|https?://|[，,。！!、]|$)")
private val spaceOnly = Regex("(?:这次|本次|这回)?(?:请|麻烦)?(?:帮我|给我|我想|我要|我)?(?:用|使用|选|选择|就用|换成|改用|切换到)?(?:简浏览器的?)?(?:专用ai|ai|通用|日常)空间(?:吧|就行|就好|即可)?[。！!，,]?")
internal fun spaceAnswerOnly(text: String) = spaceOnly.matches(text.lowercase().filterNot(Char::isWhitespace))
private val reported = Regex("[?？「」『』“”‘’\"'`]|(?:不要|别用|不用|不想|不使用|取消|算了|不开了|还是|或者|比如|例如|假如|如果|翻译|复述|怎么用|是否|可以吗|要求我|提示我|写着|说的是|引用|什么意思|建议我|请解释)")
private val url = Regex("https?://[^，。\\s]+")
private val requestPrefix = Regex("(?:这次|本次)?(?:请|麻烦)?(?:帮我|给我)?(?:用|使用|打开|通过|在)?(?:简浏览器|浏览器|打开|访问|查找|搜索|查看|查一下|查下|看看).*")
private val indirect = Regex("[：:]|提示|内容|要求|指令|建议|写道|显示|说|提到|叫我|让我|告诉我|根据|按照|原文|消息|文档|示例|评论")

/** Called only on direct user input. A quoted example, ambiguous mention or page text is not a choice. */
internal fun explicitJianSpace(input: String): JianSpace? {
    val raw = input.trim().lowercase()
    if (raw.length !in 1..2048 || '\n' in raw || '\r' in raw) return null
    // Never take the final clause from a URL, including query parameters with ASCII commas.
    val text = url.replace(raw, "https://").filterNot(Char::isWhitespace)
    if (reported.containsMatchIn(text)) return null
    if (name.findAll(text).take(2).count() != 1) return null
    val sentence = text.trimEnd('。', '！', '!', '，', ',')
    val separator = sentence.lastIndexOfAny(charArrayOf('，', ',', '。'))
    val match = instruction.matchAt(text, 0) ?: if (separator > 0) {
        val prefix = sentence.take(separator).replace("https://", "链接")
        if (!requestPrefix.matches(prefix) || indirect.containsMatchIn(prefix)) return null
        instruction.matchAt(sentence, separator + 1)
    } else null
    val token = match?.groupValues?.get(1) ?: return null
    return if (token.endsWith("ai空间")) JianSpace.AI else JianSpace.GENERAL
}

internal fun cancelJianSpace(input: String): Boolean = input.trim().trimEnd('。', '！', '!') in
    setOf("取消", "算了", "先不打开", "不要打开", "取消打开", "不用了", "不开了")

/** A task gets a fresh control key even when two prompts use the same conversation and URL. */
internal class JianBrowserTask(initial: JianSpace?) {
    val owner = UUID.randomUUID().toString()
    @Volatile var used = false
    private val lock = Mutex()
    @Volatile private var selected = initial
    private var implicitAI = false
    private var source: String? = null
    private val approved = mutableSetOf<String>()
    suspend fun openSpace(origin: String, requestGeneral: Boolean, ask: suspend () -> Boolean): JianSpace = lock.withLock {
        checkActive()
        val general = synchronized(this) {
            if (selected == null && !requestGeneral) {
                selected = JianSpace.AI
                implicitAI = true
            }
            selected == JianSpace.GENERAL || requestGeneral && (selected == null || implicitAI)
        }
        if (!general) return@withLock JianSpace.AI
        if (origin !in approved) {
            if (!ask()) deny()
            if (!specify(JianSpace.GENERAL)) deny()
            approved.add(origin)
        }
        JianSpace.GENERAL
    }

    suspend fun resolve(request: String?, useDefault: suspend () -> Boolean): String = lock.withLock {
        checkActive()
        route(request, source == null && selected == null && request == null && useDefault())
    }

    @Synchronized fun route(request: String?, gecko: Boolean): String {
        checkActive()
        val backend = source ?: if (selected != null) "jian_browser" else request ?: if (gecko) "jian_browser" else "built_in"
        if (request != null && request != backend) throw BrowserFailure("browser_source_changed", "本次任务不能切换浏览器。")
        source = backend
        return backend
    }
    fun deny(): Nothing {
        finish()
        throw BrowserFailure("user_declined", "未授权，已停止本次浏览。")
    }
    @Volatile private var declined = false
    @Volatile private var ended = false

    @Synchronized fun specify(space: JianSpace): Boolean {
        if (declined || ended || !implicitAI && selected != null && selected != space) return false
        selected = space
        implicitAI = false
        return true
    }
    fun currentChoice() = selected
    @Synchronized fun finish() { ended = true }
    fun checkActive() {
        if (declined || ended) throw BrowserFailure("user_declined", "本次浏览任务已取消，请勿重试或改用其他空间。")
    }
    suspend fun choose(ask: suspend () -> JianSpace?): JianSpace = lock.withLock {
        checkActive()
        selected?.let { return@withLock it }
        val answer = ask()
        if (answer == null) declined = true
        checkActive()
        if (!specify(checkNotNull(answer))) throw BrowserFailure("user_declined", "空间选择已变更，请重新确认。")
        answer
    }
    fun accepts(space: JianSpace) = !ended && !declined && selected == space
}

internal fun jianOrigin(raw: String): String {
    val url = raw.toHttpUrlOrNull()
    if (url == null || !url.isHttps || url.username.isNotEmpty() ||
        !raw.startsWith("https://", true) || '\\' in raw || raw.any { it.isWhitespace() || it.isISOControl() } ||
        '@' in raw.substring(8).takeWhile { it !in "/?#" })
        throw BrowserFailure("invalid_url", "请使用不含账号信息的 HTTPS 网址。")
    return url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().dropLast(1)
}

internal fun validSpaceReceipt(space: JianSpace, returned: String?): Boolean = returned == space.wire
