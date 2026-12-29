package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.*

internal val Block.Tool.isShell get() = ToolPresentation.info(name).body == BodyKind.Terminal

internal enum class StreamKind { Wait, Think, Tool, Shell, Silent, Connect, Problem, Ask, Reply, Prepare }

internal data class StreamPhase(val kind: StreamKind, val started: Long, val activity: SessionActivity, val key: String) {
    fun elapsed(now: Long) = (now - started).coerceAtLeast(0L)
    fun shown(now: Long) = if (kind == StreamKind.Wait && elapsed(now) >= 10_000) StreamKind.Silent else kind
}

internal fun streamPhase(live: SessionLive, turn: Turn?, connecting: Boolean, now: Long): StreamPhase? {
    if (!live.running) return null
    val active = turn?.takeIf { it.status == TurnStatus.Running }
    val activity = sessionActivity(live, active)
    val tool = activity.tool
    val frame = live.assistantPreview
    val last = active?.blocks?.lastOrNull()
    val latest = live.events.lastOrNull()
    val kind = when {
        live.hasActionCard || live.waitingForUnlock -> StreamKind.Ask
        live.waitingForNetwork -> StreamKind.Connect
        connecting && live.hostId != null -> StreamKind.Connect
        live.startingEngine -> StreamKind.Prepare
        tool != null -> if (tool.isShell) StreamKind.Shell else StreamKind.Tool
        activity.kind == SessionActivityKind.Replying -> StreamKind.Reply
        frame?.thinking == true -> StreamKind.Think
        frame != null -> StreamKind.Wait
        latest?.type == "llm/retry-started" -> StreamKind.Prepare
        last is Block.Tool && last.state in setOf(ToolState.Error, ToolState.Rejected, ToolState.Stopped) &&
            latest?.type != "step/start" -> StreamKind.Problem
        last is Block.Reasoning && latest?.type != "step/start" -> StreamKind.Think
        else -> StreamKind.Wait
    }
    val start = live.runStartedAt ?: active?.startTime ?: now
    val began = when (kind) {
        StreamKind.Shell, StreamKind.Tool -> tool?.startTime
        StreamKind.Ask, StreamKind.Connect, StreamKind.Prepare -> now
        else -> frame?.phaseStartedAt?.takeIf { it > 0 } ?: latest?.time?.takeIf { it >= start }
            ?: (last as? Block.Tool)?.endTime
    } ?: start
    val id = when (kind) {
        StreamKind.Ask -> live.approval?.requestKey ?: live.question?.requestKey ?: live.permission?.requestKey ?: live.takeover?.requestKey
        StreamKind.Tool, StreamKind.Shell -> tool?.key
        else -> frame?.attemptId ?: last?.key
    }
    return StreamPhase(kind, began.coerceAtMost(now), activity, "${live.sessionId}/${live.runStartedAt}/$kind/$id")
}

internal data class ProcessTotals(val tools: Int, val commands: Int, val thoughts: Int)

internal fun processTotals(blocks: List<Block>): ProcessTotals {
    var tools = 0
    var commands = 0
    var thoughts = 0
    blocks.forEach {
        when (it) {
            is Block.Tool -> if (it.isShell) commands++ else tools++
            is Block.Reasoning -> thoughts++
            else -> Unit
        }
    }
    return ProcessTotals(tools, commands, thoughts)
}

internal fun recentSteps(process: List<Block>, current: String?): List<Block> =
    process.asReversed().asSequence().filter {
        it.key != current && (it is Block.Reasoning || it is Block.Tool && it.state != ToolState.Running)
    }.take(2).toList().asReversed()

private val rawPrefix = Regex("""^(?:Error:\s*)?(?:\[[^\]\n]{1,70}]\s*)?""", RegexOption.IGNORE_CASE)
internal fun shortFailure(raw: String?): String? = raw?.take(1200)?.trim()?.replaceFirst(rawPrefix, "")
    ?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }?.take(360)
