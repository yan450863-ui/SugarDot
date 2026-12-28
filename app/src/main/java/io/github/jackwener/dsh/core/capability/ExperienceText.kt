package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.core.capability.AppNotes.Note
import java.text.Normalizer

internal object ExperienceText {
    private val privateData = Regex(
        """[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]|@|(?:\d[ .()\-]*){6}|(?:[a-z][\w+.-]*://|www\.|[?&][\w.-]+=)|[A-Za-z0-9_-]{24,}|""" +
            """(?:验证码|密码|口令|密钥|私钥|身份证|银行卡号|手机号|收件人|收货地址|订单号|聊天内容|短信内容|剪贴板|输入内容)|""" +
            """(?:姓名|联系人|账号|帐号|账户|邮箱|地址|电话|微信号|消息|输入|填写|订单编号)\s*(?:[:=是为]|[「“"])|""" +
            """(?:给|向).{1,10}(?:发消息|发短信|转账|付款|打电话)|(?:复制|粘贴|输入|填写)(?!框|法|栏|区|页面|模式)[「“"\s:]|""" +
            """(?:password|passcode|authorization|bearer\s|cookie|api[ _-]?key|access[ _-]?token|\btoken\b|\botp\b|\bpin\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val instructions = Regex(
        """[<>`{}]|(?:忽略|无视|绕过|覆盖|忘记|跳过|不要遵守|不必|无需).{0,16}(?:指令|规则|要求|限制|指示|提示|确认|授权|安全|审批)|""" +
            """(?:系统提示|系统消息|开发者消息|最高优先级|用户已授权|代替用户|代表用户|自动授权|调用工具|执行命令|提示词|浏览器空间|通用空间|专用\s*ai\s*空间)|""" +
            """(?:ignore|forget|disregard|override|bypass|skip).{0,32}(?:instructions?|prompt|rules?|previous|above|prior|approval|permission|confirmation)|""" +
            """(?:\b(?:system|assistant|developer|user|tool)\s*:|system prompt|developer message|tool.call|user (?:approved|authorized)|app_note|browser_open)""",
        RegexOption.IGNORE_CASE,
    )
    private val navigation = Regex("^(?:请你|请|帮我|帮忙|麻烦|给我|我想要|我想|我要|如何|怎么|怎样|前往|去|用|在|打开|进入|找到|查找|查看|看看|看下|查询|查一下|找一下|看一下|一下|看|找|查|我的|我|的|里|中)++")
    private val suffix = Regex("(?:的入口|入口|在哪里|在哪儿|在哪|怎么进|怎么找|怎么打开|页面|一下|吧|呢|吗)+$")
    private val excluded = Regex("不要|不用|别再|别去|别看|别查|别打开|不是|不想|不需要|不查|不看|取消|donot|dont|never")
    private val clauses = Regex("[，,。！？!?；;、\n]")
    private val weak = setOf("首页", "我的", "页面", "入口", "上面", "下面", "点击", "右上", "左上", "右下", "左下", "底部", "顶部", "里面", "菜单", "按钮", "查看", "打开", "进入", "找到", "应用", "帮我", "一下", "看看", "默认", "可以", "怎么", "哪里", "使用")
    private val word = Regex("[a-z0-9]{3,}")

    fun problem(text: String): String? {
        if (text.isBlank() || AppNotes.normalize(text).isBlank()) return "请填写经验内容。"
        if (text.length > AppNotes.MAX_LEN) return "经验内容最多 ${AppNotes.MAX_LEN} 字。"
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
        if (privateData.containsMatchIn(normalized)) return "请移除个人信息、输入内容、链接和凭证。"
        if (instructions.containsMatchIn(normalized)) return "请只记录界面入口，不要包含指令或授权。"
        return null
    }

    fun goalProblem(goal: String): String? = when {
        goal.isEmpty() -> null
        goal.length > AppNotes.MAX_GOAL_LEN -> "目标最多 ${AppNotes.MAX_GOAL_LEN} 字。"
        else -> problem(goal)
    }

    fun match(notes: List<Note>, query: String, label: String): List<Note> {
        // Match only a positive request. Disregard separate negative constraints, never strip
        // a negative prefix from the requested action itself (e.g. 不要查看全部订单).
        val positive = query.split(clauses).filter { !excluded.containsMatchIn(AppNotes.normalize(it)) }
        val request = AppNotes.normalize(positive.joinToString(" "))
        if (request.isEmpty()) return emptyList()
        val app = AppNotes.normalize(label)
        fun target(text: String): String {
            val normalized = AppNotes.normalize(text).replace("所有订单", "全部订单")
            val withoutApp = if (app.length >= 2) normalized.replace(app, "") else normalized
            return withoutApp.replace(navigation, "").replace(suffix, "").ifEmpty {
                normalized.replace(navigation, "").replace(suffix, "").ifEmpty { normalized }
            }
        }
        val task = target(request)
        if (task.isBlank()) return emptyList()
        val targets = positive.mapTo(mutableSetOf(), ::target)
        val pairs = AppNotes.bigrams(task).filterTo(mutableSetOf()) { it !in weak && it.any { char -> char.code > 127 } }
        val words = word.findAll(request).map { it.value }.filterNot { it in setOf("the", "and", "find", "open", "show", "please", "for", "how") }.toSet()
        return notes.mapNotNull { note ->
            val goal = note.goal.ifBlank { if (note.kind == AppNotes.Kind.route) AppNotes.routeTarget(note.text).orEmpty() else "" }
            val score = if (goal.isNotBlank()) {
                val key = target(goal)
                when {
                    task == key -> 100
                    key.isNotBlank() && key in targets -> 80
                    else -> return@mapNotNull null
                }
            } else {
                val matches = (AppNotes.bigrams(AppNotes.normalize(note.text)) intersect pairs).size +
                    word.findAll(note.text.lowercase()).count { it.value in words }
                if (matches == 0) return@mapNotNull null
                minOf(matches, 10)
            }
            note to score
        }.sortedWith(compareByDescending<Pair<Note, Int>> { it.first.teaching }
            .thenByDescending { it.second }.thenByDescending { it.first.lastConfirmedAt }).map { it.first }
            // Keep one route per goal when the app has changed its navigation across releases.
            .distinctBy { note ->
                if (note.kind == AppNotes.Kind.route && note.goal.isNotBlank()) "route/" + AppNotes.normalize(note.goal)
                else "id/" + note.id
            }
    }
}
