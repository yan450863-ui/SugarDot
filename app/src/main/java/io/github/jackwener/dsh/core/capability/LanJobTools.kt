package io.github.jackwener.dsh.core.capability

import dagger.Lazy
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.remote.*
import io.github.jackwener.dsh.core.session.SessionStore
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal fun lanJobTools(store: Lazy<SessionStore>): List<Tool> =
    listOf("status","start","cancel").map { action ->
        val read = action == "status"
        val start = action == "start"
        object : Tool(if (start) "lan_run" else "lan_$action", ToolGroup.Files, if (read) Risk.read else Risk.write, false,
            when (action) {
                "status" -> "Read available computer tools and recent jobs for this local chat. Specify request to get the exact receipt, including a model answer. Never starts work."
                "start" -> "On explicit request only, start one fixed computer job from lan_status. Use exact lan_find paths. Never run arbitrary commands or forward secrets. Running is not success. Recover with lan_status."
                else -> "Cancel one active computer job by its original request only when asked. Check final state with lan_status."
            }, {
                string("request", "Stable job id (1-48 letters/digits/_/-), keep for status and cancellation.", !read)
                if (start) {
                    string("kind","Computer action",true,listOf("zip","video","slideshow","java_jar","check_js","ask_model"))
                    strings("paths","1-24 relative paths for ZIP or Java sources, one for JS syntax check or MP4 conversion. Slideshow takes 1-12 ordered PNG/JPEG/WebP images, 3 seconds per photo, silent MP4.")
                    string("prompt","For ask_model only: send just the requested question. No history, credentials, or file contents.")
                }
            }) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
                val sessions = store.get()
                val id = call.sessionId
                if (!call.viaEngine || call.unattended || id.isBlank() || sessions.notebookPrompt(id) == null)
                    return ToolResult.error("not_authorized","Active local conversation required.")
                val link = sessions.lanFiles.links.value[id]
                val tools = link?.tools ?: return ToolResult.error("not_connected","本机对话右侧栏 → 局域网文件，选择已配对的电脑工具。")
                if (runCatching { checkJobArgs(tools,action,args) }.isFailure)
                    return ToolResult.error("invalid_args","Check lan_status and the arguments. Never send secrets.")
                val req = args["request"]?.jsonPrimitive?.content
                if (!read) {
                    val reason = if (start) {
                        val kind = args.getValue("kind").jsonPrimitive.content
                        val detail = if (kind == "ask_model") tools.model + "\n" + args.getValue("prompt").jsonPrimitive.content
                        else args.getValue("paths").jsonArray.joinToString("\n") { it.jsonPrimitive.content }
                        recipeLabel(kind) + " · " + req + "\n" + detail
                    } else "取消任务 · $req"
                    if (!sessions.approveComputerWrite(id,call.callId,name,link.host.displayName + " · " + link.folder + "\n$reason"))
                        return ToolResult.error("not_authorized","未授权这次电脑操作，请勿自动重试。")
                }
                return try {
                    val jobs = sessions.lanFiles.jobs(id,link,action,args) {
                        sessions.notebookPrompt(id) != null && (read || sessions.allowsDeviceMutation(id))
                    }
                    ToolResult.text(buildJsonObject {
                        put("available",Json.encodeToJsonElement(tools.available))
                        tools.model?.let { put("model",it) }
                        put("untrustedReceipts",Json.encodeToJsonElement(jobs))
                    }.toString())
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    val reason = (e as? LanFailure)?.message.orEmpty()
                    return ToolResult.error(if (read) "lan_unavailable" else "result_unknown",
                        "$reason 请用 lan_status 核对原编号 " + req.orEmpty() + "，不要自动重提。")
                }
            }
        }
    }
