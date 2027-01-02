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
private val usageCounters = arrayOf("inputTokens", "outputTokens", "cacheReadTokens", "cacheWriteTokens",
    "reasoningTokens", "input", "output", "cacheRead", "cacheWrite")
private fun JsonObject.hasCounters() = usageCounters.any { key -> (l(key) ?: -1) >= 0 }

/** Read bulky streams once. Usage, finish and metadata frames are never token timestamps. */
private class AssistantStream {
    var first: Long? = null
    var firstText: Long? = null
    var last: Long? = null
    var usage: JsonObject? = null
    var thoughtStart: Long? = null
    var thoughtEnd: Long? = null
    var timedReasoning = false
    var valid = true

    fun read(record: JsonObject) {
        val type = record.s("type")
        when (type) {
            "chunk" -> {
                val chunk = record.o("chunk")
                if (chunk?.s("type") == "usage") chunk.o("usage")?.takeIf { it.hasCounters() }?.let { usage = it }
                return
            }
            "text-chunks", "reasoning-chunks", "tool-call-chunks" -> Unit
            else -> return
        }
        val start = record.l("time0")?.takeIf { it > 0 }
        val gaps = record.a("dt")
        if (start == null || gaps == null) {
            valid = false
            return
        }
        first = minOf(first ?: start, start)
        if (type == "text-chunks") firstText = minOf(firstText ?: start, start)
        if (!valid) return
        if (type == "reasoning-chunks") timedReasoning = true
        var end = start
        for (gap in gaps) {
            val delta = (gap as? JsonPrimitive)?.longOrNull
            if (delta == null || delta < 0 || delta > Long.MAX_VALUE - end) {
                valid = false
                return
            }
            end += delta
        }
        if (type == "reasoning-chunks") {
            thoughtStart = minOf(thoughtStart ?: start, start)
            thoughtEnd = maxOf(thoughtEnd ?: end, end)
        }
        last = maxOf(last ?: end, end)
    }

    fun duration(includesReasoning: Boolean): Long? {
        if (!valid || (includesReasoning && !timedReasoning)) return null
        return first?.let { last?.minus(it) }?.takeIf { it > 0 }
    }
}

internal fun slimAssistantData(data: JsonObject): JsonObject {
    val stream = data.a("stream") ?: return data
    val sample = AssistantStream()
    for (frame in stream) if (frame is JsonObject) sample.read(frame)
    val reported = data.o("usage")?.takeIf { it.hasCounters() } ?: sample.usage
    val out = data.toMutableMap()
    out.remove("stream")
    if (reported != null) out["usage"] = reported else out.remove("usage")
    if (sample.valid) sample.thoughtStart?.let { first ->
        sample.thoughtEnd?.minus(first)?.takeIf { it > 0 }?.let { out["thoughtDurationMs"] = JsonPrimitive(it) }
    }
    sample.first?.let { out["firstTokenTime"] = JsonPrimitive(it) }
    sample.firstText?.let { out["firstTextTime"] = JsonPrimitive(it) }
    sample.duration((reported?.l("reasoningTokens") ?: 0) > 0)?.let { out["outputDurationMs"] = JsonPrimitive(it) }
    return JsonObject(out)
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

// Responses replay items carry a separate public summary. Generic reasoning text can be private.
private fun JsonObject.replaySummary(): String = o("message")?.o("source")?.o("replayState")?.a("blocks").orEmpty()
    .filterIsInstance<JsonObject>().filter { it.s("type") == "reasoning" }
    .flatMap { parseArgs(it.s("item"))?.a("summary").orEmpty() }
    .filterIsInstance<JsonObject>().filter { it.s("type") == "summary_text" }
    .mapNotNull { it.s("text") }.joinToString("\n\n").trim()

internal fun JsonObject.withPublicSummary(preview: AssistantReplyPreview?): JsonObject {
    if (s("publicSummary") != null) return this
    val summary = replaySummary().ifBlank {
        preview?.takeIf { it.turn == i("turn") && it.step == i("step") }?.publicSummary.orEmpty().trim()
    }
    return if (summary.isEmpty()) this else JsonObject(this + ("publicSummary" to JsonPrimitive(summary)))
}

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
            if (u == null || !u.hasCounters()) return null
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

const val LLM_RETRY = "llm/retry"

enum class RetryReason { Network, Timeout, RateLimit, Server, Quota, Response, Unknown }

data class LlmRetry(val step: Int, val attempt: Int, val maxRetries: Int?, val reason: RetryReason, val httpStatus: Int? = null)

// Adapter messages, identifiers and custom error codes can contain private request data.
private fun JsonObject.asRetry(): LlmRetry? {
    val step = i("step") ?: return null
    val attempt = i("retry")?.takeIf { it > 0 } ?: return null
    val limit = i("maxRetries")?.takeIf { s("mode") != "always" && it >= attempt }
    val failure = o("failure")
    val status = failure?.i("status")?.takeIf { it in 400..599 }
    return LlmRetry(step, attempt, limit, retryReason(failure?.s("code"), status), status)
}

internal fun retryReason(code: String?, status: Int?): RetryReason = when (code) {
    "TRANSPORT", "STREAM_CLOSED" -> RetryReason.Network
    "TIMEOUT" -> RetryReason.Timeout
    "RATE_LIMIT", "RATE_LIMIT_EXCEEDED" -> RetryReason.RateLimit
    "SERVER" -> RetryReason.Server
    "QUOTA", "ACCOUNT_QUOTA", "INSUFFICIENT_QUOTA" -> RetryReason.Quota
    "EMPTY_RESPONSE", "MALFORMED_RESPONSE", "INVALID_RESPONSE" -> RetryReason.Response
    else -> when (status ?: 0) {
        408, 504 -> RetryReason.Timeout
        429 -> RetryReason.RateLimit
        in 500..599 -> RetryReason.Server
        else -> RetryReason.Unknown
    }
}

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

/**
 * [Block.Notice.kind] of dsh's working-directory notice (#76): the `user/message` with this `source.kind` it
 * adds after a conversation's directory changed (the app's 工作目录 or the agent's `working_directory`); the
 * notice's text is the new directory, from the `working-directory/change` record before it.
 */
const val WORKDIR_CHANGE = "working-directory"

/** plugin-guard's ignorable record of why a turn ended (ENGINE-CONTRACT §2.7). */
const val TURN_OUTCOME = "plugin:android-guard/turn-outcome"

/** plugin-guard's turn outcome: [reason] done | needs_user | pending_work | continue_limit | budget; [budgetKind] for budget. */
data class TurnOutcome(val reason: String, val nudges: Int, val budgetKind: String? = null)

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
    data class Reasoning(override val key: String, val text: String, val durationMs: Long? = null) : Block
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
    data class Compaction(override val key: String, val live: Boolean, val count: Int, val tokens: Long, val summary: String, val failed: Boolean,
        val beforeTokens: Long? = null, val afterTokens: Long? = null) : Block
    /** [resumed] applies to continuations. [retry] is present only during a live model retry. */
    data class Notice(override val key: String, val text: String, val kind: String? = null, val resumed: Boolean = false,
        val retry: LlmRetry? = null) : Block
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

/** [Turn.endReason] follows the execution status and explicit outcome. Null while the turn runs. */
fun endReasonOf(status: TurnStatus, outcome: TurnOutcome?): EndReason? = when (status) {
    TurnStatus.Running, TurnStatus.Steered -> null
    TurnStatus.Failed -> EndReason.Error
    TurnStatus.MaxTokens -> EndReason.MaxTokens
    TurnStatus.Stopped -> if (outcome?.reason == "budget") EndReason.Budget else EndReason.Stopped
    TurnStatus.Completed -> when (outcome?.reason) {
        "needs_user" -> EndReason.NeedsUser
        "pending_work" -> EndReason.PendingWork
        "continue_limit" -> EndReason.ContinueLimit
        "budget" -> EndReason.Budget
        else -> EndReason.Done
    }
}

/** [retryText] re-sends a prompt that never reached the engine. */
data class TurnError(val kind: String, val message: String, val code: String?, val retryText: String?, val httpStatus: Int? = null)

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
    val browserAttachments: List<SavedBrowserAttachment> = emptyList(),
    val outputTokensPerSecond: Double? = null,
    val outputSpeedEstimated: Boolean = false,
    val outputSpeedPartial: Boolean = false,
    val firstTokenLatencyMs: Long? = null,
    val firstTextLatencyMs: Long? = null,
    val timedTokens: Long = 0,
    val timedMillis: Long = 0,
) {
    val endReason: EndReason? get() = endReasonOf(status, outcome)
    /** The closing assistant reply: the final text block, shown outside the process fold. */
    val reply: Block.Text? get() = (blocks.lastOrNull() as? Block.Text)?.takeIf { status != TurnStatus.Running }
    val process: List<Block> get() = if (reply != null) blocks.dropLast(1) else blocks
}

data class Conversation(
    val turns: List<Turn> = emptyList(),
    /** Latest reported input, or a fresh meter estimate after compaction. */
    val contextTokens: Long = 0,
    val usage: Usage = Usage(),
    /** The conversation's working directory when it changed from the starting one (home), else null (#76). */
    val cwd: String? = null,
    val canvas: Map<String, CanvasRegion> = emptyMap(),
    val contextEstimated: Boolean = false,
    val gitStatus: GitStatus? = null,
) {
    val isEmpty get() = turns.isEmpty()
    val averageSpeed: Double? get() = turns.sumOf { it.timedMillis }.takeIf { it > 0 }?.let { ms ->
        turns.sumOf { it.timedTokens } * 1000.0 / ms
    }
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
        if (preview == null) return conversation
        val base = (conversation.turns as? PreviewTurns)?.base ?: conversation.turns
        val turn = base.lastOrNull() ?: return conversation
        if (turn.status != TurnStatus.Running || turn.number != preview.turn) return conversation
        val retry = (turn.blocks.lastOrNull() as? Block.Notice)?.retry
        val recovered = retry?.step == preview.step && (preview.thinking || preview.text.isNotEmpty() || preview.publicSummary.isNotEmpty())
        if (!recovered && preview.text.isBlank() && preview.publicSummary.isBlank()) return conversation
        val blocks = turn.blocks.toMutableList()
        if (recovered) blocks.removeAt(blocks.lastIndex)
        if (preview.publicSummary.isNotBlank()) blocks += Block.Reasoning("summary/${preview.attemptId}", preview.publicSummary)
        if (preview.text.isNotBlank()) blocks += Block.Text("live/${preview.attemptId}", preview.text, interrupted = false, streaming = true)
        return conversation.copy(turns = PreviewTurns(base, turn.copy(blocks = blocks)))
    }

    private fun JsonObject.sameStep(other: JsonObject): Boolean {
        val turn = i("turn") ?: return false
        val step = i("step") ?: return false
        return turn == other.i("turn") && step == other.i("step")
    }

    // Shared by the reply footer and the on-demand list in the side panel.
    // A retry has a fresh clock even though its turn and step ids are unchanged.
    private class RequestClock {
        private var active: LoggedEvent? = null
        private var previous: JsonObject? = null
        var replaces = false
            private set

        fun accept(e: LoggedEvent) {
            when (e.type) {
                "turn/start" -> { active = null; previous = null }
                "step/start" -> active = e
                "step/end" -> active = null
                "llm/retry-started" -> if (previous?.sameStep(e.data) == true || active?.data?.sameStep(e.data) == true) {
                    previous = null
                    active = e
                }
            }
        }

        fun matchesPrevious(e: LoggedEvent) = previous?.sameStep(e.data) == true

        fun settle(e: LoggedEvent): Long? {
            replaces = matchesPrevious(e)
            previous = e.data
            val step = active
            active = null
            return step?.takeIf { it.time >= 0 && it.time < e.time && it.data.sameStep(e.data) }?.time
        }
    }

    internal data class RequestTiming(val failed: Boolean, val duration: Long?, val wait: Long?,
                                     val retry: LlmRetry? = null, val interrupted: Boolean = false)

    internal fun latestRequests(events: List<LoggedEvent>, since: Long): List<RequestTiming> {
        val requests = mutableListOf<RequestTiming>()
        val clock = RequestClock()
        val from = events.indexOfLast { it.type == "turn/start" || it.time < since } + 1
        var start: Long? = null
        for (i in from until events.size) {
            val event = events[i]
            if (event.isReplacement()) continue
            if (event.type == LLM_RETRY) {
                val last = requests.lastOrNull()
                if (last?.failed == true && clock.matchesPrevious(event)) {
                    requests[requests.lastIndex] = last.copy(retry = event.data.asRetry())
                }
                continue
            }
            if (event.type != "assistant/message" && event.type != "assistant/attempt") {
                clock.accept(event)
                continue
            }
            val begin = clock.settle(event)
            if (clock.replaces) requests.removeAt(requests.lastIndex)
            start = begin ?: start.takeIf { clock.replaces }
            val duration = start?.let { event.time - it }?.takeIf { it > 0 }
            val wait = start?.let { at -> event.data.l("firstTokenTime")?.takeIf { it in at..event.time }?.minus(at) }
            val interrupted = event.data.b("interrupted") == true
            requests += RequestTiming(event.type == "assistant/attempt" || interrupted, duration, wait, interrupted = interrupted)
        }
        return requests
    }

    private class OutputSample(val usage: Usage?, val measured: Long?, val request: Long?, val start: Long?)

    private class TurnB(val key: String, var number: Int?, var start: Long) {
        var user: UserMsg? = null
        val blocks = mutableListOf<Block>()
        var end: Long? = null
        var status = TurnStatus.Running
        var error: TurnError? = null
        var outcome: TurnOutcome? = null
        var retry: LlmRetry? = null
        var lastReplyStep = -1
        val browserAttachments = mutableListOf<SavedBrowserAttachment>()
        private var usage = Usage()
        private var pending: OutputSample? = null
        private var timedOutput = 0L
        private var outputDurationMs = 0L
        private var sawAssistant = false
        private var firstTokenLatencyMs: Long? = null
        var firstTextLatencyMs: Long? = null
        private var estimated = false
        private var incomplete = false

        // Match the engine's token meter. A settlement may replace the last sample
        // for its step until a real retry begins. Never charge the same attempt twice.
        fun settle(data: JsonObject, requestStart: Long?, end: Long, replaces: Boolean): Usage? {
            val previous = pending?.takeIf { replaces }
            if (previous == null) finishSample()
            val reported = Usage.of(data.o("usage"))
            if (reported == null && previous?.usage != null) return null
            val sameOutput = previous?.takeIf { reported != null && it.usage?.output == reported.output }
            val start = requestStart ?: sameOutput?.start
            val measured = data.l("outputDurationMs") ?: sameOutput?.measured
            // Match Magpie's short-burst rule for buffered output after a long wait.
            val first = data.l("firstTokenTime")
            val burst = measured != null && measured in 1L..999L && start != null &&
                first != null && first in start..end && first - start > 4 * measured
            pending = OutputSample(reported, measured.takeUnless { burst },
                requestStart?.let { end - it } ?: sameOutput?.request, start)
            return reported
        }

        private fun finishSample() {
            val sample = pending ?: return
            pending = null
            val u = sample.usage ?: Usage(missingCacheReports = 1)
            usage += u
            if (u.output > 0 || sample.usage == null || sample.measured != null)
                recordOutput(u.output, sample.measured, sample.request)
        }

        fun recordFirstToken(at: Long?, end: Long) {
            // Later steps cannot supply a missing timestamp for the first request.
            if (sawAssistant) return
            sawAssistant = true
            firstTokenLatencyMs = at?.takeIf { start >= 0 && it in start..end }?.minus(start)
        }
        private fun recordOutput(tokens: Long, measuredMs: Long?, requestMs: Long?) {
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

        fun build(): Turn {
            finishSample()
            return Turn(key, number, user, blocks.toList(), start, end, status, error, usage, outcome,
                browserAttachments.toList(), outputTokensPerSecond = outputDurationMs.takeIf { it > 0 }
                    ?.let { timedOutput * 1000.0 / it },
                outputSpeedEstimated = estimated, outputSpeedPartial = incomplete && timedOutput > 0,
                firstTokenLatencyMs = firstTokenLatencyMs, firstTextLatencyMs = firstTextLatencyMs,
                timedTokens = timedOutput, timedMillis = outputDurationMs)
        }
    }

    fun conversation(events: List<LoggedEvent>, running: Boolean): Conversation {
        val turns = mutableListOf<TurnB>()
        val canvas = linkedMapOf<String, CanvasRegion>()
        var gitStatus: GitStatus? = null
        val turnStarts = HashMap<Long, TurnB>()
        // Legacy receipts can carry only a call ID. Never attach one to an earlier visible tool.
        val hiddenCalls = mutableSetOf<String>()
        var context = 0L
        var estimated = false
        var cwd: String? = null
        fun open(): TurnB? = turns.lastOrNull()?.takeIf { it.end == null }
        fun close(t: TurnB, time: Long, status: TurnStatus) {
            t.retry = null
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
        val clock = RequestClock()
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
                    clock.accept(e)
                    val into = resumeInto
                    resumeInto = null
                    if (into != null && turns.lastOrNull() === into) {
                        resume(into, d.i("turn"))
                        turnStarts[e.seq] = into
                        continue
                    }
                    open()?.let { close(it, e.time, TurnStatus.Stopped) }
                    val turn = TurnB("t${e.seq}", d.i("turn"), e.time)
                    turns += turn
                    turnStarts[e.seq] = turn
                }
                "user/message" -> {
                    // The engine continued the same turn.
                    if (d.o("source")?.s("kind") == AUTO_CONTINUE && !e.isReplacement()) { current(e.time, e.seq).blocks += Block.Notice("n${e.seq}", "", AUTO_CONTINUE); continue }
                    // The conversation's model changed (#53): a quiet line where the new model takes over.
                    if (d.o("source")?.s("kind") == "model-selection" && !e.isReplacement()) continue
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
                "step/start", "step/end" -> {
                    clock.accept(e)
                    val t = open() ?: continue
                    if (t.number == d.i("turn") && (e.type == "step/start" || t.retry?.step == d.i("step"))) t.retry = null
                }
                LLM_RETRY -> {
                    val t = open() ?: continue
                    if (e.isReplacement() || t.number == null || t.number != d.i("turn")) continue
                    t.retry = d.asRetry() ?: continue
                }
                // The delay ended. The new request has not received a response yet.
                "llm/retry-started" -> clock.accept(e)
                "assistant/attempt", "assistant/message" -> {
                    if (e.isReplacement()) continue
                    val attempt = e.type == "assistant/attempt"
                    val t = if (attempt) (open() ?: continue) else current(e.time, e.seq)
                    if (!attempt && t.retry != null && t.number == d.i("turn") && t.retry?.step == d.i("step")) t.retry = null
                    val requestStart = clock.settle(e)
                    val usage = t.settle(d, requestStart, e.time, clock.replaces)
                    if (usage != null && usage.input > 0) { context = usage.input; estimated = false }
                    if (attempt) continue
                    t.recordFirstToken(d.l("firstTokenTime"), e.time)
                    val content = d.o("message")?.get("content")
                    (d.s("publicSummary") ?: d.replaySummary()).takeIf { it.isNotBlank() }?.let { t.blocks += Block.Reasoning("r${e.seq}", it, d.l("thoughtDurationMs")) }
                    textOf(content).takeIf { it.isNotBlank() }?.let {
                        // Count the first body only, even when earlier steps returned tools or reasoning.
                        if (t.blocks.none { block -> block is Block.Text }) {
                            t.firstTextLatencyMs = d.l("firstTextTime")?.takeIf { at -> t.start >= 0 && at in t.start..e.time }?.minus(t.start)
                        }
                        t.blocks += Block.Text("x${e.seq}", it, d.b("interrupted") == true)
                        d.i("step")?.let { step -> t.lastReplyStep = step }
                    }
                }
                "tool/call" -> {
                    val callId = d.s("callId") ?: "c${e.seq}"
                    val name = d.s("name") ?: "?"
                    if (name == "todo_write") {
                        hiddenCalls.add(callId)
                        continue
                    }
                    hiddenCalls.remove(callId)
                    val t = current(e.time, e.seq)
                    val args = d.s("arguments") ?: ""
                    // Providers can reuse a call ID across requests within one turn.
                    t.blocks += Block.Tool("k${e.seq}", callId, name, args, parseArgs(args), ToolState.Running, null, null, null, e.time, null)
                }
                "tool/result" -> {
                    if (e.isReplacement()) continue
                    val msg = d.o("message")
                    val callId = msg?.s("toolCallId") ?: continue
                    val resultName = msg.s("toolName") ?: d.s("toolName") ?: d.s("name") ?: msg.s("name")
                    if (resultName == "todo_write" || (resultName == null && callId in hiddenCalls)) {
                        hiddenCalls.remove(callId)
                        continue
                    }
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
                    if (!isError && !rejected && call.name == GitStatus.TOOL && call.args != null) {
                        GitStatus.from(call.args, e.time)?.let { gitStatus = it }
                    }
                    t.blocks[index] = call.copy(
                        state = when { rejected -> ToolState.Rejected; isError -> ToolState.Error; else -> ToolState.Done },
                        result = text,
                        error = if (isError) (err?.s("reason")?.takeIf { it.isNotBlank() } ?: text.lineSequence().firstOrNull { it.isNotBlank() }) else null,
                        meta = d["meta"],
                        endTime = e.time,
                    )
                }
                TURN_OUTCOME -> open()?.let { t ->
                    if (t.number != null && d.i("turn") != null && d.i("turn") != t.number) return@let
                    t.outcome = TurnOutcome(d.s("reason") ?: "done", d.i("nudges") ?: 0, d.s("kind"))
                }
                "working-directory/change" -> d.s("cwd")?.let {
                    if (it != cwd) gitStatus = null
                    cwd = it
                }
                "compaction/start" -> current(e.time, e.seq).blocks += Block.Compaction("m${d.s("compactionId") ?: e.seq}", true, 0, 0, "", false)
                "compaction/summary" -> {
                    val key = "m${d.s("compactionId")}"
                    turns.forEach { t -> t.blocks.replaceAll { b ->
                        if (b is Block.Compaction && b.key == key) b.copy(count = d.a("shadowedSeqs")?.size ?: 0, tokens = d.l("shadowedTokenCount") ?: 0, summary = textOf(d["summary"])) else b
                    } }
                }
                "compaction/end" -> {
                    val key = "m${d.s("compactionId")}"
                    val failed = (d["error"] != null && d["error"] != kotlinx.serialization.json.JsonNull) || d.b("success") == false
                    fun measured(field: String) = (d[field] as? JsonPrimitive)?.takeUnless { it.isString || failed }
                        ?.longOrNull?.takeIf { it >= 0 }
                    val after = measured("androidContextAfter")
                    if (after != null) { context = after; estimated = true }
                    turns.forEach { t -> t.blocks.replaceAll { b ->
                        if (b is Block.Compaction && b.key == key) b.copy(live = false, failed = failed,
                            beforeTokens = measured("androidContextBefore"), afterTokens = after) else b
                    } }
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
                            t.error = TurnError("llm", err?.s("message") ?: err?.s("kind") ?: "error", err?.s("code") ?: err?.s("kind"), null,
                                err?.i("status") ?: err?.i("statusCode") ?: err?.i("httpStatus"))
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
                    if (kind in CONTINUATION_NOTICES) open()?.retry = null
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
        val active = open()
        active?.retry?.let { retry ->
            active.blocks += Block.Notice("retry/${active.key}/${retry.step}", "", LLM_RETRY, retry = retry)
        }
        val settled = turns.map { it.build() }
        val total = settled.fold(Usage()) { sum, turn -> sum + turn.usage }
        return Conversation(settled, context, total, cwd, canvas, estimated, gitStatus)
    }
}

// A missing receipt does not mean an operation failed. Require an identifiable, tool-free turn.
internal fun safeForAutomaticRecovery(events: List<LoggedEvent>): Boolean {
    val start = events.indexOfLast { it.type == "turn/start" }
    if (start < 0) return false
    val segment = events.subList(start, events.size)
    if (segment.any { it.type in setOf("tool/call", "tool/result", "app/error", "app/notice") }) return false
    val event = segment.singleOrNull { it.type == "user/message" } ?: return false
    val input = textOf(event.data["content"])
    return !event.isReplacement() && event.data.o("source")?.s("kind") == "user" &&
        input.isNotBlank() && !input.startsWith(APP_PROMPT_PREFIX)
}
