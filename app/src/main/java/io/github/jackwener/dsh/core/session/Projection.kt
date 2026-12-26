package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

// ---- shared JSON helpers ------------------------------------------------------------------------

internal fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.o(k: String): JsonObject? = this[k] as? JsonObject
internal fun JsonObject.a(k: String): JsonArray? = this[k] as? JsonArray
internal fun JsonObject.l(k: String): Long? = (this[k] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.i(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.b(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull

// A short burst can reflect gateway buffering, not the model's generation time.
private const val MIN_OUTPUT_SAMPLE_MS = 250L

/** Span of the token deltas for one request, excluding usage and finish frames. */
internal fun assistantOutputDurationMs(stream: JsonArray, includesReasoning: Boolean = false): Long? {
    var first: Long? = null
    var last: Long? = null
    var timedReasoning = false
    for (record in stream.filterIsInstance<JsonObject>()) {
        val start = record.l("time0")?.takeIf { it > 0 } ?: continue
        val gaps = record.a("dt") ?: continue
        if (record.s("type") == "reasoning-chunks") timedReasoning = true
        var end = start
        for (gap in gaps) {
            val delta = (gap as? JsonPrimitive)?.longOrNull ?: return null
            if (delta < 0 || delta > Long.MAX_VALUE - end) return null
            end += delta
        }
        first = minOf(first ?: start, start)
        last = maxOf(last ?: end, end)
    }
    if (includesReasoning && !timedReasoning) return null
    return first?.let { last?.minus(it) }?.takeIf { it > 0 }
}

/** Concatenated `text` blocks of a dsh content array. */
fun textOf(content: JsonElement?): String = (content as? JsonArray)?.mapNotNull {
    val o = it as? JsonObject ?: return@mapNotNull null
    if (o.s("type") == "text") o.s("text") else null
}?.joinToString("\n")?.trim() ?: ((content as? JsonPrimitive)?.contentOrNull ?: "")

internal fun lastVisualFeedback(events: List<LoggedEvent>): String? {
    val end = events.indexOfLast { it.type == "turn/start" || it.type == "turn/end" }
    if (end < 0 || events[end].data.o("reason")?.s("kind") != "completed") return null
    for (index in end - 1 downTo 0) {
        val event = events[index]
        when (event.type) {
            "turn/start", "turn/end", "user/message" -> return null
            "assistant/message" -> {
                if (event.data.b("interrupted") == true) return null
                val text = textOf(event.data.o("message")?.get("content"))
                return io.github.jackwener.dsh.feature.conversation.visualFeedback(text)
            }
        }
    }
    return null
}

private fun reasoningOf(content: JsonElement?): String = (content as? JsonArray)?.mapNotNull {
    val o = it as? JsonObject ?: return@mapNotNull null
    if (o.s("type") == "reasoning") o.s("text") else null
}?.joinToString("\n")?.trim() ?: ""

private fun countOf(content: JsonElement?, type: String) = (content as? JsonArray)?.count { (it as? JsonObject)?.s("type") == type } ?: 0

fun parseArgs(arguments: String?): JsonObject? = arguments?.let { runCatching { RpcJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }

// ---- token usage --------------------------------------------------------------------------------

/**
 * Token usage. dsh's counts are disjoint ([uncached] input, [cacheRead], [cacheWrite]); [input] is
 * the whole prompt (dsh token-meter: input + cacheRead + cacheWrite), which is what context
 * pressure and the per-turn ↑ mean.
 */
data class Usage(
    val uncached: Long = 0,
    val output: Long = 0,
    val cacheRead: Long = 0,
    val reasoning: Long = 0,
    val cacheWrite: Long = 0,
    val cacheReported: Boolean = cacheRead > 0,
    val cacheWriteReported: Boolean = cacheWrite > 0,
    val cacheReportedInput: Long = if (cacheReported) uncached + cacheRead + cacheWrite else 0,
    val missingCacheReports: Int = if (!cacheReported && (uncached > 0 || output > 0 || cacheWrite > 0)) 1 else 0,
) {
    val input get() = uncached + cacheRead + cacheWrite
    val total get() = input + output
    operator fun plus(o: Usage) = Usage(uncached + o.uncached, output + o.output, cacheRead + o.cacheRead,
        reasoning + o.reasoning, cacheWrite + o.cacheWrite, cacheReported || o.cacheReported,
        cacheWriteReported || o.cacheWriteReported, cacheReportedInput + o.cacheReportedInput, missingCacheReports + o.missingCacheReports)
    val isEmpty get() = input == 0L && output == 0L
    /** Share of the reported prompt tokens read from cache. Requests without a counter are excluded. */
    val cacheHitRate: Double? get() = if (cacheReportedInput > 0) (cacheRead.toDouble() / cacheReportedInput).coerceIn(0.0, 1.0) else null
    val cachePartial: Boolean get() = cacheReported && missingCacheReports > 0

    companion object {
        fun of(u: JsonObject?): Usage? {
            u ?: return null
            fun n(vararg keys: String) = keys.firstNotNullOfOrNull { key -> u.l(key)?.takeIf { it >= 0 } }
            val read = n("cacheReadTokens", "cacheRead")
            val write = n("cacheWriteTokens", "cacheWrite")
            return Usage(n("inputTokens", "input") ?: 0, n("outputTokens", "output") ?: 0, read ?: 0,
                n("reasoningTokens") ?: 0, write ?: 0,
                cacheReported = read != null, cacheWriteReported = write != null, missingCacheReports = if (read == null) 1 else 0)
        }
    }
}

/**
 * Cache hit rate = [cacheRead] / [input] (the whole prompt, cached part included). Null when there
 * is no cache data: nothing read from or written to the cache (a provider that does not report it).
 */
fun cacheHitRate(cacheRead: Long, input: Long, cacheWrite: Long = 0): Double? =
    if (input <= 0 || (cacheRead <= 0 && cacheWrite <= 0)) null else (cacheRead.toDouble() / input).coerceIn(0.0, 1.0)

/**
 * Data key under which SessionStore keeps a non-`append` dsh `surfaceOp` (e.g. the tool-result
 * pruner's `replace`). Such events rewrite what the model sees later; they are not new results.
 */
const val SURFACE_OP_KEY = "_surfaceOp"

internal fun LoggedEvent.isReplacement() = data[SURFACE_OP_KEY] != null

/**
 * Prompts the app itself sends on the user's behalf (e.g. the continuation after an engine crash)
 * start with this marker; dsh records them as user messages, but they are not shown as the user's.
 */
const val APP_PROMPT_PREFIX = "[DSH] "

/** `kind` of the `app/notice` that turns a turn's offline failure into a wait for the network (SessionStore.waitForNetwork). */
const val NETWORK_WAIT = "network_wait"

/** `kind` of the `app/notice` that an engine crash interrupted the turn and it will be continued (SessionStore.onEngineLost). */
const val ENGINE_RECOVERING = "engine_recovering"

/**
 * Notices announcing an automatic continuation of the turn they sit in. When the continuation
 * prompt ([APP_PROMPT_PREFIX]) arrives, its turn is folded into the interrupted one, so the user
 * sees one task whose status is the continuation's, and the notice is marked [Block.Notice.resumed].
 */
/** `kind` of the `app/notice` logged when the user taps 继续 on a turn's end card (SessionStore.continueTask). */
const val USER_CONTINUE = "user_continue"

val CONTINUATION_NOTICES = setOf(NETWORK_WAIT, ENGINE_RECOVERING, USER_CONTINUE)

/** [Block.Notice.kind] of plugin-guard's continuation nudge (a `user/message` with this `source.kind`, ENGINE-CONTRACT §2.7). */
const val AUTO_CONTINUE = "android-continue"

/**
 * [Block.Notice.kind] of dsh's model-switch notice: the `user/message` (`source.kind`, summary "from → to")
 * it adds to the first request after a conversation's model changed (#53, `android/session/model`).
 */
const val MODEL_SWITCH = "model-selection"

/**
 * [Block.Notice.kind] of dsh's working-directory notice (#76): the `user/message` with this `source.kind` it
 * adds after a conversation's directory changed (the app's 工作目录 or the agent's `working_directory`); the
 * notice's text is the new directory, from the `working-directory/change` record before it.
 */
const val WORKDIR_CHANGE = "working-directory"

/** plugin-guard's ignorable record of why a turn ended (ENGINE-CONTRACT §2.7). */
const val TURN_OUTCOME = "plugin:android-guard/turn-outcome"

data class TodoCounts(val pending: Int, val inProgress: Int, val completed: Int) {
    val open get() = pending + inProgress
    val total get() = open + completed
    companion object {
        fun of(o: JsonObject?): TodoCounts? = o?.let { TodoCounts(it.i("pending") ?: 0, it.i("inProgress") ?: 0, it.i("completed") ?: 0) }
        fun of(items: List<TodoItem>): TodoCounts = TodoCounts(items.count { it.status == "pending" }, items.count { it.status == "in_progress" }, items.count { it.status == "completed" })
    }
}

/** What the todo dock above the composer shows while a turn runs. */
enum class TodoDockMode { Hidden, AllDone, Open }

/**
 * [todos]: the session's latest todo list; [writtenThisTurn]: the running turn wrote it. A finished
 * list collapses to one 全部完成 line in the turn that finished it and is gone from later turns.
 */
fun todoDockMode(todos: List<TodoItem>?, writtenThisTurn: Boolean): TodoDockMode = when {
    todos.isNullOrEmpty() -> TodoDockMode.Hidden
    todos.any { it.status != "completed" } -> TodoDockMode.Open
    writtenThisTurn -> TodoDockMode.AllDone
    else -> TodoDockMode.Hidden
}

/** plugin-guard's turn outcome: [reason] done | needs_user | pending_work | continue_limit | budget; [budgetKind] for budget. */
data class TurnOutcome(val reason: String, val todos: TodoCounts?, val nudges: Int, val budgetKind: String? = null)

/**
 * Why a finished turn ended, as the user should read it. [Done] and [NeedsUser] read as a normal
 * reply; the others mean work remains and get an end card with 继续 ([continuable]).
 */
enum class EndReason {
    Done, NeedsUser, PendingWork, ContinueLimit, Budget, MaxTokens, Error, Stopped;
    val continuable get() = this == PendingWork || this == ContinueLimit || this == Budget || this == MaxTokens
}

// ---- conversation projection --------------------------------------------------------------------

enum class ToolState { Running, Done, Error, Rejected, Stopped }

sealed interface Block {
    val key: String
    data class Reasoning(override val key: String, val text: String) : Block
    data class Text(override val key: String, val text: String, val interrupted: Boolean, val streaming: Boolean = false) : Block
    data class Tool(
        override val key: String,
        val callId: String,
        val name: String,
        val arguments: String,
        val args: JsonObject?,
        val state: ToolState,
        val result: String?,
        val error: String?,
        val meta: JsonElement?,
        val startTime: Long,
        val endTime: Long?,
    ) : Block
    data class Compaction(override val key: String, val live: Boolean, val count: Int, val tokens: Long, val summary: String, val failed: Boolean) : Block
    /** [kind]: a [CONTINUATION_NOTICES] kind or null; [resumed]: its continuation has started (shown in the past tense). */
    data class Notice(override val key: String, val text: String, val kind: String? = null, val resumed: Boolean = false) : Block
}

/**
 * A human message. [messageId]: dsh's message id (null for a prompt that never reached the engine), the
 * anchor of 编辑 / 重试 / 分叉 (#2); [attachments]: its non-text content blocks as dsh stored them (images
 * and files by their durable attachment reference), sent again with an edited or retried message.
 */
data class UserMsg(
    val seq: Long, val time: Long, val text: String, val images: Int, val files: Int,
    val messageId: String? = null, val attachments: List<JsonObject> = emptyList(),
)

/** [Steered]: the part of a running turn before a message the user steered into it; the turn goes on in the next [Turn]. */
enum class TurnStatus { Running, Completed, Failed, Stopped, MaxTokens, Steered }

/**
 * [Turn.endReason]: from the turn's status, plugin-guard's outcome record and (for an engine without
 * the record) the turn's own todo list. Null while the turn runs.
 */
fun endReasonOf(status: TurnStatus, outcome: TurnOutcome?, todos: TodoCounts?): EndReason? = when (status) {
    TurnStatus.Running, TurnStatus.Steered -> null
    TurnStatus.Failed -> EndReason.Error
    TurnStatus.MaxTokens -> EndReason.MaxTokens
    TurnStatus.Stopped -> if (outcome?.reason == "budget") EndReason.Budget else EndReason.Stopped
    TurnStatus.Completed -> when (outcome?.reason) {
        "needs_user" -> EndReason.NeedsUser
        "pending_work" -> EndReason.PendingWork
        "continue_limit" -> EndReason.ContinueLimit
        "budget" -> EndReason.Budget
        "done" -> EndReason.Done
        else -> if ((todos?.open ?: 0) > 0) EndReason.PendingWork else EndReason.Done
    }
}

/** [retryText] re-sends a prompt that never reached the engine. */
data class TurnError(val kind: String, val message: String, val code: String?, val retryText: String?)

internal const val MODEL_ROUTE_ERROR = "model_route"
internal const val MODEL_SETTINGS_PENDING = "model_settings_pending"

internal fun modelRouteErrorKind(error: io.github.jackwener.dsh.core.engine.RouteUnavailableException): String =
    if (error.settingsPending) MODEL_SETTINGS_PENDING else MODEL_ROUTE_ERROR

internal const val BROWSER_DOWNLOAD_SAVED = "app/browser-download-saved"
data class SavedBrowserAttachment(val rootPath: String, val relativePath: String)

data class Turn(
    val key: String,
    val number: Int?,
    val user: UserMsg?,
    val blocks: List<Block>,
    val startTime: Long,
    val endTime: Long?,
    val status: TurnStatus,
    val error: TurnError?,
    val usage: Usage,
    /** plugin-guard's record of why it ended (null while running, or from an older engine). */
    val outcome: TurnOutcome? = null,
    /** This turn's own todo list (dsh's todos are turn-scoped); null when it wrote none. */
    val todos: List<TodoItem>? = null,
    val browserAttachments: List<SavedBrowserAttachment> = emptyList(),
    val outputTokensPerSecond: Double? = null,
    val outputSpeedEstimated: Boolean = false,
    val outputSpeedPartial: Boolean = false,
    val firstTokenLatencyMs: Long? = null,
) {
    val todoCounts: TodoCounts? get() = todos?.let { TodoCounts.of(it) } ?: outcome?.todos
    val endReason: EndReason? get() = endReasonOf(status, outcome, todoCounts)
    /** The closing assistant reply: the final text block, shown outside the process fold. */
    val reply: Block.Text? get() = (blocks.lastOrNull() as? Block.Text)?.takeIf { status != TurnStatus.Running }
    val process: List<Block> get() = if (reply != null) blocks.dropLast(1) else blocks
}

data class TodoItem(val content: String, val status: String)

data class Conversation(
    val turns: List<Turn> = emptyList(),
    val todos: List<TodoItem>? = null,
    /** Prompt size of the latest request (context pressure). */
    val contextTokens: Long = 0,
    val usage: Usage = Usage(),
    /** The conversation's working directory when it changed from the starting one (home), else null (#76). */
    val cwd: String? = null,
    val canvas: Map<String, CanvasRegion> = emptyMap(),
) {
    val isEmpty get() = turns.isEmpty()
    fun tool(callId: String): Block.Tool? = turns.asSequence().flatMap { it.blocks }.filterIsInstance<Block.Tool>().firstOrNull { it.callId == callId }
}

object Projector {
    // Workspace recovery only needs the last valid change, not a replay of tools and messages.
    internal fun workingDirectory(events: List<LoggedEvent>): String? {
        val cursor = events.listIterator(events.size)
        while (cursor.hasPrevious()) {
            val event = cursor.previous()
            if (event.type == "working-directory/change") event.data.s("cwd")?.let { return it }
        }
        return null
    }

    // The projected list is immutable. Each frame shares its history with the settled snapshot.
    private class PreviewTurns(val base: List<Turn>, private val live: Turn) : AbstractList<Turn>(), RandomAccess {
        override val size get() = base.size
        override fun get(index: Int) = if (index == lastIndex) live else base[index]
    }

    internal fun withAssistantPreview(conversation: Conversation, preview: AssistantReplyPreview?): Conversation {
        if (preview == null || preview.text.isBlank()) return conversation
        val turn = conversation.turns.lastOrNull() ?: return conversation
        if (turn.status != TurnStatus.Running || turn.number != preview.turn) return conversation
        val text = Block.Text("live/${preview.attemptId}", preview.text, interrupted = false, streaming = true)
        val base = (conversation.turns as? PreviewTurns)?.base ?: conversation.turns
        return conversation.copy(turns = PreviewTurns(base, turn.copy(blocks = turn.blocks + text)))
    }

    private class TurnB(val key: String, var number: Int?, var start: Long) {
        var user: UserMsg? = null
        val blocks = mutableListOf<Block>()
        var end: Long? = null
        var status = TurnStatus.Running
        var error: TurnError? = null
        var usage = Usage()
        var outcome: TurnOutcome? = null
        var todos: List<TodoItem>? = null
        var lastReplyStep = -1
        val browserAttachments = mutableListOf<SavedBrowserAttachment>()
        private var timedOutput = 0L
        private var outputDurationMs = 0L
        private var sawAssistant = false
        private var firstTokenLatencyMs: Long? = null

        fun recordFirstToken(at: Long?, end: Long) {
            // Later steps cannot supply a missing timestamp for the first request.
            if (sawAssistant) return
            sawAssistant = true
            firstTokenLatencyMs = at?.takeIf { start >= 0 && it in start..end }?.minus(start)
        }
        private var estimated = false
        private var incomplete = false

        fun recordOutput(tokens: Long, measuredMs: Long?, requestMs: Long?) {
            val measured = measuredMs?.takeIf { it >= MIN_OUTPUT_SAMPLE_MS }
            val duration = measured ?: requestMs?.takeIf { it >= MIN_OUTPUT_SAMPLE_MS }
            if (tokens <= 0 || duration == null || duration > Long.MAX_VALUE - outputDurationMs ||
                tokens > Long.MAX_VALUE - timedOutput) {
                incomplete = true
                return
            }
            timedOutput += tokens
            outputDurationMs += duration
            if (measured == null) estimated = true
        }

        fun build() = Turn(key, number, user, blocks.toList(), start, end, status, error, usage, outcome, todos,
            browserAttachments.toList(), outputTokensPerSecond = outputDurationMs.takeIf { it > 0 }
                ?.let { timedOutput * 1000.0 / it },
            outputSpeedEstimated = estimated, outputSpeedPartial = incomplete && timedOutput > 0,
            firstTokenLatencyMs = firstTokenLatencyMs)
    }

    fun conversation(events: List<LoggedEvent>, running: Boolean): Conversation {
        val turns = mutableListOf<TurnB>()
        val canvas = linkedMapOf<String, CanvasRegion>()
        val turnStarts = HashMap<Long, TurnB>()
        var todos: List<TodoItem>? = null
        var context = 0L
        var total = Usage()
        var cwd: String? = null
        fun open(): TurnB? = turns.lastOrNull()?.takeIf { it.end == null }
        fun close(t: TurnB, time: Long, status: TurnStatus) {
            t.end = time; t.status = status
            if (status != TurnStatus.Steered) t.blocks.replaceAll { b ->
                if (b is Block.Tool && b.state == ToolState.Running) b.copy(state = ToolState.Stopped, endTime = time) else b
            }
        }
        fun current(time: Long, seq: Long): TurnB = open() ?: TurnB("t$seq", null, time).also { turns += it }
        // The turn whose last notice announced an automatic continuation that has not started yet.
        var awaiting: TurnB? = null
        // The continuation prompt was logged before its turn/start: that turn/start continues this one.
        var resumeInto: TurnB? = null
        // A step opens before its user message. Consume its timing once, before tools run.
        var activeStep: LoggedEvent? = null
        fun resume(prev: TurnB, number: Int?) {
            prev.number = number ?: prev.number; prev.end = null; prev.status = TurnStatus.Running; prev.error = null; prev.outcome = null
            prev.lastReplyStep = -1
            prev.blocks.replaceAll { b -> if (b is Block.Notice && b.kind in CONTINUATION_NOTICES) b.copy(resumed = true) else b }
        }

        for (e in events) {
            val d = e.data
            when (e.type) {
                CANVAS_UPDATE_EVENT -> canvas.applyCanvasPatch(d)
                "turn/start" -> {
                    activeStep = null
                    val into = resumeInto
                    resumeInto = null
                    if (into != null && turns.lastOrNull() === into) {
                        resume(into, d.i("turn"))
                        turnStarts[e.seq] = into
                        continue
                    }
                    open()?.let { close(it, e.time, TurnStatus.Stopped) }
                    // Todo state is session-level in dsh (last write wins), so it carries across turns.
                    val turn = TurnB("t${e.seq}", d.i("turn"), e.time)
                    turns += turn
                    turnStarts[e.seq] = turn
                }
                "user/message" -> {
                    // plugin-guard continued the turn: the model stopped with open todos.
                    if (d.o("source")?.s("kind") == AUTO_CONTINUE && !e.isReplacement()) { current(e.time, e.seq).blocks += Block.Notice("n${e.seq}", "", AUTO_CONTINUE); continue }
                    // The conversation's model changed (#53): a quiet line where the new model takes over.
                    if (d.o("source")?.s("kind") == MODEL_SWITCH && !e.isReplacement()) { current(e.time, e.seq).blocks += Block.Notice("n${e.seq}", d.o("source")?.s("summary").orEmpty(), MODEL_SWITCH); continue }
                    // The working directory changed (#76): a quiet line naming the new one.
                    if (d.o("source")?.s("kind") == WORKDIR_CHANGE && !e.isReplacement()) { cwd?.let { current(e.time, e.seq).blocks += Block.Notice("n${e.seq}", it, WORKDIR_CHANGE) }; continue }
                    if (d.o("source")?.s("kind") != "user" || e.isReplacement()) continue
                    val content = d["content"]
                    val prev = awaiting
                    awaiting = null
                    if (textOf(content).startsWith(APP_PROMPT_PREFIX)) {
                        // The continuation's turn becomes the rest of the interrupted one: one task, one status.
                        val t = open()
                        if (prev != null && t != null && t !== prev && t.user == null && t.blocks.isEmpty() && turns.lastOrNull() === t) {
                            turns.removeAt(turns.lastIndex)
                            turnStarts.replaceAll { _, value -> if (value === t) prev else value }
                            resume(prev, t.number)
                        } else if (prev != null && turns.lastOrNull() === prev) resumeInto = prev
                        continue
                    }
                    val msg = UserMsg(e.seq, e.time, textOf(content), countOf(content, "image"), countOf(content, "file"), d.s("id"),
                        (content as? JsonArray)?.mapNotNull { (it as? JsonObject)?.takeIf { b -> b.s("type") != "text" } }.orEmpty())
                    val t = open()
                    // A turn's own prompt: nothing of the model's yet (a compaction or a notice may precede it).
                    if (t != null && t.user == null && t.blocks.all { it is Block.Compaction || it is Block.Notice }) t.user = msg
                    else {
                        // Steered into the running turn (dsh logs it at the turn's next step): the turn
                        // goes on under the user's message, as the same turn number.
                        t?.let { close(it, e.time, TurnStatus.Steered) }
                        turns += TurnB("t${e.seq}", t?.number, e.time).also { it.user = msg }
                    }
                }
                "step/start" -> activeStep = e
                "step/end", "assistant/attempt" -> activeStep = null
                "assistant/message" -> {
                    val t = current(e.time, e.seq)
                    t.recordFirstToken(d.l("firstTokenTime"), e.time)
                    val step = activeStep
                    activeStep = null
                    val requestMs = step?.takeIf {
                        it.time >= 0 && it.time < e.time && d.i("step") != null && d.i("turn") != null &&
                            it.data.i("turn") == d.i("turn") && it.data.i("step") == d.i("step")
                    }?.let { e.time - it.time }
                    val content = d.o("message")?.get("content")
                    reasoningOf(content).takeIf { it.isNotBlank() }?.let { t.blocks += Block.Reasoning("r${e.seq}", it) }
                    textOf(content).takeIf { it.isNotBlank() }?.let {
                        t.blocks += Block.Text("x${e.seq}", it, d.b("interrupted") == true)
                        d.i("step")?.let { step -> t.lastReplyStep = step }
                    }
                    val usage = Usage.of(d.o("usage")) ?: Usage(missingCacheReports = 1)
                    // Hidden reasoning and buffered responses may have no usable delta span.
                    // Never divide all tokens by the duration of only the measured requests.
                    if (usage.output > 0 || d.o("usage") == null || d.l("outputDurationMs") != null)
                        t.recordOutput(usage.output, d.l("outputDurationMs"), requestMs)
                    t.usage += usage
                    total += usage
                    if (usage.input > 0) context = usage.input
                }
                "tool/call" -> {
                    val t = current(e.time, e.seq)
                    val callId = d.s("callId") ?: "c${e.seq}"
                    val args = d.s("arguments") ?: ""
                    // Providers can reuse a call ID across requests within one turn.
                    t.blocks += Block.Tool("k${e.seq}", callId, d.s("name") ?: "?", args, parseArgs(args), ToolState.Running, null, null, null, e.time, null)
                }
                "tool/result" -> {
                    if (e.isReplacement()) continue
                    val msg = d.o("message")
                    val callId = msg?.s("toolCallId") ?: continue
                    val t = turns.lastOrNull { tb ->
                        tb.blocks.any { it is Block.Tool && it.callId == callId && it.state == ToolState.Running }
                    } ?: continue
                    val index = t.blocks.indexOfLast { it is Block.Tool && it.callId == callId && it.state == ToolState.Running }
                    val call = t.blocks[index] as Block.Tool
                    val err = d.o("error")
                    val isError = msg.b("isError") == true || err != null
                    val code = err?.s("code") ?: ""
                    val text = textOf(msg["content"])
                    // Older plugin-guard receipts used only the fixed refusal text. Do not classify
                    // ordinary successful outputs or a different tool's quoted error as a decision.
                    val legacyRefusal = "The call to \"${call.name}\" did not run because approval was not granted."
                    val rejected = listOf("REJECT", "DENIED", "NOT_AUTHORIZED").any { code.contains(it, ignoreCase = true) } ||
                        (isError && listOfNotNull(err?.s("reason"), text).any { it.removePrefix("Error: ").startsWith(legacyRefusal) })
                    t.blocks[index] = call.copy(
                        state = when { rejected -> ToolState.Rejected; isError -> ToolState.Error; else -> ToolState.Done },
                        result = text,
                        error = if (isError) (err?.s("reason")?.takeIf { it.isNotBlank() } ?: text.lineSequence().firstOrNull { it.isNotBlank() }) else null,
                        meta = d["meta"],
                        endTime = e.time,
                    )
                }
                "todo/write" -> {
                    todos = d.a("todos")?.mapNotNull { (it as? JsonObject)?.let { o -> TodoItem(o.s("content") ?: "", o.s("status") ?: "pending") } }
                    open()?.todos = todos
                }
                TURN_OUTCOME -> open()?.let { t ->
                    if (t.number != null && d.i("turn") != null && d.i("turn") != t.number) return@let
                    t.outcome = TurnOutcome(d.s("reason") ?: "done", TodoCounts.of(d.o("todos")), d.i("nudges") ?: 0, d.s("kind"))
                }
                "working-directory/change" -> cwd = d.s("cwd") ?: cwd
                "compaction/start" -> current(e.time, e.seq).blocks += Block.Compaction("m${d.s("compactionId") ?: e.seq}", true, 0, 0, "", false)
                "compaction/summary" -> {
                    val key = "m${d.s("compactionId")}"
                    turns.forEach { t -> t.blocks.replaceAll { b ->
                        if (b is Block.Compaction && b.key == key) b.copy(count = d.a("shadowedSeqs")?.size ?: 0, tokens = d.l("shadowedTokenCount") ?: 0, summary = textOf(d["summary"])) else b
                    } }
                }
                "compaction/end" -> {
                    val key = "m${d.s("compactionId")}"
                    turns.forEach { t -> t.blocks.replaceAll { b -> if (b is Block.Compaction && b.key == key) b.copy(live = false, failed = d.s("error") != null) else b } }
                }
                "turn/end" -> {
                    val t = open() ?: continue
                    // Only the open turn's own end closes it (an end for another turn number is stale).
                    if (t.number != null && d.i("turn") != null && d.i("turn") != t.number) continue
                    val reason = d.o("reason")
                    when (reason?.s("kind")) {
                        "completed" -> close(t, e.time, TurnStatus.Completed)
                        "error" -> {
                            val err = reason.o("error")
                            t.error = TurnError("llm", err?.s("message") ?: err?.s("kind") ?: "error", err?.s("code") ?: err?.s("kind"), null)
                            close(t, e.time, TurnStatus.Failed)
                        }
                        "max-tokens" -> close(t, e.time, TurnStatus.MaxTokens)
                        else -> close(t, e.time, TurnStatus.Stopped)
                    }
                }
                "app/error" -> {
                    val err = TurnError(d.s("kind") ?: "engine", d.s("message") ?: "", d.s("code"), d.s("retryText"))
                    val t = open() ?: TurnB("t${e.seq}", null, e.time).also { tb ->
                        turns += tb
                        err.retryText?.let { tb.user = UserMsg(e.seq, e.time, it, 0, 0) }
                    }
                    t.error = err
                    close(t, e.time, TurnStatus.Failed)
                }
                "app/stopped", "app/recovered" -> {
                    val t = open() ?: turns.lastOrNull()?.takeIf { it.number == d.i("turn") } ?: continue
                    val step = d.i("step")
                    val text = d.s("partialReply")
                    // The engine may have emitted the settled reply while shutting down.
                    if (!text.isNullOrBlank() && t.number == d.i("turn") && step != null && step > t.lastReplyStep) {
                        t.blocks += Block.Text("x${e.seq}", text, interrupted = true)
                        t.lastReplyStep = step
                    }
                    if (e.type == "app/stopped" && t.end == null) close(t, e.time, TurnStatus.Stopped)
                }
                BROWSER_DOWNLOAD_SAVED -> {
                    val callId = d.s("callId")
                    val turn = turns.lastOrNull { t -> t.blocks.any { it is Block.Tool && it.callId == callId } }
                        ?: d.l("turnStart")?.let(turnStarts::get) ?: continue
                    val root = d.s("root") ?: continue
                    val path = d.s("path") ?: continue
                    turn.browserAttachments += SavedBrowserAttachment(root, path)
                }
                "app/notice" -> {
                    // The failure it follows is not final: the turn stays open until the continuation (or a stop).
                    val kind = d.s("kind")
                    if (kind == NETWORK_WAIT) turns.lastOrNull()?.takeIf { it.status == TurnStatus.Failed }?.let { it.end = null; it.status = TurnStatus.Running; it.error = null }
                    // 继续 on an end card: the continuation is the rest of the same task.
                    if (kind == USER_CONTINUE) turns.lastOrNull()?.takeIf { it.end != null }?.let { it.end = null; it.status = TurnStatus.Running; it.error = null; it.outcome = null }
                    val t = current(e.time, e.seq)
                    t.blocks += Block.Notice("n${e.seq}", d.s("text") ?: "", kind)
                    if (kind in CONTINUATION_NOTICES) awaiting = t
                }
            }
        }
        if (!running) open()?.let { t -> close(t, events.lastOrNull()?.time ?: t.start, TurnStatus.Stopped) }
        return Conversation(turns.map { it.build() }, todos, context, total, cwd, canvas)
    }

    // ---- trajectory projection (port of dsh ui-trajectory, phone subset) -----------------------

    fun trajectory(events: List<LoggedEvent>, children: List<List<LoggedEvent>>, running: Boolean): Trajectory {
        val turns = mutableListOf<TrajTurnB>()
        val between = TrajTurnB(null, 0)
        fun cur(): TrajTurnB = turns.lastOrNull()?.takeIf { it.end == null } ?: between
        val stepStart = HashMap<Pair<Int, Int>, Long>()
        val toolIndex = HashMap<String, Int>() // callId -> record index in its turn
        val toolTurn = HashMap<String, TrajTurnB>()
        var lastTime = events.firstOrNull()?.time ?: 0L
        var cumulative = Usage()
        for (e in events) {
            val d = e.data
            when (e.type) {
                "turn/start" -> turns += TrajTurnB(d.i("turn"), e.time)
                "turn/end" -> cur().let { t ->
                    if (t !== between && t.number != null && d.i("turn") != null && d.i("turn") != t.number) return@let
                    if (t !== between) t.end = e.time
                    val kind = d.o("reason")?.s("kind")
                    if (kind == "error") t.records += TrajRecord("e${e.seq}", RecordKind.Error, e.seq, d.o("reason")?.o("error")?.s("message") ?: "error",
                        e.time, e.time, null, RecordStatus.Failed, null, null, d.toString(), null, d)
                }
                "step/start" -> stepStart[(d.i("turn") ?: 0) to (d.i("step") ?: 0)] = e.time
                "user/message" -> {
                    val user = d.o("source")?.s("kind") == "user"
                    val text = textOf(d["content"])
                    cur().records += TrajRecord("u${e.seq}", if (user) RecordKind.User else RecordKind.Context, e.seq,
                        text.ifBlank { d.o("source")?.s("kind") ?: "" }, e.time, e.time, null, RecordStatus.Ok, null, null, text, null, d,
                        step = null, source = d.o("source")?.s("kind"))
                }
                "assistant/message" -> {
                    val content = d.o("message")?.get("content")
                    val start = stepStart[(d.i("turn") ?: 0) to (d.i("step") ?: 0)] ?: lastTime
                    val usage = Usage.of(d.o("usage"))
                    cumulative += usage ?: Usage(missingCacheReports = 1)
                    val text = textOf(content)
                    val calls = (content as? JsonArray)?.mapNotNull { (it as? JsonObject)?.takeIf { o -> o.s("type") == "tool-call" }?.s("name") } ?: emptyList()
                    cur().records += TrajRecord("a${e.seq}", RecordKind.Assistant, e.seq, text.ifBlank { calls.joinToString(", ") }, start, e.time, usage,
                        if (d.b("interrupted") == true) RecordStatus.Failed else RecordStatus.Ok, null, null, text, reasoningOf(content).ifBlank { null }, d,
                        step = d.i("step"), tools = calls, firstToken = d.l("firstTokenTime"), cumulative = cumulative)
                }
                "tool/call" -> {
                    val callId = d.s("callId") ?: "c${e.seq}"
                    val t = cur()
                    toolIndex[callId] = t.records.size; toolTurn[callId] = t
                    t.records += TrajRecord("k$callId", RecordKind.Tool, e.seq, d.s("name") ?: "?", e.time, null, null, RecordStatus.Pending, callId,
                        d.s("arguments"), null, null, d, step = d.i("step"), toolName = d.s("name"))
                }
                "tool/result" -> {
                    if (e.isReplacement()) continue
                    val msg = d.o("message")
                    val callId = msg?.s("toolCallId") ?: continue
                    val t = toolTurn.remove(callId) ?: continue
                    val idx = toolIndex.remove(callId) ?: continue
                    val failed = msg.b("isError") == true || d.o("error") != null
                    t.records[idx] = t.records[idx].copy(end = e.time, status = if (failed) RecordStatus.Failed else RecordStatus.Ok,
                        output = textOf(msg["content"]).ifBlank { d.o("error")?.s("reason") ?: "" }, resultRaw = d)
                }
                "compaction/start" -> cur().records += TrajRecord("m${d.s("compactionId") ?: e.seq}", RecordKind.Compaction, e.seq, "", e.time, null, null,
                    RecordStatus.Pending, null, null, null, null, d)
                "compaction/summary", "compaction/end" -> {
                    val id = "m${d.s("compactionId")}"
                    (turns + between).forEach { t -> t.records.replaceAll { r ->
                        if (r.id != id) r
                        else if (e.type == "compaction/summary") r.copy(title = "${d.a("shadowedSeqs")?.size ?: 0}", output = textOf(d["summary"]),
                            usage = Usage.of(d.o("usage")), resultRaw = d)
                        else r.copy(end = e.time, status = if (d.s("error") != null) RecordStatus.Failed else RecordStatus.Ok)
                    } }
                }
                "app/error" -> cur().records += TrajRecord("e${e.seq}", RecordKind.Error, e.seq, d.s("message") ?: "", e.time, e.time, null,
                    RecordStatus.Failed, null, null, d.s("message"), null, d)
            }
            lastTime = e.time
        }
        // Subagent tool calls nest under the turn that was open when they ran.
        val allTurns = (listOf(between) + turns)
        for (child in children) {
            val childCalls = HashMap<String, TrajRecord>()
            for (e in child) {
                val d = e.data
                if (e.type == "tool/call") {
                    val callId = d.s("callId") ?: continue
                    childCalls[callId] = TrajRecord("s$callId", RecordKind.Subtool, e.seq, d.s("name") ?: "?", e.time, null, null, RecordStatus.Pending,
                        callId, d.s("arguments"), null, null, d, toolName = d.s("name"))
                } else if (e.type == "tool/result" && !e.isReplacement()) {
                    val msg = d.o("message") ?: continue
                    val id = msg.s("toolCallId") ?: continue
                    val record = childCalls[id]?.takeIf { it.status == RecordStatus.Pending } ?: continue
                    childCalls[id] = record.copy(end = e.time, output = textOf(msg["content"]),
                        status = if (msg.b("isError") == true || d.o("error") != null) RecordStatus.Failed else RecordStatus.Ok, resultRaw = d)
                }
            }
            childCalls.values.forEach { r ->
                val t = allTurns.lastOrNull { it.start <= r.start } ?: between
                t.records += r
            }
        }
        val built = allTurns.filter { it.records.isNotEmpty() }.map { t ->
            val recs = t.records.map { record ->
                if (record.status == RecordStatus.Pending && (t.end != null || !running))
                    record.copy(status = RecordStatus.Interrupted, end = t.end)
                else record
            }.sortedWith(compareBy({ it.start }, { it.seq }))
            TrajTurn(if (t.number == null) "between" else "turn${t.number}_${t.start}", t.number, recs, t.start,
                t.end ?: recs.maxOfOrNull { it.end ?: it.start }, recs.fold(Usage()) { total, record ->
                    total + (record.usage ?: Usage(missingCacheReports = if (record.kind == RecordKind.Assistant) 1 else 0))
                })
        }.sortedBy { it.start }
        val start = events.firstOrNull()?.time ?: 0L
        val end = if (running) System.currentTimeMillis() else (events.lastOrNull()?.time ?: start)
        return Trajectory(built, start, end, cumulative)
    }

    private class TrajTurnB(val number: Int?, val start: Long) {
        val records = mutableListOf<TrajRecord>()
        var end: Long? = null
    }
}

enum class RecordKind { User, Context, Assistant, Tool, Subtool, Compaction, Error }
enum class RecordStatus { Ok, Failed, Pending, Interrupted }

data class TrajRecord(
    val id: String,
    val kind: RecordKind,
    val seq: Long,
    val title: String,
    val start: Long,
    val end: Long?,
    val usage: Usage?,
    val status: RecordStatus,
    val callId: String?,
    val input: String?,
    val output: String?,
    val reasoning: String?,
    val raw: JsonObject,
    val resultRaw: JsonObject? = null,
    val step: Int? = null,
    val tools: List<String> = emptyList(),
    val toolName: String? = null,
    val source: String? = null,
    val firstToken: Long? = null,
    val cumulative: Usage? = null,
) {
    val duration: Long? get() = end?.let { it - start }
}

data class TrajTurn(val key: String, val number: Int?, val records: List<TrajRecord>, val start: Long, val end: Long?, val usage: Usage) {
    val toolCalls: Int get() = records.count { it.kind == RecordKind.Tool || it.kind == RecordKind.Subtool }
    /** Turn start to the first streamed token (or, without one, the first assistant message). */
    val firstOutputMs: Long? get() = records.firstOrNull { it.kind == RecordKind.Assistant }
        ?.let { (it.firstToken ?: it.end)?.minus(start) }?.takeIf { it >= 0 }
}

data class Trajectory(val turns: List<TrajTurn>, val start: Long, val end: Long, val usage: Usage) {
    val records: List<TrajRecord> get() = turns.flatMap { it.records }
}
