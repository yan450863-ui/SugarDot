package io.github.jackwener.dsh.core.capability.tools

import android.content.Context
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.OperationReceipts
import io.github.jackwener.dsh.core.capability.ReceiptStatus
import io.github.jackwener.dsh.core.capability.Tool
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.capability.ToolSet
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.workspace.AgentExport
import io.github.jackwener.dsh.core.workspace.WorkspaceConflictException
import io.github.jackwener.dsh.core.workspace.matchesExportFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.FileNotFoundException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Exposes only the user's selected export folder, following the current chat's approval mode. */
@Singleton
class AgentExportTools @Inject constructor(
    @ApplicationContext context: Context,
    private val exports: AgentExport,
    private val sessions: Lazy<SessionStore>,
) : ToolSet {
    private val receipts = OperationReceipts(context)
    override val tools = listOf(fileExport(move = false), fileExport(move = true))

    private fun fileExport(move: Boolean) = object : Tool(
        name = if (move) MOVE else COPY,
        group = ToolGroup.Files,
        risk = if (move) Risk.dangerous else Risk.write,
        needsUnlock = false,
        description = if (move) {
            "Move one named file from the current workspace into the user's authorized export folder. Use only for an explicit move. After the copy is verified, remove the original. Full runs directly; Ask confirms each file."
        } else {
            "Copy one named file from the current workspace into the user's authorized export folder, keeping the original. Use only for an explicit request to copy outside the app. Full runs directly; Ask confirms each file."
        },
        schema = {
            string("path", "Exact path relative to the workspace root, without URL encoding.", required = true)
            string("destination", "If the user specifically named a destination folder, pass its internal-storage path, such as /Documents/My exports. Checked against the authorized folder; it cannot change the destination.")
        },
    ) {
        override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
            if (!call.viaEngine || call.unattended || call.sessionId.isBlank()) {
                return ToolResult.error("not_authorized", "Only a person in an active local chat can approve an Agent export.")
            }
            val path = (args["path"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val requested = (args["destination"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (args.keys.any { it != "path" && it != "destination" } || path.isNullOrBlank() || path.startsWith('/') ||
                path.split('/').any { it == "." || it == ".." || it.isBlank() } || path.any { it.isISOControl() || it == '\\' }
            ) {
                return ToolResult.error("invalid_args", "Pass the exact file path relative to the current workspace root, for example reports/result.pdf.")
            }
            if ("destination" in args && requested.isNullOrBlank()) return ToolResult.error("invalid_args", "If supplied, destination must name a folder in internal storage.")
            return try {
                val selection = exports.destination() ?: return missingFolderGrant()
                if (requested != null && !matchesExportFolder(requested, selection.label)) return ToolResult.error("agent_export_wrong_folder",
                    "The currently authorized export folder is ${selection.label}. Nothing was moved or copied. Ask the user to select the requested folder in the app's export settings; do not substitute another tool.")
                val kind = if (move) MOVE else COPY
                val operation = "${call.callId}\u0000$path\u0000${selection.label}"
                val previous = receipts.read(kind, call.sessionId, operation)
                if (previous?.status == ReceiptStatus.Completed) return ToolResult.text(checkNotNull(previous.detail))
                if (previous?.status == ReceiptStatus.Unknown) return ToolResult.error("result_unknown",
                    "Verify the original and export folder before requesting another transfer.")
                receipts.write(kind, call.sessionId, operation, ReceiptStatus.WaitingForUser, "session_approval")
                val approval = call.waitFor("approve the file transfer") {
                    sessions.get().approveAgentExport(call.sessionId, call.callId, path, move) { binding ->
                        withContext(Dispatchers.IO) { exports.transferDirectory(binding, path, selection) }
                    }
                } ?: run {
                    receipts.write(kind, call.sessionId, operation, ReceiptStatus.Failed, "session_approval")
                    return ToolResult.error("not_authorized", "The file transfer was not approved. Nothing was changed. Do not retry or use another tool to do it.")
                }
                val (approvedBinding, directory) = approval
                receipts.write(kind, call.sessionId, operation, ReceiptStatus.Unknown)
                val target = exports.export(approvedBinding.sessionId, path, approvedBinding, move, selection, directory)
                val message = if (move) "Moved to internal storage: $target" else "Copied to internal storage: $target (workspace original kept)"
                withContext(NonCancellable) { receipts.write(kind, call.sessionId, operation, ReceiptStatus.Completed, message) }
                ToolResult.text(message)
            } catch (_: SecurityException) {
                missingFolderGrant()
            } catch (e: FileNotFoundException) {
                ToolResult.error("file_not_found", e.message ?: "The named file was not found in the current workspace.")
            } catch (e: IllegalArgumentException) {
                ToolResult.error("invalid_args", e.message ?: "The path must name one regular file in this workspace.")
            } catch (e: IllegalStateException) {
                ToolResult.error("workspace_unavailable", e.message ?: "The current workspace is unavailable.")
            } catch (e: WorkspaceConflictException) {
                ToolResult.error("agent_export_changed", e.message ?: "The workspace or export folder changed. Ask the user before attempting a new transfer.")
            } catch (e: IOException) {
                ToolResult.error("agent_export_failed", e.message ?: "The transfer failed. Check the original and the export folder before retrying.")
            }
        }
    }

    private fun missingFolderGrant() = ToolResult.error("agent_folder_not_authorized",
        "Ask the user to open the file preview or the export folder setting, select a folder in internal storage, and allow access. Do not substitute shell commands or request all-files access.")

    companion object {
        internal const val COPY = "file_export_to_agent"
        internal const val MOVE = "file_move_to_agent"
    }
}
