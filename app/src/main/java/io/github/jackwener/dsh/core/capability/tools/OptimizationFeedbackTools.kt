package io.github.jackwener.dsh.core.capability.tools

import android.os.SystemClock
import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.Tool
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.capability.ToolSet
import io.github.jackwener.dsh.core.feedback.GitHubFeedback
import io.github.jackwener.dsh.core.feedback.GitHubFeedbackApi
import io.github.jackwener.dsh.core.feedback.OptimizationDraft
import io.github.jackwener.dsh.core.feedback.OptimizationDraftStore
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.PUBLIC_FEEDBACK_TOOL
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.platform.AppVisibility
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class OptimizationFeedbackTools @Inject internal constructor(store: OptimizationDraftStore, github: GitHubFeedback) : ToolSet {
    override val tools = listOf(object : Tool(
        name = "draft_optimization_feedback",
        group = ToolGroup.System,
        risk = Risk.write,
        needsUnlock = false,
        description = "Save one local SugarDot improvement suggestion. Use when the user asks to draft an improvement suggestion about SugarDot or when publication cannot proceed. Include what to improve and the desired behavior. Never include credentials, chat history, device data, or private details. The user can review it in Settings → Suggest improvement and submit it on GitHub.",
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
    }, object : Tool(
        name = PUBLIC_FEEDBACK_TOOL,
        group = ToolGroup.System,
        risk = Risk.write,
        needsUnlock = false,
        description = "Publish exactly one public issue to yan450863-ui/SugarDot with the already connected GitHub account. " +
            "Use only when the user explicitly asks in this turn to publish to the SugarDot GitHub repository by name, in one direct sentence. If the repository is not explicit, clarify or save a draft. " +
            "Never publish a proposed idea automatically, and never include chat history, credentials, logs or private details. " +
            "Full permission sends without a duplicate confirmation; Ask uses one approval card for this issue only. " +
            "Only a returned Issue number and URL confirm publication. Do not retry an uncertain result.",
        schema = {
            string("title", "Public issue title, at most 100 characters.", required = true)
            string("body", "Public description of the improvement, up to 12000 characters.", required = true)
        },
    ) {
        override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
            if (!call.viaEngine || call.unattended || call.sessionId.isBlank() ||
                '/' in call.sessionId || !AppVisibility.isForeground || SystemClock.elapsedRealtime() >= call.deadlineMs) {
                return ToolResult.error("not_authorized", "Publishing is available only in an active local SugarDot chat.")
            }
            val title = (args["title"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val body = (args["body"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val draft = if (title != null && body != null && args.keys == setOf("title", "body")) {
                OptimizationDraft.from(title, body)
            } else null
            if (draft == null) return ToolResult.error("invalid_args", "Use a title of 1–100 characters on one line and a body of 1–12000 characters.")
            if (publicSecretPattern.containsMatchIn(draft.title) || publicSecretPattern.containsMatchIn(draft.body)) {
                return ToolResult.error("private_content", "The proposed issue contains a credential or an email address. Nothing was sent. Use a redacted draft.")
            }
            try {
                val status = github.status()
                if (status.attemptUnconfirmed) return ToolResult.error("previous_issue_unconfirmed",
                    "Check the previous submission in Settings → Suggest improvement before trying again. Nothing was sent by this call.")
                if (status.login == null) return ToolResult.error("github_not_connected",
                    "Connect GitHub below Model service in Settings, or use browser submission from Suggest improvement. Nothing was sent.")
                if (!AppVisibility.isForeground || SystemClock.elapsedRealtime() >= call.deadlineMs) {
                    return ToolResult.error("not_authorized", "Publishing needs a current foreground chat. Nothing was sent.")
                }
                val receipt = github.submit(draft)
                runCatching { store.discard(draft) }
                return ToolResult.text("Published public Issue #${receipt.number}: ${receipt.url}")
            } catch (error: CancellationException) {
                throw error
            } catch (error: GitHubFeedbackApi.Rejected) {
                return ToolResult.error("github_rejected",
                    "GitHub returned HTTP ${error.status}. No publication was confirmed; check Suggest improvement before trying again.")
            } catch (_: Exception) {
                return ToolResult.error("github_result_unconfirmed",
                    "Publication could not be confirmed. Check GitHub or Suggest improvement before retrying.")
            }
        }
    })

    private companion object {
        val publicSecretPattern = Regex(
            """(?i)(?:gh[pousr]_[a-z0-9]{16,}|github_pat_[a-z0-9_]{16,}|sk-[a-z0-9_-]{16,}|-----BEGIN (?:[A-Z]+ )*PRIVATE KEY-----|[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9.-]+\.[a-z]{2,})"""
        )
    }
}
