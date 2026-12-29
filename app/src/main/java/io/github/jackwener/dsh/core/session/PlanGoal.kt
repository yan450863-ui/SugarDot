package io.github.jackwener.dsh.core.session

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

internal enum class IntentKind { Plan, Goal }
internal data class TaskIntent(val kind: IntentKind, val body: String)
private val command = Regex("""^/(plan|goal)(?:[\s\p{Z}]+([\s\S]*))?$""", RegexOption.IGNORE_CASE)
private val planning = Regex("""^(?:(?:请|麻烦)?(?:你)?先(?:帮我|给我|为我)?(?:制定|拟定|列出|列|写|做|出|给|准备)?(?:一份|一个|个|一下)?(?:计划|方案)|先[别不](?:动|改|写)(?:代码|文件)[，, ]*(?:先)?(?:给我|制定)?(?:计划|方案)|(?:please )?(?:plan first|first (?:give me|make|draft) a plan)\b|сначала (?:составь|предложи) план)""", RegexOption.IGNORE_CASE)
internal fun taskIntent(raw: String): TaskIntent? {
    val text = raw.trim()
    val match = command.matchEntire(text)
    if (match != null) {
        val body = match.groupValues[2].trim()
        if (Regex("""^(?:是什么意思|怎么用|如何使用|有什么用|用法|help|usage|how (?:do|to) use|что значит)[?？。!！\s]*$""",
                RegexOption.IGNORE_CASE).matches(body)) return null
        return TaskIntent(if (match.groupValues[1].equals("plan", true)) IntentKind.Plan else IntentKind.Goal, body)
    }
    if (planning.containsMatchIn(text) && !Regex("""(?:是什么意思|怎么用|这个功能|命令用法)""").containsMatchIn(text))
        return TaskIntent(IntentKind.Plan, text)
    return null
}

// Status questions open the existing panel without requesting a revision or a new run.
private val statusQuery = Regex(
    """^(?:(?:请问|看一下|看看)?(?:现在|目前|当前)?(?:任务|计划|目标)?的?(?:进度(?:如何|咋样|怎么样了?|到哪(?:里)?了?)?|状态(?:如何|怎么样了?)?|做到哪(?:里|一步)?了?|完成了吗)|(?:what(?:'s| is) (?:the )?)?(?:status|progress)|статус|как дела)[?？。.!！\s]*$""",
    RegexOption.IGNORE_CASE,
)
internal fun taskStatusQuery(text: String): Boolean = statusQuery.matches(text.trim())

internal fun taskDraft(raw: String, kind: IntentKind?): String {
    val body = raw.replaceFirst(Regex("""^/(?:plan|goal)(?:[\s\p{Z}]|$)""", RegexOption.IGNORE_CASE), "")
    return (kind?.let { "/${it.name.lowercase()} " } ?: "") + body
}

internal fun taskSafe(value: String): String = value
    .replace(Regex("""(?im)(?:authorization|bearer|cookie|api[_ -]?key|password|access[_-]?token|密钥|密码|令牌)\s*[:=： ]\s*[^\n]+"""), "•••")
    .replace(Regex("""(?i)\b(?:sk-|gh[pousr]_|github_pat_|eyJ)[a-z0-9._-]{8,}"""), "•••")
    .replace(Regex("""https?://[^\s/]+@[^\s]+|(?<=\?)[^\s]*=[^\s]*"""), "•••").trim()

internal enum class MissionPhase { Planning, Choice, Running, Paused, Blocked, Limited, Exhausted, Done, Cancelled }
internal enum class MissionAction { Execute, Goal, Revise, Resume, Replan, Original, Pause, Cancel, Raise, Promote, Confirm, Checked, Replace, DiscardRevision }
@Serializable internal data class Milestone(
    val text: String, val proof: String = "", val failed: Boolean = false, val failureRef: String = "",
)
@Serializable internal data class Proposal(
    val steps: List<Milestone> = emptyList(), val checks: List<Milestone> = emptyList(), val limits: List<String> = emptyList(),
)

private fun initialChecks(objective: String) = objective.split(Regex("""(?:\n|[；;]|[，,]?\s*并(?:且)?(?=验|核|确|检)|\s+and\s+(?=verif|check))""", RegexOption.IGNORE_CASE))
    .map { it.trim().trimEnd('，', ',') }.filter(String::isNotBlank).distinct().map(::Milestone).ifEmpty { listOf(Milestone(objective)) }

internal fun proposalFrom(answer: String, objective: String, previous: Proposal?, preserveChecks: Boolean): Proposal? {
    val groups = List(3) { mutableListOf<String>() }
    var section = 0
    var fence = false
    for (line in answer.lineSequence()) {
        val s = line.trim()
        if (s.startsWith("```") || s.startsWith("~~~")) { fence = !fence; continue }
        if (fence || s.startsWith(">")) continue
        val h = s.trimStart('#', ' ', '*').trimEnd('*', ' ', ':', '：')
            .replaceFirst(Regex("""^(?:[一二三四五六七八九]+|\d{1,2})[、.)）]\s*"""), "")
            .lowercase()
        val header = when {
            h.matches(Regex("""(?:计划步骤|执行步骤|计划|步骤|方案|steps|plan steps|plan|шаги(?: плана)?|план)""")) -> 0
            h.matches(Regex("""(?:验收(?:条件|标准|方式)?|验证(?:方式|标准)?|acceptance(?: criteria)?|verification|критерии(?: при[её]мки)?)""")) -> 1
            h.matches(Regex("""(?:限制(?:条件)?|范围|约束|注意事项|limits|constraints|ограничения|范围与限制)""")) -> 2
            else -> null
        }
        if (header != null) { section = header; continue }
        val item = Regex("""^(?:[-*+•]|\d{1,3}[.、)）])\s*(?:\[[ xX]]\s*)?(.+)$""").matchEntire(s) ?: continue
        val text = taskSafe(item.groupValues[1].replace("**", ""))
        if (text.isNotBlank()) groups[section].add(text)
    }
    if (groups[0].isEmpty()) return null
    fun inherited(lines: List<String>, old: List<Milestone>?) =
        lines.distinct().map { name -> old?.firstOrNull { it.text == name } ?: Milestone(name) }
    val checks = groups[1].ifEmpty { previous?.checks?.map { it.text }.orEmpty().ifEmpty { initialChecks(objective).map { it.text } } }
    val required = if (preserveChecks) previous?.checks.orEmpty().map { it.text } else emptyList()
    return Proposal(inherited(groups[0], previous?.steps), inherited(required + checks, previous?.checks),
        (previous?.limits.orEmpty() + groups[2]).distinct())
}

@Serializable
internal data class Mission(
    val session: String, val objective: String, val goal: Boolean, val workspace: String,
    val id: String = UUID.randomUUID().toString(), val revision: Int = 1,
    val ticket: String = UUID.randomUUID().toString(),
    val phase: MissionPhase = if (goal) MissionPhase.Running else MissionPhase.Planning,
    val correction: String = "", val plan: Proposal = Proposal(checks = initialChecks(objective)),
    val previous: Proposal? = null, val priorCorrection: String = "", val confirmed: Int = if (goal) 1 else 0,
    val lastBlocker: String = "",
    val used: Int = if (goal) 1 else 0, val limit: Int = 6, val startUsed: Int = used,
    val jobKinds: Map<String, String> = emptyMap(),
    val jobs: List<String> = emptyList(), val pending: List<String> = emptyList(),
    val issue: String = "", val verifying: Boolean = false, val uncertain: Boolean = false,
    val turn: Int? = null, val seq: Long = -1, val current: String = "",
    val linuxCalls: List<String> = emptyList(), val apk: String = "",
    val updated: Long = System.currentTimeMillis(),
    // turn is cleared at settlement. Keep the proposal attached to its own reply.
    val proposalTurn: Int? = null,
) {
    val active get() = phase == MissionPhase.Running || phase == MissionPhase.Planning
    val terminal get() = phase == MissionPhase.Done || phase == MissionPhase.Cancelled
    val reviewing get() = confirmed != revision
    val done get() = plan.checks.isNotEmpty() && plan.checks.all { it.proof.isNotBlank() }
    val mode get() = when {
        phase == MissionPhase.Planning -> "plan"
        verifying -> "verify"
        goal -> "goal"
        else -> "execute"
    }
    fun contract() = buildJsonObject {
        put("ticket", ticket); put("mode", mode); put("revision", revision)
        put("objective", objective); put("correction", correction)
        put("used", startUsed); put("limit", limit)
        if (apk.isNotEmpty()) put("apk", apk)
        if (lastBlocker.isNotEmpty()) put("lastBlocker", lastBlocker)
        putJsonArray("steps") { plan.steps.forEach { add(it.text) } }
        putJsonArray("checks") { plan.checks.forEach { add(it.text) } }
        putJsonArray("limits") { plan.limits.forEach { add(it) } }
        putJsonArray("jobs") { jobs.forEach { add(it) } }
        putJsonObject("jobKinds") { jobKinds.forEach { (id, kind) -> if (id in jobs) put(id, kind) } }
        putJsonArray("proofs") {
            plan.checks.forEachIndexed { i, c -> if (c.proof.isNotEmpty()) add("C${i+1}") }
            plan.steps.forEachIndexed { i, s -> if (s.proof.isNotEmpty()) add("S${i+1}") }
        }
    }
    fun halt(cancel: Boolean = false, reason: String = "paused"): Mission {
        if (terminal) return this
        val unknown = uncertain || pending.isNotEmpty()
        return copy(phase = if (cancel) MissionPhase.Cancelled else MissionPhase.Paused,
            issue = if (unknown) "unknown" else reason, uncertain = unknown, current = "")
    }

    fun transition(action: MissionAction, value: String = ""): Mission? {
        if (phase == MissionPhase.Cancelled && action == MissionAction.Checked && (uncertain || jobs.isNotEmpty()))
            return copy(issue = "", pending = emptyList(), jobs = emptyList(), jobKinds = emptyMap(), linuxCalls = emptyList(), uncertain = false, turn = null)
        if (terminal) return null
        if (action == MissionAction.Cancel) return halt(true)
        if (action == MissionAction.Pause && active) return halt()
        if (action == MissionAction.Promote && phase == MissionPhase.Running && !goal) return copy(goal = true)
        if (active) return null
        if (action == MissionAction.DiscardRevision) {
            if (!reviewing || confirmed <= 0 || previous == null) return null
            // Reverting a proposal must never dispatch work, even when a job was already submitted.
            return copy(plan = previous, previous = null, correction = priorCorrection, priorCorrection = "",
                revision = confirmed, phase = MissionPhase.Paused, turn = null, current = "",
                ticket = UUID.randomUUID().toString(), proposalTurn = null, verifying = false,
                issue = if (uncertain) "unknown" else if (jobs.isNotEmpty()) "job" else "paused")
        }
        if (action == MissionAction.Raise && used >= limit)
            return if (phase == MissionPhase.Exhausted) copy(limit = limit + 3, phase = MissionPhase.Paused)
            else copy(limit = limit + 3)
        if (action == MissionAction.Checked && (uncertain || jobs.isNotEmpty()))
            return copy(phase = MissionPhase.Paused, issue = "paused", pending = emptyList(), jobs = emptyList(), jobKinds = emptyMap(), linuxCalls = emptyList(), uncertain = false, turn = null)
        if (action == MissionAction.Confirm && !reviewing && !uncertain && jobs.isEmpty() && pending.isEmpty()) {
            val index = value.toIntOrNull() ?: return null
            if (plan.checks.getOrNull(index)?.proof != "") return null
            val p = plan.copy(checks = plan.checks.mapIndexed { i, m -> if (i == index) m.copy(proof = "user", failed = false, failureRef = "") else m })
            return if (p.checks.all { it.proof.isNotBlank() }) copy(plan = p, phase = MissionPhase.Done, issue = "")
            else copy(plan = p)
        }
        val next = copy(ticket = UUID.randomUUID().toString(), turn = null, current = "", issue = "", verifying = false,
            lastBlocker = issue.takeIf { it.isNotEmpty() && it != "paused" } ?: lastBlocker)
        if (action == MissionAction.Revise || action == MissionAction.Replan) {
            if (uncertain || used >= limit) return null
            if (action == MissionAction.Revise && value.isBlank()) return null
            return next.copy(phase = MissionPhase.Planning, revision = revision + 1, previous = if (confirmed > 0) previous ?: plan else plan, priorCorrection = if (previous == null) correction else priorCorrection,
                correction = taskSafe(value).ifBlank { correction }, startUsed = used)
        }
        val selected = when (action) {
            MissionAction.Original -> if (phase == MissionPhase.Choice && previous != null)
                next.copy(plan = previous, previous = null, correction = priorCorrection) else return null
            MissionAction.Execute, MissionAction.Goal -> if (phase == MissionPhase.Choice && !(goal && action == MissionAction.Execute))
                next.copy(goal = goal || action == MissionAction.Goal, previous = null) else return null
            MissionAction.Resume -> if (!reviewing && !uncertain) next else return null
            else -> return null
        }
        if (used >= limit || uncertain) return null
        return selected.copy(confirmed = selected.revision, phase = MissionPhase.Running, used = used + 1,
            startUsed = used + 1, verifying = jobs.isNotEmpty())
    }
}

/** Only native tool receipts from this run are proof. An assistant reply can only propose a plan. */
internal fun Mission.record(e: LoggedEvent, answer: String = ""): Mission {
    if (e.isReplacement() || e.seq <= seq) return this
    val data = e.data
    if (e.type == "turn/start" && active && turn == null) return copy(turn = data.i("turn"), seq = e.seq)
    if (turn == null || (data.i("turn") ?: turn) != turn) return this
    if (e.type == TURN_OUTCOME) {
        val receipt = data.o("task") ?: return if (active && data.s("reason") == "budget") copy(issue = "quota", seq = e.seq) else this
        if (receipt.s("ticket") != ticket || phase == MissionPhase.Done) return this
        fun matched(key: String, list: List<Milestone>) = list.mapIndexed { index, item ->
            val proof = receipt.a(key)?.filterIsInstance<JsonObject>()?.firstOrNull { it.i("index") == index }
            val tool = proof?.s("tool")?.takeIf { it.matches(Regex("""[\w.-]{1,50}""")) }
            val ordinal = proof?.i("ordinal")
            if (proof?.b("reset") == true) item.copy(proof = "", failed = false, failureRef = "")
            else if (tool == null || ordinal == null || ordinal < 1) item
            else if (proof.b("failed") == true) item.copy(proof = "", failed = true, failureRef = "$tool · $turn#$ordinal")
            else item.copy(proof = "$tool · $turn#$ordinal", failed = false, failureRef = "")
        }
        val reason = receipt.s("issue").orEmpty().ifBlank {
            when (data.s("reason")) { "budget" -> "quota"; "needs_user" -> "input"; else -> "" }
        }
        val outstanding = receipt.a("jobs")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { id -> id.matches(Regex("""[\w-]{1,100}""")) } } ?: jobs
        val kinds = outstanding.mapNotNull { id ->
            (receipt.o("jobKinds")?.s(id) ?: jobKinds[id])?.takeIf { it in setOf("build", "debug", "test") }?.let { id to it }
        }.toMap()
        return copy(plan = if (reviewing) plan else plan.copy(steps = matched("steps", plan.steps), checks = matched("checks", plan.checks)),
            used = (receipt.i("used") ?: used).coerceIn(used, limit), issue = if (active) reason else issue, seq = e.seq,
            jobs = outstanding, jobKinds = kinds,
            apk = receipt.s("apk")?.takeIf { it.isEmpty() || it.matches(Regex("[0-9a-f]{64}")) } ?: apk,
            uncertain = uncertain || reason == "unknown")
    }
    if (e.type == "tool/result") {
        val id = data.o("message")?.s("toolCallId") ?: return this
        val result = textOf(data.o("message")?.get("content"))
        val job = if (id in linuxCalls)
            runCatching { Json.parseToJsonElement(result) as? JsonObject }.getOrNull()?.takeIf { it.s("status") in setOf("running", "pending", "starting", "queued") }
                ?.s("job_id")?.takeIf { it.matches(Regex("""[\w-]{1,100}""")) } else null
        if (id !in pending && current.isEmpty()) return this
        val identified = job != null && pending.size == 1 && id in pending && issue == "unknown"
        return copy(pending = pending - id, linuxCalls = linuxCalls - id, current = "", seq = e.seq,
            uncertain = uncertain && !identified, issue = if (identified) "job" else issue,
            jobs = if (job == null) jobs else (jobs + job).distinct())
    }
    if (!active) return this
    if (e.type == "tool/call") {
        val id = data.s("callId") ?: return this
        val name = data.s("name")?.takeIf { it.matches(Regex("""[\w.-]{1,50}""")) } ?: return this
        val wait = !reviewing && name !in setOf("read", "grep", "glob", "linux_output", "load_tools", "ask_user_question")
        return copy(current = name, pending = if (wait) pending + id else pending, seq = e.seq,
            linuxCalls = if (wait && name == "linux_exec") linuxCalls + id else linuxCalls)
    }
    if (e.type != "turn/end") return this
    val result = data.o("reason")
    val error = result?.o("error")
    val limited = issue == "quota" || Regex("quota|429|rate.limit|budget",RegexOption.IGNORE_CASE)
        .containsMatchIn(listOf(error?.s("code"), error?.s("kind"), error?.s("message")).joinToString(" "))
    val ended = copy(seq = e.seq, current = "", turn = null,
        proposalTurn = if (reviewing) turn else proposalTurn)
    if (limited) return ended.halt().copy(phase = MissionPhase.Limited, issue = "quota")
    if (result?.s("kind") != "completed") return ended.halt(reason = issue.ifBlank { "interrupted" })
    if (reviewing) {
        val proposal = proposalFrom(answer, objective, plan, goal || confirmed > 0)
        return if (proposal != null && issue != "input") ended.copy(plan = proposal, phase = MissionPhase.Choice, issue = "")
        else ended.copy(phase = MissionPhase.Blocked, issue = issue.ifBlank { "proposal" })
    }
    if (done && pending.isEmpty() && !uncertain && jobs.isEmpty() && issue.isEmpty()) return ended.copy(phase = MissionPhase.Done)
    val why = when {
        pending.isNotEmpty() || uncertain -> "unknown"
        jobs.isNotEmpty() -> "job"
        else -> issue.ifBlank { "unverified" }
    }
    return ended.copy(phase = if (used >= limit) MissionPhase.Exhausted else MissionPhase.Blocked, issue = why, uncertain = why == "unknown")
}

/** No execution rights travel with cloned logs or backups. This file lives only on this installation. */
internal class MissionJournal(private val dir: File) {
    private val locks = Mutex()
    private val records = java.util.concurrent.ConcurrentHashMap<String, MutableStateFlow<Mission?>>()
    private fun file(id: String) = File(dir, UUID.nameUUIDFromBytes(id.toByteArray()).toString() + ".json")
    fun peek(id: String) = records[id]?.value
    suspend fun state(id: String) = records[id] ?: change(id) { it }.let { records.getValue(id) }
    suspend fun forget(id: String) = withContext(Dispatchers.IO) {
        locks.withLock { file(id).delete(); records.remove(id)?.value = null }
    }
    suspend fun change(id: String, transform: (Mission?) -> Mission?): Mission? = withContext(Dispatchers.IO) {
        locks.withLock {
            val disk = file(id)
            val flow = records.getOrPut(id) {
                val saved = if (disk.exists()) Json.decodeFromString<Mission>(disk.readText()) else null
                MutableStateFlow(saved?.takeIf { it.session == id }?.let { if (it.active) it.halt(reason = "interrupted") else it })
            }
            val old = flow.value
            val next = transform(old) ?: return@withLock null
            if (next == old) return@withLock old
            val updated = next.copy(updated = maxOf(System.currentTimeMillis(), (old?.updated ?: 0L) + 1))
            val bytes = Json.encodeToString(updated).toByteArray()
            // AtomicFile.finishWrite may only log a failed replacement. Never announce an
            // accepted revision before it is durably written and atomically installed.
            Files.createDirectories(dir.toPath())
            val staged = File(dir, disk.name + ".new")
            try {
                staged.outputStream().use { output ->
                    output.write(bytes)
                    output.fd.sync()
                }
                Files.move(staged.toPath(), disk.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                staged.delete()
            }
            flow.value = updated
            updated
        }
    }
}
