package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.capability.ActionOutcome
import io.github.jackwener.dsh.core.capability.Content
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.model.PermissionPreset
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal data class PeerResult(val state: String, val text: String)

@Serializable
internal data class PeerCall(val pending: Boolean, val request: String, val claim: String, val action: String,
    @SerialName("package") val app: String? = null, val direction: String? = null) {
    val write get() = action == "app_launch" || action == "screen_scroll"
    val label get() = when(action) {
        "app_launch" -> "在辅助屏打开 $app"
        "screen_scroll" -> "在辅助屏滚动 $app · " + when (direction) {
            "up" -> "向上"; "left" -> "向左"; "right" -> "向右"; else -> "向下"
        }
        "app_info" -> "查询应用版本 · $app"
        else -> "查询电量和存储空间"
    }

    fun checked() = apply {
        require(pending && UUID.fromString(claim).toString() == claim && request.matches(Regex("[A-Za-z0-9_-]{1,32}")))
        require(action in listOf("device_status","app_info","app_launch","screen_scroll"))
        if (action == "device_status") require(app == null)
        else require(app != null && app.length <= 150 && app.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")))
        if (action == "screen_scroll") require(direction in listOf("down","left","right","up"))
        else require(direction == null)
    }

    fun permitted(preset: PermissionPreset, confirmed: Boolean) =
        !write || preset == PermissionPreset.Full || (preset == PermissionPreset.Ask && confirmed)

    fun response(result: PeerResult? = null) = buildJsonObject {
        put("request",request); put("claim",claim)
        if (result != null) { put("state",result.state); put("text",result.text) }
    }

    fun invocation(id: String) = buildJsonObject {
        checked()
        put("tool",action);put("sessionId",id);put("callId","peer-$claim");put("timeoutMs",15000)
        putJsonObject("args") {
            if (write) put("screen","agent")
            if (action == "screen_scroll") put("direction",direction)
            else app?.let { put("package",it) }
        }
    }

    // Only project the small structured result. Never forward screen text, account, SSID or raw errors.
    fun summary(result: ToolResult, visible: String?): PeerResult {
        if (!result.ok) {
            val code = result.errorCode?.takeIf { it.matches(Regex("[a-z_]{1,48}")) } ?: "not_available"
            return PeerResult(if (code in listOf("timeout","result_unknown")) "unknown" else "failed",code)
        }
        val text = (result.content.firstOrNull() as? Content.Text)?.text.orEmpty()
        val output = when (action) {
            "device_status" -> text.lines().filter {
                it.matches(Regex("""battery: \d{1,3}%(, charging)?|storage: [0-9.,]+GB free of [0-9.,]+GB"""))
            }.joinToString("\n")
            "app_info" -> text.lineSequence().firstOrNull()?.substringAfter("($app) ","")
                ?.takeIf { it.matches(Regex("[a-zA-Z0-9._+-]{1,64}")) }?.let { "$app $it" }.orEmpty()
            "app_launch" -> if (app == visible) "opened $app on agent display" else ""
            "screen_scroll" -> if (app == visible && result.outcome == ActionOutcome.Effective) "scrolled $direction" else ""
            else -> ""
        }
        return if (output.isNotBlank()) PeerResult("done",output) else PeerResult("unknown","effect_not_verified")
    }
}
