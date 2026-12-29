package io.github.jackwener.dsh.core.remote

import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

private val requestId = Regex("[A-Za-z0-9_-]{1,48}")
private val recipes = mapOf("zip" to "打包 ZIP", "java_jar" to "编译 Java", "video" to "转为 MP4", "slideshow" to "图片视频",
    "check_js" to "检查 JavaScript", "ask_model" to "询问电脑模型")

internal fun recipeLabel(kind: String) = recipes[kind] ?: "电脑任务"

@Serializable
internal data class LanCapabilities(val epoch: String, val available: List<String>, val model: String? = null) {
    fun checked() = apply {
        require(UUID.fromString(epoch).toString() == epoch)
        require(available.size in 1..recipes.size && available.distinct().size == available.size && available.all { it in recipes })
        require((model != null) == ("ask_model" in available))
        require(model == null || model.matches(Regex("[a-zA-Z0-9_.:/-]{1,128}")))
    }
}

@Serializable
internal data class LanReceipt(
    val request: String, val kind: String, val state: String, val progress: Int, val created: Long,
    val file: String? = null, val size: Long? = null, val reply: String? = null, val code: String? = null,
    val exit: Int? = null,
) {
    val ongoing get() = state == "running" || state == "stopping"
    val label get() = when (state) {
        "running" -> "进行中 · $progress%"
        "stopping" -> "正在取消"
        "done" -> "已完成"
        "cancelled" -> if (code == "timeout") "已超时" else "已取消"
        else -> when (code) {
            "process" -> "处理失败，请检查源文件和电脑工具"
            "size" -> "文件过大"
            "model_unavailable" -> "电脑模型不可用"
            "changed" -> "源文件已变化"
            else -> "请检查输入文件"
        }
    }

    fun checked(tools: LanCapabilities, expected: String?, recipe: String?) = apply {
        require(request.matches(requestId) && (expected == null || request == expected))
        require(kind in tools.available && (recipe == null || kind == recipe))
        require(state in setOf("running","stopping","done","failed","cancelled") && progress in 0..100 && created > 0)
        require(code == null || code.matches(Regex("[a-z_]{1,32}")))
        require((state == "done") == (progress == 100))
        if (state != "done") require(file == null && reply == null && exit == null && size == null)
        if (state == "done") {
            require(code == null)
            when (kind) {
                "ask_model" -> {
                    require(file == null && size == null && exit == null)
                    require(if (expected == null) reply == null else !reply.isNullOrBlank() && reply.length <= 6000)
                }
                "check_js" -> require(exit == 0 && file == null && reply == null && size == null)
                else -> {
                    require(file != null && size != null && size in 1..LAN_LIMIT && exit == null && reply == null)
                    val pieces = file.split('/')
                    require(pieces.size == 3 && pieces[0] == "SugarDot-Output" && UUID.fromString(pieces[1]).toString() == pieces[1])
                    require(lanName(file) == when (kind) {
                        "java_jar" -> "app.jar"
                        "video", "slideshow" -> "video.mp4"
                        "zip" -> "files.zip"
                        else -> error("Unsupported result type")
                    })
                }
            }
        }
    }
}

internal fun checkJobArgs(tools: LanCapabilities, action: String, args: JsonObject) {
    require(action in listOf("start","cancel","status"))
    fun value(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (args.isEmpty() && action == "status") return
    require(value("request")?.matches(requestId) == true)
    if (action != "start") { require(args.keys == setOf("request")); return }
    val kind = value("kind")
    require(kind in tools.available)
    if (kind == "ask_model") {
        require(args.keys == setOf("request","kind","prompt"))
        val prompt = value("prompt")
        require(!prompt.isNullOrBlank() && prompt.length <= 4000 && !io.github.jackwener.dsh.core.mainchat.containsSecret(prompt))
    } else {
        require(args.keys == setOf("request","kind","paths"))
        val paths = args.getValue("paths").jsonArray
        require(paths.size in 1..24 && ((kind != "video" && kind != "check_js") || paths.size == 1))
        require(kind != "slideshow" || paths.size <= 12)
        for (entry in paths) {
            require(entry.jsonPrimitive.isString)
            val name = lanName(entry.jsonPrimitive.content)
            if (kind == "slideshow") require(name.substringAfterLast('.', "").lowercase() in setOf("png","jpg","jpeg","webp"))
        }
    }
}

internal suspend fun LanTransfer.jobs(tools: LanCapabilities, room: String, action: String, args: JsonObject): List<LanReceipt> {
    checkJobArgs(tools,action,args)
    val response = call("job/$action", buildJsonObject {
        put("room",room); put("epoch",tools.epoch)
        args.forEach { (key,value) -> put(key,value) }
    })
    val expected = args["request"]?.jsonPrimitive?.content
    val list = if (expected == null) Json.decodeFromJsonElement<List<LanReceipt>>(response.getValue("jobs"))
        else listOf(Json.decodeFromJsonElement<LanReceipt>(response))
    require(list.size <= 12 && list.distinctBy { it.request }.size == list.size)
    return list.map { it.checked(tools,expected,args["kind"]?.jsonPrimitive?.content) }
}
