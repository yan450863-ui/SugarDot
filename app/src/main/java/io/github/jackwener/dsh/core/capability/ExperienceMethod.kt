package io.github.jackwener.dsh.core.capability

import kotlinx.serialization.json.*
import kotlin.math.abs
import kotlin.math.roundToInt

/** Reference data only. No code here dispatches a tool, interpolates a command or grants a route. */
internal object ExperienceMethod {
    private val directions = setOf("up", "down", "left", "right")
    private val verbs = setOf("command", "tool", "tap", "swipe", "scroll", "check")
    val shells = setOf("bash", "linux_exec", "termux_run", "adb_shell")
    private val commandHead = Regex("""^\s*([a-zA-Z0-9_.+-]+)(?=\s|$)(?:[ \t]+([a-zA-Z][a-zA-Z0-9_-]*)(?=\s|$))?""")

    // Match a program and, when present, a literal subcommand. Never evaluate arguments.
    fun matchesCommand(steps: JsonArray, via: String, program: String, subcommand: String): Boolean = steps.any { step ->
        val obj = step as? JsonObject ?: return@any false
        val command = when {
            obj.str("tool") == via -> (obj["args"] as? JsonObject)?.str("command")
            (obj.str("via") ?: "bash") == via -> obj.str("command")
            else -> null
        }
        val head = commandHead.find(command ?: return@any false) ?: return@any false
        head.groupValues[1] == program && (subcommand.isEmpty() || head.groupValues[2] == subcommand)
    }

    private val toolName = Regex("[a-zA-Z][a-zA-Z0-9_.-]*")
    private val slot = Regex("""\$[A-Za-z_][A-Za-z0-9_]*""")
    private val sensitiveKey = Regex("(?i)authorization|cookie|password|passwd|passcode|secret|token|api[_-]?key|credential|signature|sessionid|account|phone|address|recipient")
    private val liveKey = Regex("(?i)^(node|elementId|snapshotId|frameId|routeId|downloadId|windowId|displayId|x[12]?|y[12]?|value|text|android[.]intent[.]extra[.]TEXT|path|cwd|url|uri)$")
    private val rawData = Regex("""(?i)(?:^|[\s"'/])(?:/?sdcard/|storage/emulated/|data/(?:user|data)/|users/|home/)|(?:--?(?:pass(?:word)?|secret|api[-_]?key|auth|credential)\b)|(?:\b(?:sk|ghp|gho|ghs|github_pat)[_-][a-z0-9_-]+)""")

    private const val checkExample = "{\"check\":\"核对收件人\$recipient和正文\$text\"}"
    // Allow only a complete placeholder check. Never remove sensitive labels from free text.
    private val messageCheck = Regex("""(?:核对|确认|检查) *收件人 *[:：]? *[$]recipient *(?:和|与|、|，|,) *(?:正文|消息内容|消息|文本) *[:：]? *[$]text(?:一致|正确|无误)?。?""")

    private val bodyCheck = Regex("""(?:核对|确认|检查)? *正文 *[:：]? *[$]text(?:一致|正确|无误)?。?""")

    fun schema() = buildJsonObject {
        put("type", "array")
        put("description", "Ordered reference steps. One per object: command + via, tool + args, tap label, swipe (finger) or scroll (content) up/down/left/right + area, or check. Use \$variables for live values. Never save private data. Check example: $checkExample. E.g. [{\"command\":\"git status --short\",\"via\":\"bash\"}] or [{\"tap\":\"我的\"},{\"swipe\":\"left\",\"area\":\"顶部标签栏\",\"distancePct\":50,\"durationMs\":300},{\"tool\":\"screen_find\",\"args\":{\"query\":\"收藏\"}},{\"check\":\"收藏可见\"}].")
        putJsonObject("items") {
            put("type", "object")
            putJsonObject("properties") {
                (verbs + listOf("via", "area")).forEach { key ->
                    putJsonObject(key) { put("type", "string") }
                }
                putJsonObject("args") { put("type", "object") }
                for (key in listOf("durationMs", "distancePct")) putJsonObject(key) { put("type", "integer") }
            }
            put("additionalProperties", false)
        }
    }

    private fun validValue(value: JsonElement, depth: Int = 0, screenType: Boolean = false): Boolean {
        if (depth > 8) return false
        return when (value) {
            is JsonArray -> value.all { validValue(it, depth + 1) }
            is JsonObject -> value.all { (k, v) ->
                toolName.matches(k) && !sensitiveKey.containsMatchIn(k) &&
                    (!liveKey.matches(k) || screenType && k == "node" && v == JsonPrimitive("input") ||
                        v is JsonPrimitive && v.isString && slot.matches(v.content)) &&
                    validValue(v, depth + 1)
            }
            is JsonPrimitive -> value !is JsonNull && (if (value.isString) validText(value.content)
                else value.booleanOrNull != null || value.doubleOrNull?.isFinite() == true && value.content.length < 6)
        }
    }

    private fun validText(s: String): Boolean = !rawData.containsMatchIn(s) && ExperienceText.problem(s) == null

    fun problem(steps: JsonArray): String? {
        if (steps.isEmpty()) return "请提供实际步骤。"
        for ((index, step) in steps.withIndex()) {
            val at = "第${index + 1} 步"
            val obj = step as? JsonObject ?: return "$at 需要一个对象，如 {\"tap\":\"我的\"}。"
            val verb = obj.keys.singleOrNull { it in verbs } ?: return "$at 只写一种操作：command、tool、tap、swipe、scroll 或 check。"
            if (verb == "check") {
                val check = obj[verb] as? JsonPrimitive
                if (obj.size != 1 || check?.isString != true || check.content.isBlank())
                    return "$at 的 check 只接受一个非空字符串，如 $checkExample。"
                val value = check.content
                if (messageCheck.matches(value.trim(' '))) continue
                val reason = ExperienceText.problem(value) ?: when {
                    rawData.containsMatchIn(value) -> "勿保存路径或凭证。"
                    "正文" in value && !bodyCheck.matches(value.trim(' ')) -> "正文请用 \$text。"
                    else -> null
                }
                if (reason != null) return "$at 的 check：$reason 如 $checkExample。"
                continue
            }
            val target = obj.str(verb) ?: return "缺少操作。"
            if (obj.any { (k, v) -> k !in setOf("args", "durationMs", "distancePct") &&
                    (v !is JsonPrimitive || !v.isString || v.content.isBlank()) }) return "请核对步骤字段。"
            val valid = when (verb) {
                "command" -> obj.keys.all { it == verb || it == "via" } && validText(target) &&
                    (obj.str("via") ?: "bash") in shells
                "tool" -> obj.keys.all { it == verb || it == "args" } && toolName.matches(target) &&
                    target !in setOf("app_note", "app_guide", "screen_swipe") &&
                    (obj["args"]?.let { it is JsonObject && validValue(it, screenType = target == "screen_type") } ?: true)
                "tap" -> obj.size == 1 && validText(target)
                else -> {
                    fun inRange(key: String, range: IntRange): Boolean = key !in obj ||
                        (obj[key] as? JsonPrimitive)?.let { !it.isString && it.intOrNull?.let(range::contains) == true } == true
                    val allowed = if (verb == "swipe") setOf(verb, "area", "durationMs", "distancePct") else setOf(verb, "area")
                    obj.keys.all { it in allowed } && target in directions && obj.str("area")?.let(::validText) != false &&
                        inRange("distancePct", 1..100) && inRange("durationMs", 50..5000)
                }
            }
            if (!valid) return when {
                target == "screen_type" -> "$at 的输入示例：{\"tool\":\"screen_type\",\"args\":{\"node\":\"input\",\"text\":\"\$query\"}}。唯一输入栏可省略 node。"
                target == "screen_swipe" || verb == "swipe" -> "$at 用相对滑动，如 {\"swipe\":\"up\",\"distancePct\":50,\"durationMs\":300}。"
                else -> "$at 请核对 $verb 格式。动态参数用 \$变量，勿保存隐私数据。"
            }
        }
        return null
    }

    fun isToolMethod(steps: JsonArray?): Boolean = !steps.isNullOrEmpty() &&
        steps.all { step -> step is JsonObject && ("command" in step || "check" in step ||
            step.str("tool")?.let { !it.startsWith("screen_") && !it.startsWith("app_") } == true) } &&
        steps.any { step -> step is JsonObject && ("command" in step || "tool" in step) }

    fun index(steps: JsonArray): String = steps.joinToString(" ") { step ->
        val obj = step as? JsonObject ?: return@joinToString ""
        val action = obj.keys.firstOrNull { it in verbs } ?: return@joinToString ""
        val title = when (action) {
            "command" -> "命令 " + (obj.str("via") ?: "bash")
            "tool" -> "工具"
            "swipe" -> "滑动 screen_swipe"
            "scroll" -> "滚动 screen_scroll"
            "tap" -> "点击 screen_tap"
            else -> "核对"
        }
        "$title $obj"
    }

    /** Represent a real finger stroke relative to the current display. Never learn absolute coordinates. */
    fun fingerStroke(x1: Int, y1: Int, x2: Int, y2: Int, width: Int, height: Int, ms: Int): JsonObject? {
        if (x1 !in 0 until width || x2 !in 0 until width || y1 !in 0 until height || y2 !in 0 until height) return null
        val dx = x2 - x1
        val dy = y2 - y1
        val vertical = abs(dy) > abs(dx)
        val length = if (vertical) abs(dy) else abs(dx)
        if (length < 3 * minOf(abs(dx), abs(dy))) return null
        val fraction = (100.0 * length / (if (vertical) height else width)).roundToInt()
        if (fraction < 5) return null
        val axis = if (vertical) listOf("left", "center", "right") else listOf("top", "center", "bottom")
        val area = axis[if (vertical) x1 * 3 / width else y1 * 3 / height]
        return buildJsonObject {
            put("swipe", if (vertical) (if (dy < 0) "up" else "down") else if (dx < 0) "left" else "right")
            put("area", area)
            put("distancePct", fraction)
            put("durationMs", ms.coerceIn(50, 5000))
        }
    }
}
