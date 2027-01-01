package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.ecosystem.JianSpace
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.Risk
import kotlinx.serialization.json.JsonObject

/** One entry of a session's event log: a dsh `session.event`, or an app-local `app/...` record. */
data class LoggedEvent(val seq: Long, val type: String, val time: Long, val data: JsonObject)

data class PendingApproval(
    val requestKey: String,
    val sessionId: String,
    val toolName: String,
    val callId: String?,
    val reason: String?,
    val arguments: String?,
    val risk: Risk,
    /** dsh shows 始终允许 only when the host offers it; we offer a per-session grant except for dangerous tools. */
    val canAlwaysAllow: Boolean,
)

data class PendingQuestion(
    val requestKey: String,
    val sessionId: String,
    val questions: List<Question>,
    val jianSpaceCard: Boolean = false,
    val localPreview: android.graphics.Bitmap? = null,
    val showPage: (() -> Unit)? = null,
) {
    data class Option(val label: String, val description: String?)
    data class Question(
        val id: String,
        val header: String?,
        val text: String,
        val detail: String?,
        val options: List<Option>,
        val multi: Boolean,
        val allowCustom: Boolean = true,
    )
}

/** A device tool hit a missing Android permission; the call is held until the user grants or declines. */
data class PendingPermission(
    val requestKey: String,
    val sessionId: String,
    val toolName: String,
    /** PermissionCatalog id, or null when only a description is known (e.g. Shizuku). */
    val permissionId: String?,
    val what: String,
)

/**
 * A step the agent hands to the user (login, captcha, payment, protected page…). [Asking]: 我来处理 / 跳过;
 * [HandedOver]: the app is on the user's screen ([moved]) — 处理好了 / 我自己做完了 / 不做了.
 */
data class PendingTakeover(
    val requestKey: String,
    val sessionId: String,
    val toolName: String,
    val reason: String,
    /** login / captcha / payment / secure_page / choose / other. */
    val kind: String = "other",
    val stage: Stage = Stage.Asking,
    val moved: Boolean = false,
) {
    enum class Stage { Asking, HandedOver }
}

/** The user's answers on the takeover card, in card order. */
enum class TakeoverAnswer { Start, Skip, Handled, DoneByUser, Abort }

data class QueuedMessage(val id: String, val text: String, val space: JianSpace? = null)

/**
 * A message sent into the running turn (插话发送 / 立即发送, ENGINE-CONTRACT §2 `mode: 'steer'`). Shown
 * as pending until dsh logs it as the turn's next `user/message` (`data.id` == [messageId], known
 * once the engine accepted it); [images]: attached image count, for the pending bubble.
 */
data class SteerMessage(val id: String, val text: String, val images: Int = 0, val messageId: String? = null, val space: JianSpace? = null)

/** In-memory preview of one model attempt, before the logged assistant message arrives. */
data class AssistantReplyPreview(val attemptId: String, val turn: Int, val step: Int, val text: String = "",
    val thinking: Boolean = false, val phaseStartedAt: Long = 0L, val publicSummary: String = "",
    val firstResponseAt: Long? = null, val lastContentAt: Long? = null)

internal fun SessionLive.withAssistantFrame(params: JsonObject, now: Long = System.currentTimeMillis()): SessionLive {
    val id = params.s("attemptId")?.takeIf { it.isNotBlank() } ?: return this
    return when (params.s("phase")) {
        "start" -> {
            val turn = params.i("turn") ?: return this
            val step = params.i("step") ?: return this
            copy(assistantPreview = AssistantReplyPreview(id, turn, step, phaseStartedAt = now))
        }
        "thinking" -> {
            val preview = assistantPreview?.takeIf { it.attemptId == id } ?: return this
            // The Android bridge supplies text only for explicitly public summary deltas.
            val delta = params.s("text").orEmpty()
            val starting = !preview.thinking && preview.text.isEmpty()
            if (!starting && delta.isEmpty()) return this
            copy(assistantPreview = preview.copy(publicSummary = preview.publicSummary + delta, thinking = preview.text.isEmpty(),
                phaseStartedAt = if (starting) now else preview.phaseStartedAt,
                firstResponseAt = preview.firstResponseAt ?: now,
                lastContentAt = if (delta.isNotEmpty()) now else preview.lastContentAt))
        }
        "append" -> {
            val preview = assistantPreview?.takeIf { it.attemptId == id } ?: return this
            val text = params.s("text")?.takeIf { it.isNotEmpty() } ?: return this
            copy(assistantPreview = preview.copy(text = preview.text + text, thinking = false,
                phaseStartedAt = if (preview.text.isEmpty()) now else preview.phaseStartedAt,
                firstResponseAt = preview.firstResponseAt ?: now, lastContentAt = now))
        }
        // Settlement events clear this preview. Keeping it here also covers a lost terminal event.
        "end" -> this
        else -> this
    }
}

/** Live state of one session: the persisted log plus everything that only exists while the app runs. */
data class SessionLive(
    val sessionId: String,
    val title: String = "",
    val events: List<LoggedEvent> = emptyList(),
    val running: Boolean = false,
    /** Set when this session's run is waiting for the engine process to come up. */
    val startingEngine: Boolean = false,
    val runStartedAt: Long? = null,
    /**
     * The card shown in the composer slot: the oldest pending request of each kind. Requests can
     * overlap (parallel read tools, subagents), so every kind is a FIFO ([approvals], ...) and the
     * head is mirrored here; always change them through [withPending] / [withoutPending].
     */
    val approval: PendingApproval? = null,
    val question: PendingQuestion? = null,
    val permission: PendingPermission? = null,
    val takeover: PendingTakeover? = null,
    val approvals: List<PendingApproval> = emptyList(),
    val questions: List<PendingQuestion> = emptyList(),
    val permissions: List<PendingPermission> = emptyList(),
    val takeovers: List<PendingTakeover> = emptyList(),
    val waitingForUnlock: Boolean = false,
    /** The turn failed for lack of network; the session waits to be continued once the phone is back online (SessionStore.waitForNetwork). */
    val waitingForNetwork: Boolean = false,
    val queue: List<QueuedMessage> = emptyList(),
    /** Sent into the running turn, not yet logged by dsh (shown as pending bubbles under the stream). */
    val steers: List<SteerMessage> = emptyList(),
    /** Queued messages handed back to the composer after the run ended without sending them (stop / failure). */
    val restoredDraft: String? = null,
    val preset: PermissionPreset = PermissionPreset.Default,
    /** Null means follow Settings; a stored per-chat choice is never changed implicitly. */
    val presetOverride: PermissionPreset? = null,
    /** The conversation's own model (#53) from the row (or picked for a new conversation); null = the settings default. */
    val model: SessionModel? = null,
    val exists: Boolean = false,
    /** Remote mode (#51): the host whose dsh runs this conversation (row value, or the workspace of a new one); null = this phone. */
    val hostId: String? = null,
    val assistantPreview: AssistantReplyPreview? = null,
    val pendingSince: Long? = null,
    val unlockSince: Long? = null,
) {
    val hasPendingRequest: Boolean get() = approvals.isNotEmpty() || questions.isNotEmpty() || permissions.isNotEmpty() || takeovers.isNotEmpty()

    /** Appends a pending request of any kind to its FIFO. */
    fun withPending(request: Any): SessionLive = when (request) {
        is PendingApproval -> copy(approvals = approvals + request)
        is PendingQuestion -> copy(questions = questions + request)
        is PendingPermission -> copy(permissions = permissions + request)
        is PendingTakeover -> copy(takeovers = takeovers + request)
        else -> error("not a pending request: $request")
    }.synced()

    /** Removes the pending request [requestKey] (of whatever kind); the next one, if any, becomes the visible card. */
    fun withoutPending(requestKey: String): SessionLive = copy(
        approvals = approvals.filterNot { it.requestKey == requestKey },
        questions = questions.filterNot { it.requestKey == requestKey },
        permissions = permissions.filterNot { it.requestKey == requestKey },
        takeovers = takeovers.filterNot { it.requestKey == requestKey },
    ).synced()

    /** Replaces a pending takeover in place (its card moves to the next stage). */
    fun withTakeover(t: PendingTakeover): SessionLive = copy(takeovers = takeovers.map { if (it.requestKey == t.requestKey) t else it }).synced()

    fun withoutAnyPending(): SessionLive = copy(approvals = emptyList(), questions = emptyList(), permissions = emptyList(), takeovers = emptyList()).synced()

    /**
     * The run is over without having sent its queued messages (stop, failure, engine loss): the
     * session goes idle and the queue moves back into the composer instead of firing later, after
     * whatever the user sends next. Steers the model never saw go back first (the resumed engine
     * drops them, ENGINE-CONTRACT §2).
     */
    fun idle(): SessionLive = copy(
        running = false, startingEngine = false, runStartedAt = null, waitingForUnlock = false, waitingForNetwork = false, queue = emptyList(), steers = emptyList(),
        assistantPreview = null,
        restoredDraft = (listOfNotNull(restoredDraft) + steers.map { it.text } + queue.map { it.text }).joinToString("\n\n").ifEmpty { null },
    )

    fun withSteer(s: SteerMessage): SessionLive = copy(steers = steers + s)

    /** The engine accepted steer [id] as [messageId]; already logged (its `user/message` came first) means delivered. */
    fun steerAccepted(id: String, messageId: String?): SessionLive =
        if (messageId != null && events.any { it.isUserMessage(messageId) }) copy(steers = steers.filterNot { it.id == id })
        else copy(steers = steers.map { if (it.id == id) it.copy(messageId = messageId) else it })

    /** [e] was just logged: a steer it carries is now part of the conversation (no second bubble). */
    fun withLogged(e: LoggedEvent): SessionLive {
        if (e.type != "user/message" || steers.isEmpty()) return this
        val id = e.data.s("id") ?: return this
        return if (steers.none { it.messageId == id }) this else copy(steers = steers.filterNot { it.messageId == id })
    }

    /**
     * Steers [ids] will not reach the running turn (the engine refused one, or was lost): they move
     * to the front of the queue, still visible, and go out as the next turn.
     */
    fun steersQueued(ids: Collection<String> = steers.map { it.id }): SessionLive {
        val moved = steers.filter { it.id in ids }
        if (moved.isEmpty()) return this
        return copy(steers = steers - moved.toSet(), queue = moved.map { QueuedMessage(it.id, it.text, it.space) } + queue)
    }

    private fun LoggedEvent.isUserMessage(messageId: String) = type == "user/message" && data.s("id") == messageId

    private fun synced(): SessionLive {
        val next = copy(approval = approvals.firstOrNull(), question = questions.firstOrNull(),
            permission = permissions.firstOrNull(), takeover = takeovers.firstOrNull())
        return next.copy(pendingSince = when {
            !next.hasPendingRequest -> null
            next.pendingKey == pendingKey -> pendingSince
            else -> System.currentTimeMillis()
        })
    }

    private val pendingKey get() = takeover?.requestKey ?: approval?.requestKey ?: permission?.requestKey ?: question?.requestKey
}

/** What the sidebar status slot shows (dsh StateDot precedence). */
enum class RowStatus { Approval, Question, Running, Idle }
