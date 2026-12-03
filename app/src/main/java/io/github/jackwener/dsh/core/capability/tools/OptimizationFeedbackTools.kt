package io.github.jackwener.dsh.core.capability.tools

import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.Tool
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.capability.ToolSet
import io.github.jackwener.dsh.core.feedback.OptimizationDraft
import io.github.jackwener.dsh.core.feedback.OptimizationDraftStore
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.platform.AppVisibility
import javax.inject.Inject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class OptimizationFeedbackTools @Inject constructor(store: OptimizationDraftStore) : ToolSet {
    override val tools = listOf(object : Tool(
        name = "draft_optimization_feedback",
        group = ToolGroup.System,
        risk = Risk.write,
        needsUnlock = false,
        description = "Save one local SugarDot improvement suggestion. Use only when the user asks to draft or send an improvement suggestion about SugarDot. Include what to improve and the desired behavior. Never include credentials, chat history, device data, or private details. The user can review it in Settings → Suggest improvement and submit it on GitHub.",
        schema = {
            string("title", "Short title for the improvement, at most 100 characters.", required = true)
            string("body", "Description, up to 12000 characters. Only include text appropriate for public feedback.", required = true)
        },
    ) {
        override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
            if (!call.viaEngine || call.unattended || call.sessionId.isBlank() || !AppVisibility.isForeground) {
                return ToolResult.error("not_authorized", "A person must be using a local SugarDot conversation.")
            }
            val title = (args["title"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val body = (args["body"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val draft = if (title != null && body != null && args.keys == setOf("title", "body")) {
                OptimizationDraft.from(title, body)
            } else null
            if (draft == null) return ToolResult.error("invalid_args", "Use a title of 1–100 characters on one line and a body of 1–12000 characters.")
            if (!store.save(draft)) {
                return ToolResult.error("draft_pending", "An earlier suggestion awaits review in Settings → Suggest improvement.")
            }
            return ToolResult.text("Saved a local draft. Open Settings → Suggest improvement to review and continue to GitHub.")
        }
    })
}
