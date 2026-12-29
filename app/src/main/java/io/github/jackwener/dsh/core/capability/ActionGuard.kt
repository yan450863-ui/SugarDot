package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.core.model.ToolGroup
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** What a screen/app action actually did, as measured by the tool (see ScreenTools). */
enum class ActionOutcome { Effective, NoEffect, ReadChanged, ReadUnchanged }

/** Per-turn diagnostics only. Every observation is made after the real tool result. */
class LoopGuard {
    enum class Signal(val ladder: List<Int>) {
        Repeat(listOf(3, 6, 12)), NoEffect(listOf(3, 6, 9, 12)), Reread(listOf(5, 8, 12)), Failure(listOf(2, 4, 8));
    }

    private val recent = ArrayDeque<String>()
    private val repeatRungs = HashMap<String, Int>()
    private var noEffect = 0
    private var rereads = 0
    private var failures = 0
    private val warned = HashMap<Signal, Int>()
    /** Fingerprint of the screen the last call left (see [ActionGuard.signature]). */
    @Volatile var screen: Int? = null

    /** Records a finished call; returns the signal and count that reached a new rung (null = nothing to say). */
    @Synchronized
    fun record(signature: String?, ok: Boolean, outcome: ActionOutcome?): Pair<Signal, Int>? {
        var hit: Pair<Signal, Int>? = null
        fun climb(s: Signal, count: Int) {
            val rung = s.ladder.lastOrNull { count >= it } ?: return
            if (rung <= (warned[s] ?: 0)) return
            warned[s] = rung
            if (hit == null || rung == s.ladder.last()) hit = s to count
        }
        if (signature != null) {
            recent.addLast(signature)
            if (recent.size > WINDOW) {
                val expired = recent.removeFirst()
                if (expired !in recent) repeatRungs.remove(expired)
            }
            val repeats = recent.count { it == signature }
            if (repeats in Signal.Repeat.ladder && repeats > (repeatRungs[signature] ?: 0)) {
                repeatRungs[signature] = repeats
                hit = Signal.Repeat to repeats
            }
        }
        failures = if (ok) 0 else failures + 1
        if (failures == 0) warned.remove(Signal.Failure) else climb(Signal.Failure, failures)
        when (outcome) {
            ActionOutcome.NoEffect -> climb(Signal.NoEffect, ++noEffect)
            ActionOutcome.Effective -> { noEffect = 0; rereads = 0; warned.remove(Signal.NoEffect); warned.remove(Signal.Reread) }
            ActionOutcome.ReadUnchanged -> climb(Signal.Reread, ++rereads)
            ActionOutcome.ReadChanged -> { rereads = 0; warned.remove(Signal.Reread) }
            null -> {}
        }
        return hit
    }

    companion object {
        const val WINDOW = 16

        fun message(signal: Signal, count: Int): String {
            val what = when (signal) {
                Signal.Repeat -> "you have made the same action on the same target of the same screen $count times in recent steps"
                Signal.NoEffect -> "$count actions in a row changed nothing on screen"
                Signal.Reread -> "you re-read an unchanged screen $count times"
                Signal.Failure -> "$count calls in a row failed"
            }
            return "[Navigation hint] $what. Check the latest result and adjust the next step within the request. " +
                "Never repeat an uncertain submission or override a refusal."
        }
    }
}

/**
 * Spacing of outward actions (send, post, follow…) inside one app (§5): the first is immediate,
 * later ones wait a random 8–20 s after the previous one, a bit longer the more were done in the
 * last 30 minutes, never more than 30 s. Time spent between the actions counts. Pure (clock passed in).
 */
class OutwardPacing(private val random: Random = Random.Default) {
    private class Done(val app: String, val atMs: Long, val gapMs: Long)
    private val done = ArrayDeque<Done>()

    @Synchronized
    fun waitBefore(app: String, nowMs: Long): Long {
        prune(nowMs)
        val last = done.lastOrNull { it.app == app } ?: return 0
        return (last.gapMs - (nowMs - last.atMs)).coerceIn(0, MAX_GAP_MS)
    }

    @Synchronized
    fun noteDone(app: String, nowMs: Long) {
        prune(nowMs)
        val extra = done.count { it.app == app }.toLong()
        val lo = (FIRST_GAP_MS.first + extra * 500).coerceAtMost(MAX_GAP_MS)
        val hi = (FIRST_GAP_MS.last + extra * 1_000).coerceAtMost(MAX_GAP_MS)
        done.addLast(Done(app, nowMs, if (lo >= hi) hi else random.nextLong(lo, hi + 1)))
    }

    private fun prune(nowMs: Long) { while (done.isNotEmpty() && nowMs - done.first().atMs > WINDOW_MS) done.removeFirst() }

    companion object {
        val FIRST_GAP_MS = 8_000L..20_000L
        const val MAX_GAP_MS = 30_000L
        const val WINDOW_MS = 30 * 60_000L
    }
}

/**
 * Per-session loop guard around screen and app tools, plus the process-wide outward pacing.
 * Only [after] can annotate a result. No session lock or approval decision is derived from it.
 */
@Singleton
class ActionGuard @Inject constructor() {
    private val guards = ConcurrentHashMap<String, LoopGuard>()
    val pacing = OutwardPacing()

    private fun guard(sessionId: String) = guards.getOrPut(root(sessionId)) { LoopGuard() }

    fun guarded(tool: Tool) = tool.group == ToolGroup.Screen || tool.group == ToolGroup.Apps

    /** Records the call and returns [result] with a reminder appended when a threshold was reached. */
    fun after(sessionId: String, tool: Tool, args: JsonObject, result: ToolResult): ToolResult {
        if (!guarded(tool) || tool.name in SKIP) return result
        if (!result.ok && result.errorCode !in ADVISORY_ERRORS) return result
        val g = guard(sessionId)
        val signature = signature(tool, args, g.screen)
        result.screen?.let { g.screen = it }
        val (signal, count) = g.record(signature, result.ok, result.outcome) ?: return result
        return result.appendText(LoopGuard.message(signal, count))
    }

    /** The user spoke (new turn or steering): every counter starts again. */
    fun reset(sessionId: String) { guards.remove(root(sessionId)) }

    private fun root(sessionId: String) = sessionId.substringBefore('/')

    companion object {
        /** Reads repeat by nature: they are covered by the "unchanged re-read" signal instead. */
        private val READS = setOf("screen_read", "screen_find", "screen_capture", "screen_wait", "app_list", "app_info", "multi_app_check")
        private val ADVISORY_ERRORS = setOf("stale_target", "ambiguous_target", "target_missing", "no_focus", "route_stopped", "invalid_args")
        private val SKIP = setOf("hand_to_user", "app_guide", "app_note")

        /**
         * The same action on the same target of the same screen ([screen]: the fingerprint the previous
         * call left): scrolling a feed, deleting characters or paging on change the screen, so they never repeat.
         */
        fun signature(tool: Tool, args: JsonObject, screen: Int? = null): String? =
            if (tool.name in READS) null else tool.name + args.entries.filter { it.key !in setOf("durationMs", "timeoutMs") }.sortedBy { it.key }
                .joinToString { "${it.key}=${it.value}" } + "@${screen ?: ""}"
    }
}
