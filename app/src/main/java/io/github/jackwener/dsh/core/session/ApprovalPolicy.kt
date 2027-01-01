package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.PUBLIC_FEEDBACK_TOOL
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.requiresAttendedSend
import kotlinx.serialization.json.JsonObject

// approval/request's reason is an SDK pass-through field. The local guard uses this narrowly
// scoped prefix for an actual per-extension Ask Before Call setting. It can only require a
// card, never grant an action. No dependency on displayReason (not all SDKs forward it).
private const val EXTENSION_ASK_PREFIX = "@sugardot/approval:extension-confirm/v1\n"

internal fun extensionApprovalReason(reason: String?, tool: String): String? =
    reason?.takeIf { it.startsWith(EXTENSION_ASK_PREFIX + tool + ": ") }?.removePrefix(EXTENSION_ASK_PREFIX)

// The risk flag describes a tool, not a transaction. Running a compiler and permanently
// deleting user files are both marked dangerous, but only the latter always needs review.
private val reviewEveryTime = setOf("file_delete", "rule_delete", "setting_put", PUBLIC_FEEDBACK_TOOL)
internal fun needsTransactionReview(tool: String) = requiresAttendedSend(tool) || tool in reviewEveryTime

internal fun canGrantToolForTurn(tool: String, risk: Risk, explicitAsk: Boolean): Boolean =
    // A new computer can be selected in the same chat. An Ask response belongs to the shown target.
    !explicitAsk && risk != Risk.dangerous && !needsTransactionReview(tool) && tool !in setOf("extension_manage", "peer_send", "lan_fetch", "lan_run", "lan_cancel")

/** Null means ask. Explicit refusals and system permissions are handled separately. */
internal fun automaticToolApproval(preset: PermissionPreset, tool: String, risk: Risk, explicitAsk: Boolean = false): Boolean? = when {
    preset == PermissionPreset.ReadOnly -> false
    explicitAsk || needsTransactionReview(tool) -> null
    preset == PermissionPreset.Full -> true
    preset == PermissionPreset.Ask && (risk == Risk.read || risk == Risk.sensitive) -> true
    else -> null
}

internal fun browserRequiresReview(action: String, label: String): Boolean =
    action == "submit" || action == "外发截图" ||
        (action in setOf("click", "press") &&
            io.github.jackwener.dsh.core.capability.ScreenDecision.takeover(label) != null)

internal fun SessionLive.approvalTurn(): Long? = if (!running) null else
    events.lastOrNull { it.type == "turn/start" || it.type == "turn/end" }?.takeIf { it.type == "turn/start" }?.seq

/** The app may append an internal continuation prompt after the user's last message. */
internal fun List<LoggedEvent>.notebookPromptText(): String? = asReversed().firstNotNullOfOrNull { event ->
    if (event.type != "user/message" || event.data.o("source")?.s("kind") != "user") return@firstNotNullOfOrNull null
    textOf(event.data["content"]).takeUnless { it.startsWith(APP_PROMPT_PREFIX) }
}

// Only the actual call arguments can group ordinary gestures on the same display.
internal fun turnApprovalScope(tool: String, arguments: String?): String? {
    if (tool == "github_work") {
        val args = parseArgs(arguments) ?: return null
        val repo = args.s("repo") ?: return null
        val action = args.s("action") ?: return null
        return "github:$repo:$action"
    }
    if (tool !in setOf("screen_tap", "screen_type", "screen_swipe", "screen_scroll", "screen_key")) return "tool:$tool"
    val args = parseArgs(arguments) ?: return null
    if (args.s("submit") == "true" || args.s("kind") == "long" || "routeId" in args) return null
    if (tool == "screen_tap" && io.github.jackwener.dsh.core.capability.ScreenDecision.takeover(args.s("text")) != null) return null
    val display = when (args.s("screen")) {
        "main" -> "screen:main"
        "agent", null -> "screen:agent"
        else -> return null
    }
    if (tool != "screen_key") return display
    val key = args.s("key")
    return if (key in setOf("back", "home", "recents")) "key:$display:$key" else null
}

// Only public text accompanying this exact call can explain it. Never use thought summaries.
internal fun List<LoggedEvent>.approvalPurpose(tool: String, callId: String?): String? {
    if (callId.isNullOrBlank()) return null
    val message = lastOrNull { it.type in setOf("assistant/message", "assistant/attempt", "user/message", "turn/start", "turn/end") }
        ?: return null
    if (message.type != "assistant/message" || message.isReplacement() || message.data.b("interrupted") == true) return null
    val content = message.data.o("message")?.a("content") ?: return null
    val call = content.filterIsInstance<JsonObject>().singleOrNull { it.s("type") == "tool-call" } ?: return null
    if (call.s("id") != callId || call.s("name") != tool) return null
    val text = textOf(content)
    return text.takeIf { it.length in 1..96 && it.none { ch -> ch.isISOControl() || ch in "{}[]`" } }
}
