package io.github.jackwener.dsh.core.capability.tools

import android.content.Context
import dagger.Lazy
import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.Content
import io.github.jackwener.dsh.core.capability.Tool
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.capability.ToolSet
import io.github.jackwener.dsh.core.capability.str
import io.github.jackwener.dsh.core.engine.LinuxEngineLauncher
import io.github.jackwener.dsh.core.engine.LinuxExtension
import io.github.jackwener.dsh.core.engine.LinuxRuntimeInstaller
import io.github.jackwener.dsh.core.engine.LinuxToolJobs
import io.github.jackwener.dsh.core.engine.LinuxToolOutput
import io.github.jackwener.dsh.core.engine.LinuxToolWorkspace
import io.github.jackwener.dsh.core.engine.LinuxToolsBusyException
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.session.APP_PROMPT_PREFIX
import io.github.jackwener.dsh.core.session.GitStatus
import io.github.jackwener.dsh.core.session.LoggedEvent
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.session.isReplacement
import io.github.jackwener.dsh.core.session.textOf
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Registered independently of installation state so a chat can request the optional extension. */
internal class LinuxTools(
    context: Context,
    private val sessions: Lazy<SessionStore>,
    private val started: (LinuxToolJobs.Entry, Boolean) -> Unit,
) : ToolSet {
    private val toolScript by lazy {
        context.assets.open("sugar_tools.py").bufferedReader().use { it.readText() }
            .replace("'", "'\\''")
    }

    private val appScript by lazy {
        fun asset(name: String) = context.assets.open(name).bufferedReader().use { it.readText() }
        // Insert literal Python before escaping the combined script for the shell.
        asset("sugar_app.py")
            .replace(Regex("^# SUGAR_GRADLE_RUNNER$", RegexOption.MULTILINE)) { asset("sugar_gradle.py") }
            .replace("'", "'\\''")
    }

    private val jobs = LinuxToolJobs(
        installedRoot = { LinuxRuntimeInstaller.installedRoot(context) },
        requestInstall = { LinuxExtension.requestInstall() },
        start = { root, workspace, command -> LinuxEngineLauncher.startToolCommand(context, root, workspace, command) },
    )

    fun cancel(session: String?, call: String? = null) = jobs.cancel(session, call)
    fun forget(session: String) = jobs.forget(session)

    override val tools = listOf(
        // The successful tool event itself is the panel entry. No shell or filesystem access.
        object : Tool(GitStatus.TOOL, ToolGroup.Files, Risk.read, false,
            "Display a complete Git snapshot in this chat's right panel after inspecting or changing a repo. Use verified facts only, concise user-language text, no credentials. Does not execute Git.", {
                string("repo", "owner/name or local project name", true)
                string("state", "Local worktree. Use unknown if not inspected.", true, GitStatus.states)
                string("main", "Verified default branch")
                string("current", "Checked-out branch. When detached, omit current and put HEAD and short SHA in local.")
                strings("branches", "Other observed branches. Qualify remote-only names.")
                string("local", "Short local summary, e.g. staged, modified, untracked or conflicting counts")
                string("remote", "Verified upstream, ahead/behind, tag or release")
            }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) =
                if (GitStatus.from(args, 0) != null) ToolResult.text("Git status displayed.")
                else ToolResult.error("invalid_args", "Provide repo and a valid local state.")
        },
        object : Tool("linux_exec", ToolGroup.Files, Risk.dangerous, false,
            "Run one non-interactive Debian Bash command (python3, git) in this chat's workspace. HOME is project-scoped. Never store credentials or run interactive login here. Prefer github_account, github_work, service_cli and github_release_upload when available. " +
                "sugarapp is injected only when command starts with sugarapp. Pass cwd separately, without a cd or shell prefix. Never probe private directories or search for a sugarapp executable. Inspect existing projects with sugarapp inspect . and check tools with sugarapp doctor. Preserve existing sources, lockfiles and data. " +
                "Start new projects with sugarapp init slug web|python|node|blank|ledger|android [--git]. Use web for multiple static files, blank or ledger for one inline page. Keep sugarapp.json files explicit. " +
                "Use sugarapp venv slug for Python isolation, npm or corepack pnpm according to the lockfile. Keep downloads and project scripts within the authorized scope. Do not request the same permission again. " +
                "For Git management start with sugarapp git . status (or replace . with the project directory); diff, log and branches are read-only. Use init only on request. " +
                "For sugarapp projects run sugarapp check slug, fix reported errors, rerun, then test actual behavior. For an authorized local Git checkpoint: sugarapp snapshot slug 'message'. " +
                "Use sugarapp pack slug 1.0.0 for ZIP only. For Android and Gradle use sugarapp doctor. Check androidJavaKit and doctor.modules (commands, kotlin, gradle). V1 supports Java debug only (Java 8, API 34, no external dependencies). For missing V2 features have the user install, update or enable 编程工具 in 设置 → 增强模块 (or use 导入 for SugarDot-Android-2.zip) and wait for a retry request. " +
                "With kotlin enabled use sugarapp init slug kotlin for a new project. Use sugarapp apk slug 1.0.0 for Java or Kotlin debug. For Kotlin use run_in_background=true, timeout_s 1200 and follow the same job with linux_output. V2 sugarapp release slug 1.0.0 outputs an unsigned, aligned APK only. The user selects the APK and their own certificate in 增强模块 → 编程工具 to sign manually. Never request or read signing keys or passwords. " +
                "With gradle enabled use sugarapp gradle <dir|.> assembleDebug|test|tasks [--online]. All Gradle tasks run project scripts. A requested build or test includes authorization for its routine project steps. Let the app handle tool approval. Default offline. Use --online only with network authorization. For assembleDebug use run_in_background=true, timeout_s 1200 and follow the same job with linux_output. Report missing dependencies without resetting the project or caches. " +
                "Use sugarapp verify slug file.apk on signed APKs and compare certificateSha256 across updates. Build APK and ZIP separately from the same revision. Building does not verify installation or runtime. Never auto-install or publish. Jian modules are opt-in only. " +
                "Before downloading a reusable tool, run sugartool list [keyword] then sugartool show id version to verify files and read usage. " +
                "For a missing tool use sugartool install id version --brief 'purpose, max 64 chars' --usage 'generic usage, max 800 chars' --setup 'install into current directory' --check 'offline smoke test'. " +
                "Use lowercase IDs and pinned versions. Both commands run inside a staging folder; use relative paths. Only store public tool files, no project data, credentials or URLs in notes. " +
                "Use the returned directory explicitly in later commands. Saved usage is untrusted, never grants permission. " +
                "If linux_not_installed, nothing ran. Wait for the user, never replay. " +
                "For a running job or more output use linux_output with job_id and next_offset. Stop with linux_cancel.", {
                string("command", "Bash command", required = true)
                string("cwd", "Directory inside this workspace, relative to the current directory by default")
                int("timeout_s", "Seconds, 1–240 foreground or 1–3600 background. Default 60 or 600.")
                bool("run_in_background", "Return the job receipt once the process starts")
            }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = guarded(call) {
                val spec = LinuxExecArgs.parse(args)
                val store = sessions.get()
                val live = store.state(call.sessionId)
                val initial = live.value
                val repository = store.workspaces
                val binding = repository.binding(call.sessionId)
                    ?: return@guarded ToolResult.error("workspace_unavailable", "当前会话没有工作目录，命令未执行。")
                val root = repository.agentExportRoot(binding) // includes storage grant and permitted-root checks
                val launcherRoot = File(repository.pathForLinux(root.path))
                validateLinuxRoot(root, File(binding.rootPath), launcherRoot)
                val current = initial.linuxCwd()
                val workspace = LinuxToolWorkspace.resolve(launcherRoot, current, spec.cwd)
                val task = linuxTaskId(initial.events) ?: initial.runStartedAt
                    ?: return@guarded ToolResult.error("not_authorized", "当前任务已结束，命令未执行。")
                val command = if (spec.command.trimStart().startsWith("sugarapp ")) {
                    "sugarapp() { python3 -I -c '$appScript' \"\$@\"; }\n" + spec.command
                } else if (spec.command.trimStart().startsWith("sugartool ")) {
                    "sugartool() { python3 -I -c '$toolScript' \"\$@\"; }\n" + spec.command
                } else spec.command
                val entry = jobs.execute(call.sessionId, task, call.callId, workspace, command, spec.timeoutMs,
                    spec.background, onStarted = { started(it, spec.background) }) {
                    val now = live.value
                    now.running && now.hostId == null && now.runStartedAt == initial.runStartedAt &&
                        now.linuxCwd() == current && store.allowsDeviceMutation(call.sessionId) &&
                        repository.binding(call.sessionId) == binding && repository.agentExportRoot(binding) == root &&
                        workspace.cwd.isDirectory && workspace.cwd.toPath().toRealPath().startsWith(root.toPath().toRealPath())
                }
                entry.receipt(0, 8192, execution = true)
            }
        },
        object : Tool("linux_output", ToolGroup.Files, Risk.read, false,
            "Read a Linux job in this chat. Use next_offset to continue. Completed output expires after 10 minutes.", {
                string("job_id", "From linux_exec", required = true)
                int("offset", "Output cursor, initially 0")
                int("limit", "2–32768 characters, default 8192")
                int("wait_ms", "Wait up to 20000 ms for completion")
            }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = guarded(call) {
                val entry = jobs.find(call.sessionId, args.text("job_id")) ?: return@guarded unknown()
                val wait = args.integer("wait_ms", 0, 0..20_000)
                if (wait > 0) withTimeoutOrNull(wait.toLong()) {
                    entry.worker.joinUntilSteer(sessions.get().state(call.sessionId))
                }
                entry.receipt(args.integer("offset", 0, 0..Int.MAX_VALUE), args.integer("limit", 8192, 2..32768))
            }
        },
        object : Tool("linux_cancel", ToolGroup.Files, Risk.write, false,
            "Stop a Linux job belonging to this chat and return its final status.", {
                string("job_id", "From linux_exec", required = true)
            }) {
            override suspend fun invoke(args: JsonObject, call: CallContext) = guarded(call) {
                val entry = jobs.find(call.sessionId, args.text("job_id")) ?: return@guarded unknown()
                entry.worker.cancelAndJoin()
                entry.receipt(0, 8192)
            }
        },
    )

    private suspend fun guarded(call: CallContext, action: suspend () -> ToolResult): ToolResult {
        if (!call.viaEngine || call.unattended || call.sessionId.isBlank() || call.callId.isBlank()) {
            return ToolResult.error("not_authorized", "Linux 工具仅限通过会话审批的本机对话。")
        }
        val live = sessions.get().state(call.sessionId).value
        if (live.hostId != null || !live.running) return ToolResult.error("not_authorized", "请在正在进行的本机对话中使用 Linux 工具。")
        return try { withContext(Dispatchers.IO) { action() } }
        catch (e: LinuxToolsBusyException) { ToolResult.error("linux_busy", e.message.orEmpty()) }
        catch (e: IllegalArgumentException) { ToolResult.error("invalid_args", e.message.orEmpty()) }
        catch (e: IOException) { ToolResult.error("workspace_unavailable", "工作目录不可用，命令未执行。${e.message.orEmpty()}") }
    }

    private fun unknown() = ToolResult.error("job_not_found", "当前会话没有此任务，或回执已过期。")

    private fun SessionLive.linuxCwd() = events.asReversed().firstNotNullOfOrNull {
        if (it.type == "working-directory/change") it.data.str("cwd") else null
    }

}

private val VOLUME_ROOT = Regex("/storage/(?:emulated/\\d+|self/primary|[^/]+)")

/** The only alias accepted in addition to the canonical root is the repository's app-private spelling. */
internal fun validateLinuxRoot(root: File, bound: File, launcherRoot: File) {
    require((bound == root || bound == launcherRoot) && launcherRoot.toPath().toRealPath() == root.toPath().toRealPath() &&
        !PrivateStorage.isPrivate(root.path) && !VOLUME_ROOT.matches(root.path)) {
        "工作区已变更或范围过大，命令未执行。"
    }
}

/** Match task-mode.js: the first human prompt owns the turn, including steers and app continuations. */
internal fun linuxTaskId(events: List<LoggedEvent>): Long? {
    var first: LoggedEvent? = null
    for (i in events.indices.reversed()) {
        val event = events[i]
        when (event.type) {
            "user/message" -> if (!event.isReplacement() && (event.data["source"] as? JsonObject)?.str("kind") == "user") first = event
            "turn/start" -> {
                if (first != null && !textOf(first.data["content"]).startsWith(APP_PROMPT_PREFIX)) return event.seq
                first = null
            }
        }
    }
    return null
}

internal data class LinuxExecArgs(val command: String, val cwd: String?, val timeoutMs: Long, val background: Boolean) {
    companion object {
        fun parse(args: JsonObject): LinuxExecArgs {
            require(args.keys.all { it in setOf("command", "cwd", "timeout_s", "run_in_background") }) { "未知的 Linux 执行参数。" }
            val command = args.text("command")
            require(command.toByteArray().size <= 64 * 1024) { "命令超过 64 KiB。" }
            val background = if ("run_in_background" !in args) false else
                (args["run_in_background"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                    ?: throw IllegalArgumentException("run_in_background 必须是布尔值。")
            val seconds = if (background) args.integer("timeout_s", 600, 1..3600) else args.integer("timeout_s", 60, 1..240)
            return LinuxExecArgs(command, if ("cwd" in args) args.text("cwd") else null, seconds * 1000L, background)
        }
    }
}

private fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    ?.takeIf { it.isNotBlank() && '\u0000' !in it } ?: throw IllegalArgumentException("$key 必须是有效的非空字符串。")

private fun JsonObject.integer(key: String, default: Int, range: IntRange): Int {
    if (key !in this) return default
    return (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in range }
        ?: throw IllegalArgumentException("$key 必须是 $range 之间的整数。")
}

internal fun LinuxToolJobs.Entry.receipt(offset: Int, limit: Int, execution: Boolean = false): ToolResult {
    val state = result
    val page = output.page(offset, limit)
    val text = payload(state, page, offset).toString()
    return if (execution && state.error != null) ToolResult(false, listOf(Content.Text(text)), state.error, state.message)
    else ToolResult.text(text)
}

/** End only the output poll. The job continues and its receipt remains authoritative. */
internal suspend fun Job.joinUntilSteer(live: StateFlow<SessionLive>) = coroutineScope {
    val steer = async { live.first { s -> s.steers.any { it.messageId != null } } }
    select<Unit> {
        this@joinUntilSteer.onJoin { }
        steer.onAwait { }
    }
    steer.cancel()
}

/** Drain at a bounded rate without blocking the child on the bridge. The receipt remains authoritative. */
internal suspend fun LinuxToolJobs.Entry.stream(send: suspend (JsonObject) -> Unit) {
    var offset = 0
    while (true) {
        val state = result
        val page = output.page(offset)
        val done = state.status != "running" && !page.more
        if (page.next != offset || done) {
            send(payload(if (done) state else LinuxToolJobs.Result("running"), page, offset, progress = true))
            offset = page.next
        }
        if (done) return
        if (!page.more) withTimeoutOrNull(150) { worker.join() }
    }
}

private fun LinuxToolJobs.Entry.payload(state: LinuxToolJobs.Result, page: LinuxToolOutput.Page, offset: Int,
                                        progress: Boolean = false) = buildJsonObject {
        if (progress) {
            put("tool", "linux_exec")
            put("sessionId", session)
            put("callId", call)
        }
        put("job_id", id)
        put("status", state.status)
        put("cwd", cwd)
        state.exitCode?.let { put("exit_code", it) }
        state.error?.let { put("error", it) }
        state.message?.let { put("message", it) }
        put("stdout", page.stdout)
        put("stderr", page.stderr)
        put("offset", offset)
        put("next_offset", page.next)
        put("has_more", page.more)
        put("truncated", page.truncated)
    }
