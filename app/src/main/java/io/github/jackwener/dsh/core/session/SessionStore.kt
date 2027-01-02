package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.mainchat.ChatRecords
import android.content.Context
import io.github.jackwener.dsh.core.ecosystem.JianBrowserClient
import io.github.jackwener.dsh.core.ecosystem.JianBrowserTask
import io.github.jackwener.dsh.core.ecosystem.JianSpace
import io.github.jackwener.dsh.core.ecosystem.spaceAnswerOnly
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.browser.BrowserAttachmentApproval
import io.github.jackwener.dsh.core.browser.BrowserAttachmentOffer
import io.github.jackwener.dsh.core.browser.BrowserController
import io.github.jackwener.dsh.core.browser.BrowserFailure
import io.github.jackwener.dsh.core.browser.DOWNLOAD_DIRECTORY
import io.github.jackwener.dsh.core.capability.CapabilityHub
import io.github.jackwener.dsh.core.capability.ShotStore
import io.github.jackwener.dsh.core.capability.tools.AgentExportTools
import io.github.jackwener.dsh.core.capability.tools.BrowserTools
import io.github.jackwener.dsh.core.workspace.WorkspaceBinding
import io.github.jackwener.dsh.core.data.EventEntity
import io.github.jackwener.dsh.core.data.RuleDao
import io.github.jackwener.dsh.core.data.SessionDao
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.data.promptStyle
import io.github.jackwener.dsh.core.data.skinBooks
import io.github.jackwener.dsh.core.engine.EngineBackgroundStartException
import io.github.jackwener.dsh.core.engine.EngineDiagnostics
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.engine.EngineMetrics
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.engine.JsonRpcPeer
import io.github.jackwener.dsh.core.remote.PhoneModels
import io.github.jackwener.dsh.core.remote.PeerLinks
import io.github.jackwener.dsh.core.remote.PeerCall
import io.github.jackwener.dsh.core.remote.PeerResult
import io.github.jackwener.dsh.core.remote.confirmPhoneModel
import io.github.jackwener.dsh.core.remote.DesktopFailure
import io.github.jackwener.dsh.core.engine.TurnWakeLock
import io.github.jackwener.dsh.core.engine.EngineStartException
import io.github.jackwener.dsh.core.engine.JsonRpcException
import io.github.jackwener.dsh.core.engine.NoCredentialsException
import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.engine.RouteUnavailableException
import io.github.jackwener.dsh.core.engine.SdkEngine
import io.github.jackwener.dsh.core.remote.RemoteEngine
import io.github.jackwener.dsh.core.remote.RemoteEngines
import io.github.jackwener.dsh.core.remote.RemoteErrors
import io.github.jackwener.dsh.core.remote.RemoteException
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.model.ruleIdOfSession
import io.github.jackwener.dsh.core.model.requiresAttendedSend
import io.github.jackwener.dsh.core.platform.AppVisibility
import io.github.jackwener.dsh.core.platform.Connectivity
import io.github.jackwener.dsh.core.platform.DeferredRuns
import io.github.jackwener.dsh.core.platform.Notifications
import io.github.jackwener.dsh.core.platform.Workspace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

enum class ApprovalOutcome { AllowOnce, AllowTurn, Reject }

internal fun LoggedEvent.recordEngineUsage(metrics: EngineMetrics, generation: Int, local: Boolean, appended: Boolean) {
    if (local && appended && type == "assistant/message" && !isReplacement()) {
        metrics.recordUsage(generation, Usage.of(data.o("usage")))
    }
}

/** The engine refused a conversation's model route (`android/session/model`, #53). */
class SessionModelRefused(val label: String, message: String, cause: Throwable) : Exception(message, cause)

internal fun isBrowserContinue(text: String) = when (text.trim().trimEnd('。', '.', '!', '！').lowercase()) {
    "继续", "继续吧", "continue", "resume", "归还控制", "交还控制", "交还ai控制", "交还 ai 控制" -> true
    else -> false
}

internal fun pendingSessionDirectory(projectRoot: String?, chosen: String?): String? {
    if (projectRoot == null) return chosen
    return chosen?.takeIf { Workspace.inside(java.io.File(projectRoot), java.io.File(it)) } ?: projectRoot
}

internal fun requireMovableSession(row: SessionEntity?, live: SessionLive?) {
    checkNotNull(row) { "对话已不存在" }
    check(row.hostId == null && live?.hostId == null) { "远程对话不能移动到本机项目" }
    check(SessionVisibility.listed(row) && '/' !in row.id && ruleIdOfSession(row.id) == null) { "只能移动本机普通对话" }
    check(!row.running && live?.let {
        it.running || it.startingEngine || it.waitingForNetwork || it.waitingForUnlock ||
            it.hasPendingRequest || it.queue.isNotEmpty() || it.steers.isNotEmpty()
    } != true) { "请先结束对话中的任务，再移动对话" }
}

/**
 * Sessions: sends prompts, persists every `session.event` (plus app-local error/stop records) as
 * the log used to reconstruct the conversation, keeps the app-side
 * message queue, and answers dsh's server requests (approvals, user questions) and the
 * capability layer's just-in-time permission requests.
 */
@Singleton
class SessionStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: EngineManager,
    private val dao: SessionDao,
    private val rules: RuleDao,
    private val settings: SettingsRepository,
    private val capabilities: CapabilityHub,
    private val wakeLock: TurnWakeLock,
    /** `android.ext.*` notifications (plugin progress / changes / notices) go to 设置 → 扩展. */
    private val extensions: dagger.Lazy<io.github.jackwener.dsh.core.extensions.ExtensionsRepository>,
    /** Remote mode (#51): conversations of a host run on that computer's dsh, everything else on [engine]. */
    private val remotes: RemoteEngines,
    val workspaces: io.github.jackwener.dsh.core.workspace.WorkspaceRepository,
    private val agentExport: io.github.jackwener.dsh.core.workspace.AgentExport,
    val workspaceChanges: io.github.jackwener.dsh.core.workspace.WorkspaceChanges,
    val conversationInstructions: io.github.jackwener.dsh.core.workspace.ConversationInstructions,
    private val checkpoints: SessionCheckpoints,
    private val jianBrowser: dagger.Lazy<JianBrowserClient>,
    private val browser: BrowserController,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> android.util.Log.e(TAG, "session task crashed", e) })
    private val states = SessionStates { turnGrants.containsKey(it) }
    private val recoveryText by lazy { io.github.jackwener.dsh.core.readPromptDefaults(context, "recovery.json") }
    private fun recoveryPrompt(key: String) = APP_PROMPT_PREFIX + recoveryText.getString(key)
    private val loadLock = Mutex()
    private val presetLock = Mutex()
    // The first prompt has no resumedIn entry yet. Track the channel that actually took the preset.
    private val permissionGeneration = ConcurrentHashMap<String, Int>()
    private val approvals = ConcurrentHashMap<String, CompletableDeferred<ApprovalOutcome>>()
    private val browserTasks = ConcurrentHashMap<String, JianBrowserTask>()
    private val spaceCards = ConcurrentHashMap<String, CompletableDeferred<JianSpace?>>()
    private val questions = ConcurrentHashMap<String, CompletableDeferred<JsonElement>>()
    private val permissions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val systemPermissionRequests = PendingSystemPermissions()
    private val takeovers = ConcurrentHashMap<String, CompletableDeferred<TakeoverAnswer>>()
    /**
     * Sessions whose task was already continued automatically once (after an engine loss or an
     * offline failure). Kept across the continuation turn and after it, so a continuation that
     * fails again can never arm another one; cleared only when the user starts a new task (a
     * non-app prompt on an idle or network-waiting session, 重试) or stops the run.
     */
    private val autoContinued = ConcurrentHashMap.newKeySet<String>()
    private val turnGrants = ConcurrentHashMap<String, MutableSet<Pair<Long, String>>>()
    /** sessionId -> engine generation it was last resumed/created in. */
    private val resumedIn = ConcurrentHashMap<String, Int>()
    /** 工作目录 chosen for conversations that have not reached the engine yet (#76); sent before their first prompt. */
    private val _pendingWorkingDirectories = MutableStateFlow<Map<String, String>>(emptyMap())
    val pendingWorkingDirectories: StateFlow<Map<String, String>> = _pendingWorkingDirectories
    private val logSeqs = LogSeqs()
    private val localSeq = AtomicLong(-System.currentTimeMillis())
    /** Prompt attempts per session; an `app/error` is reported once per attempt (see [appendLocal]). */
    private val attempts = ConcurrentHashMap<String, Int>()
    private val errorReported = ConcurrentHashMap<String, Int>()
    /** viewer (a conversation screen) -> the session it shows. */
    private val viewers = ConcurrentHashMap<Any, String>()
    /**
     * Root sessions the app owns (a row it wrote, see [SessionVisibility]); only these and their
     * subagents (`root/child`) get a [status] entry. Plugins' background sessions run in the same
     * engine but must not drive the sidebar, the floating ball or the "running" notification's tap.
     */
    private val ownedRoots = ConcurrentHashMap.newKeySet<String>()

    /** Conversations deleted in this process: their ids are never prompted again (see [deleted]). */
    private val deletedIds = ConcurrentHashMap.newKeySet<String>()
    // Serialize only work admitted to the local SDK; a stop may invalidate Android preflight
    // while the engine is starting, without blocking or changing any other conversation.
    private class LocalDispatch {
        val lock = Mutex()
        val stopEpoch = AtomicLong()
        @Volatile var cancelling = false
        @Volatile var engineIdle = false
        @Volatile var noticesDrained = CompletableDeferred<Unit>()
    }
    private val localDispatch = ConcurrentHashMap<String, LocalDispatch>()
    private fun localDispatchFor(id: String) = localDispatch.computeIfAbsent(id) { LocalDispatch() }

    private suspend fun <T : Any> dispatchPrompt(id: String, local: LocalDispatch?, epoch: Long, block: suspend () -> T): T? {
        if (local == null) return block()
        return local.lock.withLock {
            if (local.cancelling || local.stopEpoch.get() != epoch || id in deletedIds) null else block()
        }
    }
    private val _deleted = MutableSharedFlow<String>(extraBufferCapacity = 16)
    /**
     * A conversation was deleted. A screen showing it moves to a new one: the engine keeps the deleted
     * session's log, so a message under the same id would continue it, or fail after an engine restart (#57).
     */
    val deleted: SharedFlow<String> = _deleted.asSharedFlow()

    private val _status = MutableStateFlow<Map<String, RowStatus>>(emptyMap())
    /** Live sidebar status per session (approval / question / running). */
    val status: StateFlow<Map<String, RowStatus>> = _status.asStateFlow()

    /** The session list (drawer, quick panel): [SessionVisibility.listed], the rule notifications share. */
    val conversations: Flow<List<SessionEntity>> = dao.observeTopLevel()
        .map { rows -> Forks.listed(rows.filter(SessionVisibility::listed)) }
        .shareIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)
    private val taskStates = MutableStateFlow<Map<String, TaskPhase?>>(emptyMap())
    private val recoveryReady = CompletableDeferred<Unit>()
    private val queueSizes = MutableStateFlow<Map<String, Int>>(emptyMap())
    private fun reportQueue(s: SessionLive) {
        queueSizes.update { if (s.queue.isEmpty()) it - s.sessionId else it + (s.sessionId to s.queue.size) }
    }
    val tasks: Flow<List<SessionTask>> = combine(conversations, dao.observeTaskEnds(), taskStates, queueSizes) { rows, ends, active, queues ->
        val byId = ends.associateBy { it.sessionId }
        rows.filter { !it.archived && it.hostId == null }.mapNotNull { row ->
            val end = byId[row.id]
            val data = end?.takeIf { it.type != "user/message" }?.taskData()
            val phase = active[row.id] ?: end?.let { taskPhase(it, data) } ?: return@mapNotNull null
            SessionTask(row, phase, end?.time ?: row.updatedAt, end?.seq,
                paused = phase == TaskPhase.Interrupted && end?.isPausedTask() == true,
                queued = queues[row.id] ?: 0,
                agents = active.count { (id, status) -> id.startsWith(row.id + "/") && status != null },
                startedAt = states[row.id]?.value?.runStartedAt?.takeIf { active[row.id] != null },
                turn = data?.l("turn"))
        }.sortedWith(compareBy<SessionTask> { it.phase !in setOf(TaskPhase.Running, TaskPhase.Waiting, TaskPhase.Offline) }
            .thenByDescending { it.updatedAt })
    }

    /** Source links for explicit forks and retries. Editing does not expose a version history. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun lineage(sessionId: String): Flow<Lineage> = dao.observe(sessionId).flatMapLatest { row ->
        val kind = ForkKind.of(row?.forkKind)
        val source = row?.forkOf?.takeIf { kind != ForkKind.Edit }?.let { dao.observe(it) } ?: kotlinx.coroutines.flow.flowOf(null)
        combine(source, dao.observeForks(sessionId)) { src, forks ->
            Lineage(kind, src, forks.firstOrNull { !it.archived && ForkKind.of(it.forkKind) == ForkKind.Retry })
        }
    }

    init {
        // Rows still marked running belong to a previous app process (both processes died): the
        // turn is gone, so show it as interrupted with 继续 rather than silently idle.
        scope.launch {
            try {
                val running = dao.running()
                val mainExit = if (running.isEmpty()) null else EngineDiagnostics.lastMainExit(context)
                running.forEach { row ->
                    dao.setRunning(row.id, false)
                    if (row.parentId == null) appendLocal(row.id, "app/error", buildJsonObject {
                        put("kind", "engine_lost")
                        val code = mainExit?.takeIf { it.time >= row.updatedAt }?.code
                        if (code != null) put("code", code)
                        put("message", context.getString(when (code) {
                            "PACKAGE_UPDATED" -> R.string.err_interrupted_update
                            "PERMISSION_CHANGE" -> R.string.err_interrupted_permission
                            else -> R.string.err_interrupted_previous
                        }))
                    })
                }
                removeSupersededEdits()
            } finally { recoveryReady.complete(Unit) }
        }
        scope.launch { settings.defaultPermissions.collect { refreshPermissionDefaults() } }
    }
    internal val lanFiles get() = remotes.lanFiles
    internal val peerLinks = io.github.jackwener.dsh.core.remote.PeerLinks(remotes)
    internal suspend fun handlePhoneCall(id: String, link: PeerLinks.Link, call: PeerCall,
        foreground: () -> Boolean, confirm: suspend () -> Boolean): PeerResult {
        val rejected = PeerResult("rejected","not_permitted")
        suspend fun active(): Boolean {
            val row = dao.get(id) ?: return false
            return link.phoneTools && peerLinks.links.value[id] === link && row.parentId == null && row.hostId == null &&
                row.ruleId == null && ruleIdOfSession(id) == null && id !in deletedIds && !flowOf(id).value.running &&
                foreground()
        }
        if (!active()) return rejected
        val initial = currentPermission(id)
        if (call.write) {
            if (initial == PermissionPreset.ReadOnly) return rejected
            capabilities.peerDisplayIssue()?.let { return PeerResult("failed", it) }
            if (call.action == "screen_scroll" && capabilities.peerScreenPackage(id) != call.app)
                return PeerResult("failed", "agent_app_not_visible")
        }
        val confirmed = call.write && initial == PermissionPreset.Ask && confirm()
        if (!call.permitted(initial,confirmed) || !active()) return rejected
        if (!peerLinks.verifyCall(id,link,call)) return PeerResult("rejected","link_expired")
        val result = capabilities.peerInvoke(call.invocation(id)) {
            call.permitted(currentPermission(id),confirmed) && active() &&
                (call.action != "screen_scroll" || capabilities.peerScreenPackage(id) == call.app)
        }
        if (!active()) return PeerResult("unknown","chat_changed")
        return call.summary(result,if (call.write) capabilities.peerScreenPackage(id) else null)
    }
    // Resolve the target before using the ordinary conversation approval. No second device prompt.
    internal suspend fun approveComputerWrite(id: String, callId: String, tool: String, reason: String): Boolean {
        if (notebookPrompt(id) == null) return false
        val result = approve(buildJsonObject {
            put("sessionId", id)
            put("callId", callId)
            put("toolName", tool)
            put("reason", reason)
        })
        return result == "allowed-once" && allowsDeviceMutation(id) && notebookPrompt(id) != null
    }

    internal suspend fun cooperate(id: String, callId: String, op: String, args: JsonObject): String? {
        val link = peerLinks.links.value[id] ?: return null
        if (notebookPrompt(id) == null) return null
        if (op !in setOf("read", "info") && !approveComputerWrite(id, callId, "peer_send",
                "向 ${link.title} 提交协作请求，电脑可能执行任务。\n$args")) return null
        return try {
            peerLinks.exchange(id, link, op, args) { scope, text, reply ->
                io.github.jackwener.dsh.core.magpie.MagpieGateway.from(context).peerPrivacy(scope, text, reply)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }
    }

    internal suspend fun notebookPrompt(id: String): String? {
        val row = dao.get(id) ?: return null
        val live = states[id]?.value ?: return null
        if (!live.running || row.parentId != null || row.hostId != null || row.ruleId != null || ruleIdOfSession(id) != null) return null
        return live.events.notebookPromptText()
    }

    internal val fastRoutes = ConcurrentHashMap<String, Pair<String, String>>()
    private val memoryTurns = ConcurrentHashMap<String, MemoryAccess>()
    internal suspend fun memoryAccess(id: String, write: Boolean = false): MemoryAccess? {
        val grant = memoryTurns[id] ?: return null
        val text = notebookPrompt(id) ?: return null
        if (write && (!allowsDeviceMutation(id) || !ChatRecords.writable(context) ||
            !io.github.jackwener.dsh.core.mainchat.memoryStatement(text))) return null
        return grant.takeIf { id !in deletedIds && ChatRecords.readable(context) && memoryTurns[id] === grant &&
            attempts[id] == grant.attempt && workspaces.state.value.memorySpace(id, grant.attempt) == grant }
    }

    fun observeSession(id: String): Flow<SessionEntity?> = dao.observe(id)
    fun observeChildren(id: String) = dao.observeChildren(id)

    private suspend fun refreshPermissionDefaults() {
        presetLock.withLock {
            val default = settings.defaultPermission()
            val changed = mutableListOf<SessionLive>()
            for (state in states.values) {
                val live = state.value
                val id = live.sessionId
                if (!usesLocalPermissionDefault(id, live.hostId) || live.presetOverride != null || live.preset == default) continue
                state.update { it.copy(preset = default) }
                // Changing a global default must not approve an already displayed action.
                revokeSessionApprovals(state.value)
                changed.add(state.value)
            }
            for (live in changed) syncActivePermission(live)
        }
    }

    suspend fun state(sessionId: String): StateFlow<SessionLive> = flowOf(sessionId)

    private suspend fun flowOf(sessionId: String): MutableStateFlow<SessionLive> = states[sessionId] ?: loadLock.withLock {
        states[sessionId]?.let { return it }
        val entity = dao.get(sessionId)
        if (entity != null && entity.parentId == null) ownedRoots += sessionId
        // Parsing a long log (tool results included) is real work: never on the caller's (often Main) thread.
        var events = dao.readHistory(sessionId)
        val checkpoint = checkpoints.read(sessionId)
        checkpoint?.partial?.takeUnless { it.settled(events) }?.let { partial ->
            val data = buildJsonObject { put("partialReply", partial.text); put("turn", partial.turn); put("step", partial.step) }
            val recovered = LoggedEvent(localSeq.decrementAndGet(), "app/recovered", System.currentTimeMillis(), data)
            if (entity != null) dao.insertEvent(EventEntity(sessionId, recovered.seq, recovered.type, data.toString(), recovered.time))
            events = events + recovered
        }
        if (entity != null && entity.hostId == null && events.any { it.seq >= 0 } && workspaces.binding(sessionId) == null) {
            runCatching { workspaces.ensure(sessionId, Projector.workingDirectory(events) ?: Workspace.home(context).path) }
                .onFailure { android.util.Log.w(TAG, "legacy workspace unavailable", it) }
        }
        val title = entity?.title.orEmpty()
        presetLock.withLock {
            val explicit = entity?.preset?.let { PermissionPreset.of(it) }
            val actual = initialPermission(explicit, settings.defaultPermission(), entity?.hostId)
            android.util.Log.i(TAG, "session $sessionId loaded: preset ${actual.id} (${if (explicit != null) "session row" else "settings default"})")
            MutableStateFlow(SessionLive(sessionId, title, events, running = false, preset = actual, presetOverride = explicit,
                model = SessionModels.of(entity), exists = entity != null, hostId = entity?.hostId,
                restoredDraft = checkpoint?.restoredDraft(events)))
                .also { states[sessionId] = it }
        }
    }

    private suspend fun mutate(sessionId: String, f: (SessionLive) -> SessionLive) = mutate(flowOf(sessionId), f)

    private suspend fun mutate(flow: MutableStateFlow<SessionLive>, f: (SessionLive) -> SessionLive) {
        val previous = flow.getAndUpdate(f)
        val s = flow.value
        val sessionId = s.sessionId
        if (previous.running && !s.running && s.hostId == null) {
            endBrowserTask(sessionId)
            val displayOwner = sessionId.substringBefore('/')
            capabilities.releaseScreenAfterTurn(displayOwner) {
                states.values.none { state ->
                    val other = state.value
                    other.running && other.sessionId.substringBefore('/') == displayOwner && other.sessionId !in deletedIds
                }
            }
        }
        checkpoints.capture(s)
        states.refresh(flow)
        reportQueue(s)
        taskStates.update { it + (sessionId to taskPhase(s)) }
        val st = when {
            s.approvals.isNotEmpty() || s.permissions.isNotEmpty() || s.takeovers.isNotEmpty() -> RowStatus.Approval
            s.questions.isNotEmpty() -> RowStatus.Question
            s.running -> RowStatus.Running
            else -> RowStatus.Idle
        }
        if (sessionId.substringBefore('/') in ownedRoots) _status.update { if (it[sessionId] == st) it else it + (sessionId to st) }
        // CPU stays awake only while some turn is actively running (not while it waits for the user, an unlock or the network).
        if (states.values.any { it.value.running && !it.value.hasPendingRequest && !it.value.waitingForUnlock && !it.value.waitingForNetwork }) wakeLock.hold() else wakeLock.release()
    }

    private fun EventEntity.toLogged() = LoggedEvent(seq, type, time, RpcJson.parseToJsonElement(json) as JsonObject)

    fun hasRunning() = states.values.any { it.value.running }
    internal fun importedSessions(ids: Set<String>) {
        ids.forEach { id -> states.remove(id); resumedIn.remove(id); permissionGeneration.remove(id); turnGrants.remove(id) }
    }
    private val maintenance = java.util.concurrent.atomic.AtomicBoolean()
    private val dataAdmission = Any()
    private var admittedPrompts = 0
    private val movingSessions = mutableSetOf<String>() // guarded by dataAdmission
    suspend fun <T> withDataMaintenance(action: suspend () -> T): T {
        synchronized(dataAdmission) {
            check(!maintenance.get()) { "已有备份或恢复在进行" }
            check(movingSessions.isEmpty()) { "请等待对话移动完成" }
            check(admittedPrompts == 0 && !hasRunning()) { "请先停止正在运行的对话，再备份或恢复" }
            maintenance.set(true)
        }
        try { return action() }
        finally { maintenance.set(false) }
    }

    /** Whether a conversation of [hostId] (null = this phone) runs. */
    fun hasRunning(hostId: String?) = states.values.any { it.value.running && it.value.hostId == hostId }

    /** The runtime of [hostId]'s conversations: this phone's engine (null) or that computer's dsh (#51). */
    internal val phoneModels by lazy { PhoneModels(context) }
    private fun engineOf(hostId: String?): SdkEngine = hostId?.let(remotes::engine) ?: engine

    private val SdkEngine.hostId: String? get() = (this as? RemoteEngine)?.hostId

    /**
     * Where a new conversation runs (the home screen's workspace, #51): [hostId]'s dsh, or this phone (null).
     * Fixed once its row exists: its history lives in that runtime.
     */
    suspend fun setHost(sessionId: String, hostId: String?) {
        if (dao.get(sessionId) != null) return
        val default = settings.defaultPermission()
        mutate(sessionId) {
            if (it.exists || it.hostId == hostId) it
            else it.copy(hostId = hostId, presetOverride = null,
                preset = initialPermission(null, default, hostId))
        }
    }

    /**
     * Runs the engine is executing now. A fresh prompt still waiting for the engine to start is not
     * one, but a running session that is steered (sent to again mid-turn) is: [prompt] leaves its
     * startingEngine unset, so a route change never restarts the engine under it.
     */
    fun hasEngineRuns() = states.values.any { it.value.running && !it.value.startingEngine && it.value.hostId == null }

    fun newSessionId(): String = UUID.randomUUID().toString()
    private val navigation = context.getSharedPreferences("conversation-navigation", Context.MODE_PRIVATE)
    fun lastSessionId(): String? = navigation.getString("last", null)?.takeIf { it.isNotBlank() && it !in deletedIds }

    /**
     * Which session [viewer] (a conversation screen: home, quick panel) shows; null when it goes
     * away. A session counts as seen while any viewer shows it (clears its completed-unread dot); also
     * called again when the screen comes back to the front. Seeing it clears its notification (#43).
     */
    fun setViewing(viewer: Any, sessionId: String?) {
        if (sessionId == null) viewers.remove(viewer) else viewers[viewer] = sessionId
        if (sessionId != null) {
            navigation.edit().putString("last", sessionId).apply()
            runCatching { Notifications.cancelSession(context, sessionId) }
            scope.launch { dao.setUnread(sessionId, false) }
        }
    }

    /**
     * A session the engine runs for someone else ([SessionVisibility]): it reported events, but the app never
     * wrote a row for it (a plugin's background session). Links to it open nothing. A new conversation that
     * is still being created (quick panel 在应用中打开, a deferred run) has no engine events yet and is not one.
     */
    suspend fun isForeign(sessionId: String): Boolean =
        dao.get(sessionId) == null && states[sessionId]?.value?.events?.any { it.seq >= 0 } == true

    private fun isViewed(sessionId: String) = sessionId in viewers.values

    /** The composer took the [SessionLive.restoredDraft]. */
    fun consumeRestoredDraft(sessionId: String) = scope.launch { mutate(sessionId) { it.copy(restoredDraft = null) } }

    // ---- sending ---------------------------------------------------------------------------------

    private val missions = MissionJournal(java.io.File(context.noBackupFilesDir, "plans"))
    internal suspend fun missionState(id: String): StateFlow<Mission?> = missions.state(id)
    private fun taskWorkspace(id: String) = workspaces.binding(id)?.let {
        UUID.nameUUIDFromBytes((it.projectId.orEmpty() + "\n" + it.rootPath).toByteArray()).toString()
    }.orEmpty()

    private suspend fun haltMission(id: String, reason: String, cancel: Boolean = false) {
        if (missions.peek(id)?.active == true) missions.change(id) { it?.takeIf(Mission::active)?.halt(cancel, reason) }
    }

    /** Entry from the two actual composers, never from event replay, a fork, automation or a plugin. */
    internal suspend fun taskAction(id: String, expected: Mission?, action: MissionAction?,
        raw: String = "", value: String = "", images: List<Pair<String,String>> = emptyList(),
        space: JianSpace? = null): Boolean {
        recoveryReady.await()
        val live = flowOf(id).value
        if (live.hostId != null || id in deletedIds || ruleIdOfSession(id) != null || dao.get(id)?.parentId != null) return false
        if (action == MissionAction.Replan && expected?.active == true) {
            if (expected.reviewing || !taskAction(id, expected, MissionAction.Pause)) return false
            val paused = missions.peek(id) ?: return false
            if (paused.ticket != expected.ticket || paused.phase != MissionPhase.Paused || flowOf(id).value.running) return false
            return taskAction(id, paused, action, raw, value, images, space)
        }
        val intent = taskIntent(value)
        val workspace = taskWorkspace(id)
        val next = missions.change(id) { old ->
            if (old != expected && !(old != null && expected != null && old.active && old.ticket == expected.ticket &&
                action in setOf(MissionAction.Cancel, MissionAction.Pause, MissionAction.Promote))) return@change null
            if (old != null && old.workspace.isNotEmpty() && old.workspace != workspace && action != MissionAction.Cancel && !old.terminal) return@change null
            // A finished plan can still have a settling stream. Dismissing it must not stop another turn.
            if (live.running && old?.active != true && action != MissionAction.Cancel) return@change null
            if (action == MissionAction.Replace && intent?.kind != IntentKind.Goal) return@change null
            when {
                action == MissionAction.Replace || (action == null && (old == null || old.terminal)) -> {
                    if (intent == null || intent.body.isBlank() || old?.active == true || old?.uncertain == true || !old?.jobs.isNullOrEmpty()) null
                    else Mission(id, taskSafe(intent.body), intent.kind == IntentKind.Goal, workspace)
                }
                action != null -> old?.transition(action, intent?.body ?: value)
                else -> null
            }
        } ?: return false
        if (action == MissionAction.Cancel || action == MissionAction.Pause) {
            if (expected?.active == true) stopLocalTurn(id, pause = action == MissionAction.Pause)
            return true
        }
        if (action == MissionAction.Promote) {
            engine.sdkIfReady()?.let { sdk ->
                val local = localDispatchFor(id)
                local.lock.withLock {
                    if (missions.peek(id)?.ticket == next.ticket && missions.peek(id)?.active == true)
                        configureMission(sdk, id, next)
                }
            }
            return true
        }
        if (!next.active) return true
        val promptText = raw.ifBlank { context.getString(when {
            next.reviewing -> R.string.pg_replan
            next.verifying -> R.string.pg_verify
            action == MissionAction.Resume -> R.string.pg_resume
            next.goal -> R.string.pg_start
            else -> R.string.pg_execute
        }) }
        var sent = false
        try {
            sent = admittedPrompt(id, promptText, null, images, emptyList(), space, next.ticket)
            return sent
        } finally {
            if (!sent && missions.peek(id)?.ticket == next.ticket) withContext(NonCancellable) { haltMission(id, "interrupted") }
        }
    }

    private suspend fun configureMission(sdk: JsonRpcPeer, id: String, task: Mission?) {
        val answer = sdk.request("android/session/task", buildJsonObject {
            put("sessionId", id)
            put("task", task?.contract() ?: kotlinx.serialization.json.JsonNull)
        }) as? JsonObject
        check(answer != null && answer.s("ticket") == task?.ticket) { context.getString(R.string.pg_sync) }
    }

    private suspend fun logMission(id: String, e: LoggedEvent) {
        val old = missions.peek(id) ?: return
        if (e.type !in setOf("turn/start","tool/call","tool/result",TURN_OUTCOME,"turn/end")) return
        val answer = if (e.type == "turn/end" && old.reviewing) {
            val events = flowOf(id).value.events
            events.asReversed().asSequence().takeWhile { it.type != "turn/start" }
                .firstOrNull { it.type == "assistant/message" && !it.isReplacement() && it.data.b("interrupted") != true }
                ?.let { textOf(it.data.o("message")?.get("content")) }.orEmpty()
        } else ""
        missions.change(id) { current -> current?.takeIf { it.ticket == old.ticket }?.record(e, answer) }
    }

    /**
     * User send from the composer. While a run is active the message waits in the app-side queue
     * (dsh 排队发送) unless [now] is set (插话发送) or it carries images: then it is steered into the
     * running turn ([steer]).
     */
    suspend fun send(sessionId: String, text: String, images: List<Pair<String, String>> = emptyList(), now: Boolean = false,
                     space: JianSpace? = null, fromDive: Boolean = false): Boolean {
        // The session's preset is the store's (row value, or the settings default for a new id;
        // setPreset changes it): a caller's copy can belong to the previously shown session.
        val flow = flowOf(sessionId)
        val live = flow.value
        if (!fromDive && live.hostId == null && images.isEmpty() && space == null && isBrowserContinue(text)) {
            // browser_login is already waiting in this turn. Do not queue a second turn.
            if (browser.resumeAgent(sessionId) && live.running) return true
        }
        if (live.running && space != null) {
            val card = live.question?.takeIf { it.jianSpaceCard }
            if (card != null && images.isEmpty() && spaceCards[card.requestKey]?.complete(space) == true) return true
            val task = browserTasks[sessionId]
            if (images.isEmpty() && spaceAnswerOnly(text) && task?.specify(space) == true) return true
            if (now || images.isNotEmpty()) task?.specify(space)
        }
        if (!now && images.isEmpty() && flow.enqueueWhileRunning(QueuedMessage(UUID.randomUUID().toString(), text, space))) {
            checkpoints.capture(flow.value); reportQueue(flow.value)
            return true
        }
        if (!flow.value.steerable) return prompt(sessionId, text, images = images, space = space)
        return steer(sessionId, text, images, space)
    }

    // A displayed queue always belongs to a loaded session. Never reload a deleted session on a stale tap.
    private fun takeQueued(sessionId: String, id: String, sendNow: Boolean): QueuedMessage? {
        val flow = states[sessionId] ?: return null
        val message = flow.takeQueued(id, sendNow)
        states.refresh(flow)
        checkpoints.capture(flow.value); reportQueue(flow.value)
        return message
    }

    fun removeQueued(sessionId: String, id: String) = scope.launch { takeQueued(sessionId, id, sendNow = false) }

    fun editQueued(sessionId: String, id: String): String? = takeQueued(sessionId, id, sendNow = false)?.text

    /** 立即发送 on a queued message: steered into the running turn, or a new prompt when none runs. */
    suspend fun sendQueuedNow(sessionId: String, id: String) {
        val q = takeQueued(sessionId, id, sendNow = true) ?: return
        if (flowOf(sessionId).value.steerable) {
            q.space?.let { browserTasks[sessionId]?.specify(it) }
            steer(sessionId, q.text, space = q.space)
        } else prompt(sessionId, q.text, space = q.space)
    }

    /** A turn runs in the engine now (not one waiting for the engine to start or for the network). */
    private val SessionLive.steerable get() = running && !startingEngine && !waitingForNetwork &&
        // A computer's stock dsh has no steer mode (js patch 21): there a message waits for the turn (#51).
        hostId == null

    /**
     * Sends [text] into the running turn (`session/prompt` `mode: 'steer'`, ENGINE-CONTRACT §2): dsh
     * claims it at the turn's next step boundary, so the model sees it before its next request. It
     * shows at once as a pending bubble ([SessionLive.steers]) that the logged `user/message`
     * replaces ([SessionLive.withLogged]). A refused steer is not lost: while the run lasts it goes to
     * the queue (sent after the turn); with images, or once the run is over, through [prompt].
     */
    private suspend fun steer(sessionId: String, text: String, images: List<Pair<String, String>> = emptyList(), space: JianSpace? = null): Boolean {
        val local = localDispatchFor(sessionId)
        val epoch = local.stopEpoch.get()
        if (local.cancelling) return false
        val id = UUID.randomUUID().toString()
        val flow = flowOf(sessionId)
        val afterSeq = flow.value.events.lastOrNull { it.seq >= 0 }?.seq ?: -1L
        mutate(flow) { it.withSteer(SteerMessage(id, text, images.size, space = space)) }
        // The user spoke: the capability guards start again, as for a prompt (steering stays the same task).
        capabilities.onUserPrompt(sessionId, text)
        try {
            val sdk = engine.sdk()
            val request = buildJsonObject {
                put("sessionId", sessionId)
                putJsonArray("contentBlocks") {
                    addJsonObject { put("type", "text"); put("text", text) }
                    images.forEach { (mime, data) -> addJsonObject { put("type", "image"); put("mimeType", mime); put("data", data) } }
                }
                put("mode", "steer")
            }
            val result = dispatchPrompt(sessionId, local, epoch) { sdk.request("session/prompt", request) } ?: return true
            mutate(sessionId) { it.steerAccepted(id, (result as? JsonObject)?.s("messageId")) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(TAG, "steer into $sessionId refused: ${e.message}")
            val uncertain = e !is JsonRpcException || e.code == -32000
            val retry = flow.retryRefusedSteer(id, afterSeq, uncertain)
            states.refresh(flow)
            checkpoints.capture(flow.value); reportQueue(flow.value)
            if (uncertain && images.isNotEmpty()) return false
            if (retry) return !local.cancelling && local.stopEpoch.get() == epoch &&
                prompt(sessionId, text, images = images, space = space)
        }
        return true
    }

    /**
     * Sends a prompt to the engine; creates the session row on first use. Never throws for
     * engine problems: a failure becomes an `app/error` record in the log (shown as a failed
     * turn with a retry affordance) and the session goes back to idle.
     */
    suspend fun prompt(sessionId: String, text: String, ruleId: Long? = null, images: List<Pair<String, String>> = emptyList(), attachments: List<JsonObject> = emptyList(), space: JianSpace? = null): Boolean =
        admittedPrompt(sessionId, text, ruleId, images, attachments, space, null)

    private suspend fun admittedPrompt(sessionId: String, text: String, ruleId: Long?, images: List<Pair<String, String>>,
        attachments: List<JsonObject>, space: JianSpace?, ticket: String?): Boolean {
        recoveryReady.await()
        synchronized(dataAdmission) {
            check(!maintenance.get()) { "正在备份或恢复，请完成后再发送" }
            admittedPrompts++
        }
        try { return promptInternal(sessionId, text, ruleId, images, attachments, space, ticket) }
        finally { synchronized(dataAdmission) { admittedPrompts-- } }
    }

    private suspend fun promptInternal(sessionId: String, text: String, ruleId: Long?, images: List<Pair<String, String>>, attachments: List<JsonObject>, space: JianSpace?, ticket: String?): Boolean {
        if (sessionId in deletedIds) return false
        val mission = if (ruleId == null) missions.state(sessionId).value else null
        if (ticket != null && (mission?.ticket != ticket || !mission.active || flowOf(sessionId).value.running)) return false
        if (ticket == null && mission?.active == true) return false
        if (ticket == null && mission != null && !mission.terminal && mission.reviewing && !text.startsWith(APP_PROMPT_PREFIX)) {
            // A queued/secondary sender must not turn a pending proposal into an unrestricted request.
            return taskAction(sessionId, mission, MissionAction.Revise, text, text, images, space)
        }
        val sendAccepted = EngineMetrics.shared.beginSend()
        val timing = kotlin.time.TimeSource.Monotonic.markNow()
        val stages = StringBuilder()
        var previousMs = 0L
        fun mark(stage: String) {
            val ms = timing.elapsedNow().inWholeMilliseconds
            stages.append(" $stage=").append(ms - previousMs)
            previousMs = ms
        }
        val now = System.currentTimeMillis()
        val existing = dao.get(sessionId)
        val live = flowOf(sessionId).value
        val local = if (live.hostId == null) localDispatchFor(sessionId) else null
        val epoch = local?.stopEpoch?.get() ?: 0L
        fun wasStopped() = local != null && (local.cancelling || local.stopEpoch.get() != epoch)
        if (wasStopped()) return false
        val workspaceAttempt = attempts.merge(sessionId, 1, Int::plus) ?: return false
        memoryTurns.remove(sessionId)
        val appPrompt = text.startsWith(APP_PROMPT_PREFIX)
        // Steering a running turn (also a queued message sent now) stays part of the same task.
        if (!appPrompt && (!live.running || live.waitingForNetwork)) autoContinued.remove(sessionId)
        if (!appPrompt) capabilities.onUserPrompt(sessionId, text)
        // A prompt the app sent for the user is not re-sent verbatim by 重试 (that asks to continue).
        val retryText = text.takeUnless { appPrompt }
        if (existing?.parentId == null) ownedRoots += sessionId
        // A conversation the user starts keeps its own model from now on (#53): the one picked in the
        // composer, else a copy of the default. Automation runs keep following the default.
        val ownModel = live.model ?: if (existing == null && ruleId == null && ruleIdOfSession(sessionId) == null && live.hostId == null) {
            val st = settings.current()
            if (appPrompt) SessionModels.default(st) else SessionModels.resolveConversation(live, st).selection
        } else null
        val initialTitle = text.lineSequence().first().take(40)
        if (dispatchPrompt(sessionId, local, epoch) {
            if (existing == null) presetLock.withLock {
                if (dao.get(sessionId) == null) {
                    val chosen = checkNotNull(states[sessionId]).value
                    dao.upsert(SessionEntity(sessionId, initialTitle, now, now, ruleId, running = true,
                        preset = persistedPermission(chosen.presetOverride, chosen.preset, usesLocalPermissionDefault(sessionId, chosen.hostId) && ruleId == null),
                        modelProvider = ownModel?.provider, modelId = ownModel?.model, modelEffort = ownModel?.effort, hostId = chosen.hostId))
                } else dao.setRunning(sessionId, true)
            } else dao.setRunning(sessionId, true)
            if (local != null && ruleId == null && !appPrompt) {
                endBrowserTask(sessionId)
                browserTasks[sessionId] = JianBrowserTask(space)
            }
            // Steering a running session keeps it an engine run (no startingEngine): see hasEngineRuns.
            mutate(sessionId) { it.copy(running = true, exists = true, runStartedAt = it.runStartedAt.takeIf { _ -> live.running } ?: now,
                startingEngine = it.startingEngine || !live.running, waitingForNetwork = false, model = it.model ?: ownModel) }
            Unit
        } == null) return false
        mark("session")
        val target = engineOf(live.hostId)
        target.cancelIdleShutdown()
        if (live.hostId == null && ruleIdOfSession(sessionId) != null && engine.restarts.open && engine.state.value != EngineState.Ready) {
            // Circuit breaker open: automations do not restart a crash-looping engine (Doctor shows why).
            fail(sessionId, "engine", context.getString(R.string.err_engine_crash_loop), null, retryText)
            return false
        }
        try {
            if (live.hostId == null) {
                val legacy = if (existing != null && live.events.any { it.seq >= 0 } && workspaces.binding(sessionId) == null)
                    Projector.workingDirectory(live.events) ?: Workspace.home(context).path else null
                val targetDirectory = workspaces.binding(sessionId)?.rootPath ?: legacy
                if (targetDirectory != null && !workspaces.isPrivateWorkspace(targetDirectory) &&
                    !io.github.jackwener.dsh.core.capability.tools.hasAllFilesAccess(context)) {
                    check(requestPermission(sessionId, "workspace", "All files access")) { "需要文件访问权限才能使用 agent 工作目录" }
                }
                val binding = workspaces.ensure(sessionId, legacy)
                if (ticket != null) {
                    val workspace = taskWorkspace(sessionId)
                    check(missions.change(sessionId) { m ->
                        m?.takeIf { it.active && it.ticket == ticket && (it.workspace.isEmpty() || it.workspace == workspace) }
                            ?.copy(workspace = workspace)
                    } != null) { context.getString(R.string.pg_stale) }
                }
                if (live.events.none { it.seq >= 0 }) {
                    _pendingWorkingDirectories.update { if (sessionId in it) it else it + (sessionId to binding.rootPath) }
                }
                mark("workspace")
                runCatching { workspaceChanges.captureBefore(sessionId, binding.rootPath) }
                    .onFailure { android.util.Log.w(TAG, "workspace baseline unavailable", it) }
                mark("snapshot")
                if (wasStopped() || !flowOf(sessionId).value.running || attempts[sessionId] != workspaceAttempt) return false
            }
            // A computer's dsh (#51) runs on the host's own model route and has none of the Android extensions.
            val model = if (target.androidExtensions) runModel(sessionId) else null
            val sdk = if (target is RemoteEngine) target.sdk() else engine.sdk(engine.sessionRoute(model!!))
            mark("engine")
            if (wasStopped()) return false
            mutate(sessionId) { if (wasStopped()) it else it.copy(startingEngine = false) }
            target.markSessionOpened()
            val gen = target.generation
            if (resumedIn[sessionId] != gen && (live.events.any { it.seq >= 0 } || dao.hasEngineHistory(sessionId))) {
                requireResume(sdk, sessionId)
                resumedIn[sessionId] = gen
            }
            mark("resume")
            if (model != null) {
                val personalChat = live.hostId == null && !appPrompt && existing?.parentId == null &&
                    existing?.hostId == null && existing?.ruleId == null && ruleId == null &&
                    ruleIdOfSession(sessionId) == null
                val theme = if (personalChat) context.skinBooks().first()?.current?.promptStyle() else null
                val access = if (personalChat && ChatRecords.readable(context)) {
                    workspaces.state.value.memorySpace(sessionId, workspaceAttempt)
                } else null
                val notes = if (access != null) try {
                    ChatRecords.prompt(context, text, access.projectId)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { emptyList() } else emptyList()
                val writable = access != null && ChatRecords.writable(context) && allowsDeviceMutation(sessionId) &&
                    io.github.jackwener.dsh.core.mainchat.memoryStatement(text)
                if (wasStopped() || attempts[sessionId] != workspaceAttempt) return false
                val active = access?.takeIf { ChatRecords.readable(context) && workspaces.state.value.memorySpace(sessionId, workspaceAttempt) == it }
                sdk.request("android/session/memory", buildJsonObject {
                    put("sessionId", sessionId)
                    if (!theme.isNullOrEmpty()) put("theme", theme)
                    put("readable", active != null)
                    put("project", active?.projectId != null)
                    if (active != null && active.projectId != null) put("projectRoot", active.rootPath)
                    put("writable", active != null && writable)
                    putJsonArray("notes") { if (active != null) notes.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                })
                if (wasStopped() || attempts[sessionId] != workspaceAttempt) return false
                if (active != null) memoryTurns[sessionId] = active
            }
            mark("memory")
            // Reapply the conversation's approval policy and model, including after engine resume.
            if (model != null) {
                applyPromptPermission(sdk, sessionId)
                // Its level is checked against what this engine reported (refreshed at start).
                sendModel(sdk, sessionId, engine.sessionRoute(runModel(sessionId)))
            }
            // Stock dsh's session/working-directory/set (a remote conversation never has one pending: no phone folder there, #51).
            if (live.hostId == null) bindWorkspace(sdk, sessionId)
            sendPendingWorkingDirectory(sdk, sessionId)
            val request = buildJsonObject {
                put("sessionId", sessionId)
                putJsonArray("contentBlocks") {
                    addJsonObject { put("type", "text"); put("text", text) }
                    // An edited / retried message's own attachments (#2): dsh's durable references, sent as they were stored.
                    attachments.forEach { add(it) }
                    images.forEach { (mime, data) -> addJsonObject { put("type", "image"); put("mimeType", mime); put("data", data) } }
                }
            }
            val remoteChoice = if (target is RemoteEngine && live.hostId != null &&
                (target.state.value as? io.github.jackwener.dsh.core.remote.RemoteState.Connected)?.phoneModels == true)
                phoneModels.choice(live.hostId, sessionId) else null
            suspend fun selectRemote() {
                if (remoteChoice == null) return
                confirmPhoneModel(sessionId, remoteChoice, sdk::request)
                if (target.sdkIfReady() !== sdk) throw DesktopFailure("offline")
            }
            suspend fun submit() = dispatchPrompt(sessionId, local, epoch) {
                if (local != null && ruleId == null && ruleIdOfSession(sessionId) == null) {
                    val task = missions.peek(sessionId)?.takeIf { it.active }
                    check(task?.ticket == ticket) { context.getString(R.string.pg_stale) }
                    if (mission != null || task != null) configureMission(sdk, sessionId, task)
                    check(missions.peek(sessionId)?.takeIf { it.active }?.ticket == ticket && !wasStopped()) { context.getString(R.string.pg_stale) }
                }
                mark("configure")
                sdk.request("session/prompt", request).also { mark("submit") }
            }
            selectRemote()
            try {
                submit() ?: return false
            } catch (e: JsonRpcException) {
                // #57: the engine has this session, but not open in this generation (it was opened in an earlier one
                // before any of its events reached the app, so it was not resumed above): open it, then prompt again.
                if (wasStopped()) return false
                if (!SessionOpen.alreadyExists(e.message) || sessionId in deletedIds) throw e
                android.util.Log.w(TAG, "session $sessionId exists in the engine but was not open: resuming it (${e.message})")
                requireResume(sdk, sessionId)
                resumedIn[sessionId] = gen
                if (model != null) {
                    applyPromptPermission(sdk, sessionId)
                    sendModel(sdk, sessionId, engine.sessionRoute(runModel(sessionId)))
                }
                if (live.hostId == null) bindWorkspace(sdk, sessionId)
                sendPendingWorkingDirectory(sdk, sessionId)
                selectRemote()
                submit() ?: return false
            }
            if (local != null && !appPrompt && ruleId == null && ruleIdOfSession(sessionId) == null) sendAccepted(gen)
            resumedIn[sessionId] = gen
            return true
        } catch (e: PermissionPresetChanged) {
            if (wasStopped()) return false
            fail(sessionId, "permission", e.message.orEmpty(), null, retryText)
        } catch (e: RemoteException) {
            if (wasStopped()) return false
            fail(sessionId, RemoteErrors.KIND, RemoteErrors.message(context, e), e.kind.name, retryText)
        } catch (e: NoCredentialsException) {
            if (wasStopped()) return false
            fail(sessionId, "no_credentials", e.message ?: "", null, retryText)
        } catch (e: RouteUnavailableException) {
            if (wasStopped()) return false
            fail(sessionId, modelRouteErrorKind(e), e.message.orEmpty(), null, retryText)
        } catch (e: DesktopFailure) {
            if (wasStopped()) return false
            fail(sessionId, RemoteErrors.KIND, context.getString(if (e.reason == "busy") R.string.desktop_busy else R.string.desktop_model_error), e.reason, retryText)
        } catch (e: SessionModelRefused) {
            if (wasStopped()) return false
            fail(sessionId, MODEL_ROUTE_ERROR, context.getString(R.string.err_session_model, e.label, e.message ?: ""), null, retryText)
        } catch (e: EngineBackgroundStartException) {
            if (wasStopped()) return false
            // Android 12+ refused the engine's foreground service from the background (e.g. battery
            // optimization re-enabled): degrade to a notification that runs the task when tapped.
            val rule = ruleId ?: ruleIdOfSession(sessionId)
            fail(sessionId, "engine", context.getString(R.string.err_bg_start), null, retryText)
            val label = rule?.let { rules.get(it) }?.let { runCatching { RpcJson.decodeFromString(RuleSpec.serializer(), it.specJson).name }.getOrNull() }
                ?: dao.get(sessionId)?.title ?: text.take(40)
            // A notification containing only the prompt cannot restore a plan's dispatch ticket.
            if (ticket == null) DeferredRuns.post(context, sessionId, text, rule, label)
        } catch (e: EngineStartException) {
            if (wasStopped()) return false
            fail(sessionId, "engine", e.message ?: "", e.log, retryText)
        } catch (e: JsonRpcException) {
            if (wasStopped()) return false
            // A computer's dsh refused the request or its link closed meanwhile: not the phone's engine.
            if (target is RemoteEngine) fail(sessionId, RemoteErrors.KIND, e.message ?: "", e.code.toString(), retryText)
            else fail(sessionId, "engine", e.message ?: "", e.code.toString(), retryText)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (wasStopped()) return false
            fail(sessionId, "engine", e.message ?: e.javaClass.simpleName, null, retryText)
        } finally {
            android.util.Log.i(TAG, "prompt stages (ms) remote=${live.hostId != null}$stages total=${timing.elapsedNow().inWholeMilliseconds}")
        }
        return false
    }

    /**
     * Re-opens a session logged in an earlier engine generation. dsh's resume can fail transiently
     * (the dead generation's journal lease, a timeout), and a prompt without it would start a
     * context-less session, so it is retried once; an unresumed session tries again on its next
     * prompt in this generation instead of being marked resumed.
     */
    private suspend fun requireResume(sdk: JsonRpcPeer, sessionId: String) {
        repeat(2) { attempt ->
            try {
                sdk.request("session/resume", buildJsonObject { put("sessionId", sessionId) })
                return
            } catch (e: JsonRpcException) {
                if (e.message == "SDK session is already open or opening: $sessionId") return
                android.util.Log.w(TAG, "session/resume $sessionId failed (attempt ${attempt + 1}): ${e.message}")
                if (attempt == 0) delay(RESUME_RETRY_MS)
            }
        }
        error(context.getString(R.string.err_history_restore))
    }

    /** Fire-and-forget [prompt] in the store's own scope (callers that are about to go away, e.g. a notification trampoline). */
    fun launchPrompt(sessionId: String, text: String, ruleId: Long? = null) { scope.launch { prompt(sessionId, text, ruleId) } }

    /**
     * Re-sends after a failure (重试): retries the prompt, or asks to continue. The session shows
     * as running right away, so the button cannot fire twice while the engine restarts. The engine
     * is restarted only for an `engine` error on a live engine (it may be wedged) and only when no
     * other session is running; a lost engine (`engine_lost`) is already gone, and the prompt
     * starts a fresh one.
     */
    suspend fun retry(sessionId: String, error: TurnError) {
        if (missions.state(sessionId).value?.terminal == false) { toast(context.getString(R.string.pg_use)); return }
        if (flowOf(sessionId).value.running) return
        // The user asked for a new attempt: it may be continued automatically once again.
        autoContinued.remove(sessionId)
        mutate(sessionId) { it.copy(running = true, startingEngine = true, runStartedAt = System.currentTimeMillis()) }
        val othersRunning = states.values.any { it.value.running && it.value.sessionId != sessionId }
        if (error.kind == "engine" && flowOf(sessionId).value.hostId == null && engine.state.value == EngineState.Ready && !othersRunning) {
            stopping = true
            try { engine.stop() } finally { stopping = false }
            // The user tapped Stop while the engine restarted.
            if (!flowOf(sessionId).value.running) return
        }
        prompt(sessionId, error.retryText ?: context.getString(R.string.retry_continue_prompt))
    }

    /**
     * 继续 on a turn's end card (work remains: the model stopped with open todos, the continuation
     * cap, a budget, the output cap). Logs a [USER_CONTINUE] notice, so the continuation folds into
     * the ended turn (one task), then sends the app's continuation prompt, which tells the model not
     * to repeat what already took effect.
     */
    suspend fun continueTask(sessionId: String) {
        if (missions.state(sessionId).value?.terminal == false) { toast(context.getString(R.string.pg_use)); return }
        val live = flowOf(sessionId).value
        if (live.running) return
        if (live.hostId == null) browser.resumeAgent(sessionId)
        autoContinued.remove(sessionId)
        appendLocal(sessionId, "app/notice", buildJsonObject { put("kind", USER_CONTINUE); put("text", context.getString(R.string.user_continue_notice)) })
        prompt(sessionId, recoveryPrompt("continueTask"), ruleIdOfSession(sessionId))
    }

    private suspend fun fail(sessionId: String, kind: String, message: String, code: String?, retryText: String?) {
        dao.setRunning(sessionId, false)
        preservePartialReply(sessionId)
        appendLocal(sessionId, "app/error", buildJsonObject {
            put("kind", kind); put("message", message)
            code?.let { put("code", it) }
            retryText?.let { put("retryText", it) }
        })
        mutate(sessionId) { it.idle() }
        val hostId = flowOf(sessionId).value.hostId
        if (hostId == null) recordWorkspaceChanges(sessionId)
        if (!hasRunning(hostId)) engineOf(hostId).scheduleIdleShutdown()
    }

    private suspend fun appendLocal(sessionId: String, type: String, data: JsonObject) {
        val flow = flowOf(sessionId)
        if (type == "app/error") {
            // One prompt attempt reports one error: the prompt's own failure and the engine-loss
            // callback can both describe the same crash. A retry is a new attempt and shows again.
            val attempt = attempts[sessionId] ?: 0
            if (errorReported.put(sessionId, attempt) == attempt) return
        }
        val e = LoggedEvent(localSeq.decrementAndGet(), type, System.currentTimeMillis(), data)
        if (dao.get(sessionId) != null) dao.insertEvent(EventEntity(sessionId, e.seq, type, data.toString(), e.time))
        mutate(flow) { s -> if (s.events.any { it.seq == e.seq }) s else s.copy(events = s.events + e) }
    }

    /** Set while this store stops the engine itself; the resulting channel close is not a crash. */
    @Volatile private var stopping = false

    /** Explicit engine-wide stop, distinct from the Stop button in a local conversation. */
    suspend fun stop() = stopEngine()

    /** Stop the local turn; keep the existing compatibility behavior on stock remote hosts. */
    suspend fun stop(sessionId: String) {
        haltMission(sessionId, "paused", cancel = true)
        val hostId = flowOf(sessionId).value.hostId
        if (hostId == null) stopLocalTurn(sessionId) else stopRuntime(remotes.engine(hostId))
    }

    suspend fun pauseTask(id: String) {
        haltMission(id, "paused")
        if (flowOf(id).value.hostId == null) stopLocalTurn(id, pause = true)
    }

    private suspend fun stopLocalTurn(id: String, pause: Boolean = false) = withContext(NonCancellable) {
        val state = flowOf(id)
        val local = localDispatchFor(id)
        val accepted = synchronized(local) {
            if (!state.value.running || local.cancelling) false else {
                local.engineIdle = false
                local.noticesDrained = CompletableDeferred()
                local.cancelling = true
                local.stopEpoch.incrementAndGet()
                true
            }
        }
        if (!accepted) return@withContext
        browserTasks[id]?.finish()
        try {
            local.lock.withLock {
                val live = state.value
                attempts.merge(id, 1, Int::plus)
                // The engine acknowledges abort before Android settles this session's pending
                // cards, then emits an ordered terminal marker after its final streaming events.
                val sdk = engine.sdkIfReady()
                val stopped = sdk == null || live.waitingForNetwork || try {
                    withTimeoutOrNull(8_000) {
                        val stopped = (sdk.request("android/session/cancel", buildJsonObject { put("sessionId", id) })
                            as? JsonObject)?.get("stopped") == JsonPrimitive(true)
                        if (stopped) local.noticesDrained.await()
                        stopped
                    } == true
                } catch (e: Exception) {
                    android.util.Log.w(TAG, "per-session stop request failed: ${e.javaClass.simpleName}")
                    false
                }
                if (!stopped && !local.engineIdle && engine.sdkIfReady() != null) {
                    appendLocal(id, "app/notice", buildJsonObject {
                        put("kind", "stop_unconfirmed")
                        put("text", context.getString(R.string.engine_stop_unconfirmed))
                    })
                    return@withLock
                }
                cancelSessionRequests(state.value)
                dao.setRunning(id, false)
                autoContinued.remove(id)
                logStopped(id, state.value.assistantPreview ?: live.assistantPreview, pause)
                mutate(id) { it.idle() }
                recordWorkspaceChanges(id)
                if (!hasRunning(null)) engine.scheduleIdleShutdown()
                Unit
            }
        } finally {
            synchronized(local) { local.cancelling = false }
        }
    }

    /**
     * Restarts the engine (Doctor, an API key change). Same as [stop] for the runs it kills: they
     * end as stopped, with their cards and queues cleared; the app then prepares a fresh engine.
     * Every caller that kills the engine must come through here (or [stop]), never
     * EngineManager.stop() directly: a deliberate exit sends no `session.status` for the aborted turns.
     */
    suspend fun restartEngine() { stopEngine(); engine.restartInForeground() }

    suspend fun stopRemote(hostId: String) {
        peerLinks.forgetHost(hostId)
        stopRuntime(remotes.engine(hostId))
    }

    private suspend fun stopEngine() = stopRuntime(engine)

    suspend fun stopManually() = stopRuntime(engine, engine::stopManually)

    private suspend fun stopRuntime(target: SdkEngine, stop: suspend () -> Unit = target::stop) {
        val running = states.values.map { it.value }.filter { it.running && it.hostId == target.hostId }.toList()
        stopping = true
        try { stop() } finally { stopping = false }
        cancelPending(target.hostId)
        running.forEach { live ->
            val id = live.sessionId
            attempts.merge(id, 1, Int::plus)
            dao.setRunning(id, false)
            autoContinued.remove(id)
            logStopped(id, live.assistantPreview)
            mutate(id) { it.idle() }
            if (target.hostId == null) recordWorkspaceChanges(id)
        }
    }

    private suspend fun logStopped(id: String, preview: AssistantReplyPreview?, pause: Boolean = false) = appendLocal(id, "app/stopped", buildJsonObject {
        if (pause) put("paused", true)
        preview?.takeIf { it.text.isNotBlank() }?.let {
            put("partialReply", it.text)
            put("turn", it.turn)
            put("step", it.step)
        }
    })

    private suspend fun preservePartialReply(id: String) {
        val live = flowOf(id).value
        val preview = live.assistantPreview?.takeIf { it.text.isNotBlank() } ?: return
        if (CheckpointReply(preview.turn, preview.step, preview.text).settled(live.events)) return
        appendLocal(id, "app/recovered", buildJsonObject {
            put("partialReply", preview.text); put("turn", preview.turn); put("step", preview.step)
        })
    }

    private suspend fun recordWorkspaceChanges(sessionId: String, turnEndedAt: Long? = null) {
        workspaces.binding(sessionId)?.let { binding ->
            runCatching { workspaceChanges.captureAfter(sessionId, binding.rootPath, turnEndedAt) }
                .onFailure { android.util.Log.w(TAG, "workspace changes unavailable", it) }
        }
    }

    /**
     * The engine generation ended: answer every pending card (their handler coroutines were
     * cancelled by the teardown already, see EngineCalls) and clear what any session still shows.
     */
    private suspend fun cancelPending(hostId: String?) {
        // Only the cards of that runtime's conversations (#51: another runtime's runs go on).
        val own = states.values.map { it.value }.filter { it.hostId == hostId }.toList()
        own.forEach { cancelSessionRequests(it) }
    }

    private suspend fun cancelSessionRequests(s: SessionLive) {
        s.approvals.forEach { approvals[it.requestKey]?.complete(ApprovalOutcome.Reject) }
        s.questions.forEach {
            if (it.jianSpaceCard) spaceCards[it.requestKey]?.complete(null)
            else questions[it.requestKey]?.completeExceptionally(JsonRpcException(-32000, "cancelled"))
        }
        s.permissions.forEach { permissions[it.requestKey]?.complete(false) }
        s.takeovers.forEach { takeovers[it.requestKey]?.complete(TakeoverAnswer.Abort) }
        if (s.hasPendingRequest || s.waitingForUnlock) {
            mutate(s.sessionId) { it.withoutAnyPending().copy(waitingForUnlock = false) }
        }
    }

    // ---- session management ----------------------------------------------------------------------

    suspend fun rename(sessionId: String, title: String) {
        dao.setTitle(sessionId, title)
        mutate(sessionId) { it.copy(title = title) }
    }

    /**
     * The user's own title (侧栏 → 重命名): recorded as `app/title`, so an automatic title (#89) never
     * replaces it, and pinned in a running engine (`android/session/title`) so a title call still
     * waiting for the first reply is dropped there too.
     */
    suspend fun renameByUser(sessionId: String, title: String) {
        appendLocal(sessionId, USER_TITLE, buildJsonObject { put("title", title) })
        rename(sessionId, title)
        if (flowOf(sessionId).value.hostId == null) engine.sdkIfReady()?.let { sdk ->
            runCatching { sdk.request("android/session/title", buildJsonObject { put("sessionId", sessionId); put("title", title) }) }
                .onFailure { android.util.Log.i(TAG, "android/session/title: ${it.message}") }
        }
    }

    /** An engine `session/title` (dsh's fallback from the first words, then the model's title, #89): taken unless the user named the conversation. */
    private suspend fun onEngineTitle(sessionId: String, title: String) {
        if (flowOf(sessionId).value.events.any { it.type == USER_TITLE }) return
        rename(sessionId, title)
    }
    suspend fun setPinned(sessionId: String, pinned: Boolean) {
        dao.setPinned(sessionId, pinned)
    }
    internal suspend fun historyEntry(id: String) = dao.get(id)

    suspend fun setArchived(sessionId: String, archived: Boolean) {
        dao.setArchived(sessionId, archived)
    }
    suspend fun setPreset(sessionId: String, preset: PermissionPreset?) {
        val state = flowOf(sessionId)
        presetLock.withLock {
            val live = state.value
            if (preset == null && !usesLocalPermissionDefault(sessionId, live.hostId)) return
            val actual = effectivePermission(preset, settings.defaultPermission())
            if (dao.get(sessionId) != null) dao.setPreset(sessionId, preset?.id)
            state.update { it.copy(preset = actual, presetOverride = preset) }
            if (actual != live.preset) revokeSessionApprovals(state.value)
            syncActivePermission(state.value)
        }
    }

    /**
     * The conversation's working directory (#76, 工作目录): dsh's per-session directory
     * (`session/working-directory/set`), kept in the session's log, so later turns and engine restarts
     * keep it; the agent's `working_directory` tool changes the same one. A conversation the engine
     * does not have yet gets it right before its first prompt.
     */
    suspend fun setWorkingDirectory(sessionId: String, path: String): Result<Unit> = runCatching {
        check(workspaceEdits.add(sessionId)) { "对话工作区正在切换，请稍后重试" }
        try { changeWorkingDirectory(sessionId, path) } finally { workspaceEdits.remove(sessionId) }
    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; android.util.Log.w(TAG, "working directory of $sessionId", it) }

    private suspend fun changeWorkingDirectory(sessionId: String, path: String) {
        val binding = if (flowOf(sessionId).value.hostId == null) workspaces.ensure(sessionId) else null
        if (binding != null) {
            check(Workspace.inside(java.io.File(binding.rootPath), java.io.File(path))) {
                "请选择当前项目内的文件夹，切换项目请移动对话"
            }
        }
        // A moved chat still has the previous root in the engine. Apply the chosen subfolder after the next bind.
        if (binding?.pendingProjectRoot == true || flowOf(sessionId).value.events.none { it.seq >= 0 }) {
            _pendingWorkingDirectories.update { it + (sessionId to path) }
            return
        }
        val sdk = engine.sdk(engine.sessionRoute(runModel(sessionId)))
        engine.markSessionOpened()
        val gen = engine.generation
        if (resumedIn[sessionId] != gen) {
            requireResume(sdk, sessionId)
            resumedIn[sessionId] = gen
        }
        val enginePath = if (flowOf(sessionId).value.hostId == null) workspaces.pathForLinux(path) else path
        sdk.request("session/working-directory/set", buildJsonObject { put("sessionId", sessionId); put("path", enginePath) })
    }

    /** Kept when it fails (e.g. #57: the session exists but is not open yet), so the retry after the resume sends it. */
    private suspend fun sendPendingWorkingDirectory(sdk: JsonRpcPeer, sessionId: String) {
        val local = flowOf(sessionId).value.hostId == null
        val projectRoot = if (local) workspaces.binding(sessionId)?.takeIf { it.pendingProjectRoot }?.rootPath else null
        val path = pendingSessionDirectory(projectRoot, _pendingWorkingDirectories.value[sessionId]) ?: return
        val enginePath = if (local) workspaces.pathForLinux(path) else path
        sdk.request("session/working-directory/set", buildJsonObject { put("sessionId", sessionId); put("path", enginePath) })
        _pendingWorkingDirectories.update { it - sessionId }
        if (projectRoot != null) workspaces.markProjectRootApplied(sessionId, projectRoot)
    }

    private suspend fun bindWorkspace(sdk: JsonRpcPeer, sessionId: String) {
        val binding = workspaces.binding(sessionId) ?: return
        val engineRoot = workspaces.pathForLinux(binding.rootPath)
        val feedback = lastVisualFeedback(flowOf(sessionId).value.events)
        sdk.request("android/workspace/bind", buildJsonObject {
            put("sessionId", sessionId)
            put("rootPath", engineRoot)
            feedback?.let { put("visualFeedback", it) }
        })
    }

    suspend fun workspaceDetails(sessionId: String, stepId: String? = null): JsonObject? {
        if (flowOf(sessionId).value.hostId != null) return null
        val peer = engine.sdkIfReady() ?: return withContext(Dispatchers.IO) {
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(sessionId.toByteArray())
                .joinToString("") { "%02x".format(it) }
            val file = java.io.File(context.filesDir, "dsh-home/android/workspace-details/$hash.json")
            if (!file.isFile || file.length() > 2L * 1024 * 1024) return@withContext null
            val saved = RpcJson.parseToJsonElement(file.readText()) as? JsonObject ?: return@withContext null
            if (saved.i("schemaVersion") != 1 || saved.s("sessionId") != sessionId) return@withContext null
            val snapshots = saved.a("snapshots")?.mapNotNull { it as? JsonObject }.orEmpty()
            val selected = if (stepId == null) snapshots.lastOrNull() else snapshots.firstOrNull { it.s("stepId") == stepId }
            JsonObject((selected ?: JsonObject(emptyMap())) + buildJsonObject {
                put("offline", true)
                put("historyLimited", saved.b("historyLimited") == true)
                putJsonArray("history") { snapshots.forEach { snapshot -> add(buildJsonObject {
                    snapshot.s("stepId")?.let { put("stepId", it) }
                    snapshot.l("capturedAt")?.let { put("capturedAt", it) }
                }) } }
            })
        }
        return peer.request("android/workspace/details", buildJsonObject {
            put("sessionId", sessionId)
            stepId?.let { put("stepId", it) }
        }) as? JsonObject
    }

    suspend fun selectProject(sessionId: String, projectId: String?) {
        check(dao.get(sessionId) == null && !flowOf(sessionId).value.running) { "请在新对话中选择项目" }
        workspaces.selectProject(sessionId, projectId)
        _pendingWorkingDirectories.update { it - sessionId }
    }

    /** Share the first prompt dispatch lock, so a send cannot start between the idle check and the rebind. */
    suspend fun moveSessionToProject(sessionId: String, projectId: String?): Boolean {
        recoveryReady.await()
        val local = localDispatchFor(sessionId)
        check(local.lock.tryLock()) { "对话正在处理任务，请稍后重试" }
        try {
            synchronized(dataAdmission) {
                check(!maintenance.get()) { "正在备份或恢复，请稍后再移动对话" }
                check(workspaceEdits.add(sessionId)) { "对话工作区正在切换，请稍后重试" }
                movingSessions.add(sessionId)
            }
            try {
                val row = dao.get(sessionId)
                requireMovableSession(row, states[sessionId]?.value)
                check(dao.children(sessionId).none { it.running || states[it.id]?.value?.running == true }) { "请等待子任务结束" }
                check(sessionId !in deletedIds && !local.cancelling) { "对话正在停止或已删除" }
                // Keep the engine log and session ID. The normal resume → bind → cwd path applies this on the next send.
                return withContext(NonCancellable) {
                    if (!workspaces.moveSessionToProject(sessionId, projectId)) return@withContext false
                    _pendingWorkingDirectories.update { it - sessionId }
                    memoryTurns.remove(sessionId)
                    true
                }
            } finally {
                workspaceEdits.remove(sessionId)
                synchronized(dataAdmission) { movingSessions.remove(sessionId) }
            }
        } finally { local.lock.unlock() }
    }

    private suspend fun applyPromptPermission(sdk: JsonRpcPeer, sessionId: String) {
        val state = flowOf(sessionId)
        presetLock.withLock {
            val live = state.value
            val actual = if (usesLocalPermissionDefault(sessionId, live.hostId) && live.presetOverride == null)
                settings.defaultPermission() else live.preset
            if (actual != live.preset) {
                state.update { it.copy(preset = actual) }
                revokeSessionApprovals(state.value)
            }
            val generation = engine.generation
            check(sendPreset(sdk, sessionId, actual) && sdk === engine.sdkIfReady() && generation == engine.generation) {
                context.getString(R.string.permission_sync_failed)
            }
            permissionGeneration[sessionId] = generation
        }
    }

    // A preset change invalidates previous grants and pending cards, even after switching back.
    private fun revokeSessionApprovals(live: SessionLive) {
        turnGrants.remove(live.sessionId)
        systemPermissionRequests.revoke(live.sessionId)
        states[live.sessionId]?.let(states::refresh)
        for (card in live.approvals) approvals[card.requestKey]?.complete(ApprovalOutcome.Reject)
    }

    private suspend fun currentPermission(sessionId: String): PermissionPreset {
        val live = flowOf(sessionId).value
        return if (usesLocalPermissionDefault(sessionId, live.hostId) && live.presetOverride == null)
            settings.defaultPermission() else live.preset
    }

    internal suspend fun allowsDeviceMutation(sessionId: String): Boolean =
        currentPermission(rootOf(sessionId)) != PermissionPreset.ReadOnly

    private suspend fun sendPreset(sdk: JsonRpcPeer, sessionId: String, preset: PermissionPreset): Boolean = try {
        val result = withTimeoutOrNull(5_000) {
            sdk.request("android/session/permission", buildJsonObject {
                put("sessionId", sessionId)
                put("preset", preset.id)
            }) as? JsonObject
        }
        result != null && result.s("sessionId") == sessionId && result.s("preset") == preset.id
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.w(TAG, "Permission sync failed", e)
        false
    }

    // Called under presetLock. Never stop the whole engine or retry a user prompt on a sync error.
    private suspend fun syncActivePermission(live: SessionLive): Boolean {
        val id = live.sessionId
        val gen = engine.generation
        if (live.hostId != null || !live.running || permissionGeneration[id] != gen) return true
        val sdk = engine.sdkIfReady()
        if (sdk != null && sendPreset(sdk, id, live.preset) && sdk === engine.sdkIfReady()) return true
        val attempt = attempts[id]
        scope.launch {
            if (attempts[id] == attempt && engine.generation == gen && states[id]?.value?.running == true) {
                stopLocalTurn(id)
                appendLocal(id, "app/error", buildJsonObject {
                    put("kind", "permission_sync")
                    put("message", context.getString(R.string.permission_sync_failed))
                })
            }
        }
        return false
    }

    /**
     * The model [sessionId] runs its next prompt on (#53): its own, or the default. A model of its own that
     * is no longer available (provider removed or disabled, model dropped) is replaced by the default, which
     * the composer announced (ResolvedModel.fellBack).
     */
    private suspend fun runModel(sessionId: String): SessionModel {
        if (io.github.jackwener.dsh.BuildConfig.HAS_MAGPIE) settings.ensureModelService()
        val st = settings.current()
        val saved = flowOf(sessionId).value.model
        // Old conversations stay readable and keep their selection until the user picks another
        // route. Do not silently send a formerly free conversation to the user's paid default.
        val provider = saved?.takeUnless { it.reasoningOnly }?.provider ?: st.provider
        if (provider == "sugardot-beta" || provider == io.github.jackwener.dsh.core.magpie.UNAVAILABLE_PROVIDER ||
            io.github.jackwener.dsh.core.magpie.retiredMagpieRoute(saved?.provider, saved?.model)) {
            throw RouteUnavailableException(context.getString(R.string.err_retired_model_route))
        }
        val r = SessionModels.resolve(saved, st)
        if (r.fellBack) {
            android.util.Log.i(TAG, "session $sessionId: its model is gone; using the default ${r.selection}")
            setModel(sessionId, r.selection)
        }
        return if (r.followsDefault) engine.runnableDefault(st, r.selection) else r.selection
    }

    /**
     * The composer changed the conversation's model (#53). A new conversation keeps it until its row is
     * written; a running one gets it at once: the engine routes the turn's next model request with it.
     */
    suspend fun setModel(sessionId: String, m: SessionModel) {
        android.util.Log.i(TAG, "session $sessionId model -> $m")
        if (dao.get(sessionId) != null) dao.setModel(sessionId, m.provider, m.model, m.effort)
        mutate(sessionId) { it.copy(model = m) }
        val live = flowOf(sessionId).value
        val sdk = engine.sdkIfReady()
        val st = settings.current()
        if (sdk != null && live.hostId == null && live.running && !live.startingEngine && resumedIn[sessionId] == engine.generation &&
            SessionModels.available(m, st)) {
            runCatching { sendModel(sdk, sessionId, engine.sessionRoute(SessionModels.resolve(m, st).selection)) }
                .onFailure { android.util.Log.w(TAG, "model switch of running $sessionId refused", it) }
        }
    }

    /**
     * The conversation's model route (`android/session/model`, ENGINE-CONTRACT §2), before each prompt and
     * when it changes during a run. A refused route fails the prompt ([SessionModelRefused]); an engine
     * without the method keeps the default route.
     */
    private suspend fun sendModel(sdk: JsonRpcPeer, sessionId: String, route: io.github.jackwener.dsh.core.engine.EngineRoute) {
        val appSettings = settings.current()
        val subagent = appSettings.sessionSubagents[sessionId]
        try {
            sdk.request("android/session/model", buildJsonObject {
                put("sessionId", sessionId)
                subagent?.let { put("subagentModel", it) }
                put("subagentMode", appSettings.subagentMode.name.lowercase())
                put("subagentLimit", appSettings.subagentLimit)
                put("priority", fastRoutes[sessionId] == (route.provider to route.model))
                put("provider", route.provider)
                put("model", route.model)
                if (route.effort.isNotEmpty()) put("reasoningEffort", route.effort)
            })
        } catch (e: JsonRpcException) {
            if (e.message?.contains("unknown DeepSeek Harness SDK runtime method") == true) {
                android.util.Log.w(TAG, "android/session/model unsupported by this engine: ${e.message}")
                return
            }
            val label = settings.current().providers.firstOrNull { it.id == route.provider }?.name?.let { "$it / ${route.model}" } ?: route.model
            throw SessionModelRefused(label, e.message ?: "", e)
        }
    }

    // Global preference, but capacity is charged independently to each local conversation tree.
    internal suspend fun updateDelegation(mode: io.github.jackwener.dsh.core.data.SubagentMode?, limit: Int?): Boolean {
        settings.setSubagentPolicy(mode, limit)
        val peer = engine.sdkIfReady() ?: return true // the next prompt carries the persisted values
        val saved = settings.current()
        return try {
            val reply = peer.request("android/subagent/policy", buildJsonObject {
                put("subagentMode", saved.subagentMode.name.lowercase())
                put("subagentLimit", saved.subagentLimit)
            })
            val data = reply as? JsonObject
            data?.s("subagentMode") == saved.subagentMode.name.lowercase() && data?.i("subagentLimit") == saved.subagentLimit
        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (_: Exception) { false }
    }

    internal suspend fun setSessionSubagent(sessionId: String, model: String?) {
        settings.setSessionSubagent(sessionId, model)
        val peer = engine.sdkIfReady() ?: return
        if (flowOf(sessionId).value.running) peer.request("android/session/subagent", buildJsonObject {
            put("sessionId", sessionId)
            model?.let { put("subagentModel", it) }
        })
    }

    suspend fun delete(sessionId: String) {
        fastRoutes.remove(sessionId)
        // Ignore late engine events while removing the app's records.
        localDispatchFor(sessionId).lock.withLock { deletedIds += sessionId }
        peerLinks.forget(sessionId)
        lanFiles.forget(sessionId)
        endBrowserTask(sessionId)
        capabilities.cancelSession(sessionId, "session deleted")
        if ('/' !in sessionId) capabilities.releaseScreenAfterTurn(sessionId) { true }
        dao.children(sessionId).forEach {
            dao.delete(it.id); dao.deleteEvents(it.id); capabilities.forgetSoftwareSkills(it.id)
            withContext(Dispatchers.IO) { ShotStore.deleteSession(context, it.id) }
            checkpoints.remove(it.id)
            agentExport.removeSession(it.id)
            io.github.jackwener.dsh.feature.conversation.ComposerDraftJournal.forget(context, it.id)
        }
        dao.get(sessionId)?.hostId?.let { phoneModels.forget(it, sessionId) }
        missions.forget(sessionId)
        dao.delete(sessionId); dao.deleteEvents(sessionId); states.remove(sessionId)
        checkpoints.remove(sessionId)
        io.github.jackwener.dsh.feature.conversation.ComposerDraftJournal.forget(context, sessionId)
        taskStates.update { it - sessionId }
        capabilities.forgetSoftwareSkills(sessionId)
        withContext(Dispatchers.IO) { ShotStore.deleteSession(context, sessionId) }
        _status.update { it - sessionId }
        // The engine keeps the session's log: its id must not come back as a new conversation (#57).
        resumedIn.remove(sessionId); permissionGeneration.remove(sessionId); turnGrants.remove(sessionId); logSeqs.forget(sessionId)
        memoryTurns.remove(sessionId)
        agentExport.removeSession(sessionId)
        clearConversationInstructions(sessionId)
        settings.setSessionSubagent(sessionId, null)
        PanelSession.forget(context, sessionId)
        _deleted.emit(sessionId)
    }

    private suspend fun removeSupersededEdits() {
        suspend fun userMessageIds(id: String): Set<String> = dao.engineUserMessages(id).mapNotNullTo(HashSet()) { event ->
            val data = runCatching { RpcJson.parseToJsonElement(event.json) as? JsonObject }.getOrNull()
            data?.takeIf { it.o("source")?.s("kind") == "user" }?.s("id")?.takeIf { it.isNotBlank() }
        }
        // Inspect every original before deleting any: an edit can itself have been edited.
        val originals = dao.localEditsWithSource().mapNotNull { edit ->
            val sourceId = edit.forkOf ?: return@mapNotNull null
            if (sourceId == edit.id) return@mapNotNull null
            val originalMessages = userMessageIds(sourceId)
            sourceId.takeIf { originalMessages.isNotEmpty() && userMessageIds(edit.id).any { it !in originalMessages } }
        }.distinct()
        originals.forEach { id -> if (dao.get(id)?.running == false) delete(id) }
    }

    /** A remote host entry was deleted (#51): its conversations go from this phone (the computer keeps its own logs). */
    suspend fun deleteHostConversations(hostId: String) {
        dao.idsOfHost(hostId).forEach { id -> if (dao.get(id)?.parentId == null) delete(id) }
    }

    // ---- edit / retry / fork (#2) ----------------------------------------------------------------

    /** Forks inherit the source binding. Exclude simultaneous rebinds and explicit cwd changes for that session. */
    private val workspaceEdits = ConcurrentHashMap.newKeySet<String>()

    /**
     * 编辑 / 重试 (#2): a new conversation that is [sessionId] up to the turn [messageId] opened (dsh's fork,
     * see [ForkKind]), which then sends [text] as its next message, with [kept] (the original message's
     * attachments, by their dsh reference) and [images] (newly attached). [show] gets the conversation
     * to show: the new one at once, the source again when the fork fails (said in a toast; an edited
     * text goes back into the source's composer). Refused while the source runs.
     */
    suspend fun resend(sessionId: String, messageId: String, kind: ForkKind, text: String, images: List<Pair<String, String>>,
                       kept: List<JsonObject>, show: (String) -> Unit, space: JianSpace? = null): Boolean {
        val child = branch(sessionId, messageId, kind, show)
        if (child == null) {
            if (kind == ForkKind.Edit && text.isNotBlank()) mutate(sessionId) { it.copy(restoredDraft = listOfNotNull(it.restoredDraft, text).joinToString("\n\n")) }
            return false
        }
        val accepted = prompt(child, text, images = images, attachments = kept, space = space)
        // Keep the source recoverable until the engine accepts the replacement message.
        if (accepted && kind == ForkKind.Edit) delete(sessionId)
        return accepted
    }

    /** 从这里分叉 (#2): a new conversation with [sessionId]'s log up to the end of a turn (before [nextMessageId]; null: all of it). */
    suspend fun fork(sessionId: String, nextMessageId: String?, show: (String) -> Unit): Boolean {
        val child = branch(sessionId, nextMessageId, ForkKind.Fork, show) ?: return false
        mutate(child) { it.idle() }
        if (!hasRunning()) engine.scheduleIdleShutdown()
        return true
    }

    /**
     * Makes the fork: the new conversation's row and its copy of the source's log before the cut ([Forks.cut]),
     * shown at once as waiting for the engine, then the engine's own fork of the session (`android/session/fork`,
     * ENGINE-CONTRACT §2). The source is resumed first when an earlier engine process had it open (dsh migrates
     * and repairs a stored log on resume). The engine's closers of a turn cut in the middle are logged after
     * the copy. Returns the new id, or null (the new conversation is discarded).
     */
    private suspend fun branch(sessionId: String, beforeMessageId: String?, kind: ForkKind, show: (String) -> Unit): String? {
        val source = flowOf(sessionId).value
        if (source.running) { toast(context.getString(R.string.fork_busy)); return null }
        // android/session/fork is plugin-guard's: a computer's stock dsh cannot fork (#51; the UI offers none there).
        if (source.hostId != null) { toast(context.getString(R.string.fork_failed, context.getString(R.string.remote_fork_unsupported))); return null }
        val row = dao.get(sessionId)
        val cut = Forks.cut(source.events, beforeMessageId)
        if (row == null || cut == null) { toast(context.getString(R.string.fork_failed, "message not found")); return null }
        if (!workspaceEdits.add(sessionId)) return null
        val child = newSessionId()
        try {
            workspaces.ensure(sessionId, Projector.workingDirectory(source.events) ?: Workspace.home(context).path)
            try {
                conversationInstructions.inherit(sessionId, child)
            } catch (error: java.io.IOException) {
                toast(context.getString(R.string.fork_failed, error.message ?: error.javaClass.simpleName))
                return null
            }
            workspaces.inherit(sessionId, child)
            val now = System.currentTimeMillis()
            val copied = source.events.subList(0, cut).toList()
            dao.upsert(row.copy(id = child, title = if (kind == ForkKind.Fork) context.getString(R.string.fork_title, row.title) else row.title,
                createdAt = now, updatedAt = now, ruleId = null, running = false, parentId = null, archived = false, unread = false,
                modeId = null, pinned = row.pinned && kind.replacesSource, forkOf = sessionId, forkKind = kind.id))
            dao.insertEvents(copied.map { EventEntity(child, it.seq, it.type, it.data.toString(), it.time) })
            withContext(Dispatchers.IO) { ShotStore.copySession(context, sessionId, child) }
            ownedRoots += child
            mutate(child) { it.copy(running = true, startingEngine = true, runStartedAt = now) }
            show(child)
            val closers = try {
                engineFork(sessionId, child, beforeMessageId, inherits = copied.any { it.seq >= 0 })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w(TAG, "fork of $sessionId failed", e)
                discard(child)
                show(sessionId)
                toast(context.getString(R.string.fork_failed, (e as? NoCredentialsException)?.let { context.getString(R.string.err_no_key) } ?: e.message ?: e.javaClass.simpleName))
                return null
            }
            var seq = (copied.maxOfOrNull { it.seq } ?: -1L).coerceAtLeast(-1L)
            closers.forEach { c ->
                val type = c.s("type") ?: return@forEach
                if (type in UNLOGGED) return@forEach
                val e = LoggedEvent(++seq, type, c.l("time") ?: now, c.o("data") ?: JsonObject(emptyMap()))
                dao.insertEvent(EventEntity(child, e.seq, e.type, e.data.toString(), e.time))
                mutate(child) { s -> s.copy(events = s.events + e) }
            }
            android.util.Log.i(TAG, "session $sessionId forked (${kind.id}) into $child: ${copied.size} events, ${closers.size} closers")
            return child
        } finally {
            workspaceEdits.remove(sessionId)
        }
    }

    /** The engine side of [branch]; nothing to do when the kept part never reached the engine. Returns the closers. */
    private suspend fun engineFork(sessionId: String, child: String, beforeMessageId: String?, inherits: Boolean): List<JsonObject> {
        if (!inherits) return emptyList()
        engine.cancelIdleShutdown()
        val sdk = engine.sdk(engine.sessionRoute(runModel(sessionId)))
        engine.markSessionOpened()
        val gen = engine.generation
        if (resumedIn[sessionId] != gen) {
            requireResume(sdk, sessionId)
            resumedIn[sessionId] = gen
        }
        val result = sdk.request("android/session/fork", buildJsonObject {
            put("sessionId", sessionId)
            put("childSessionId", child)
            beforeMessageId?.let { put("beforeMessageId", it) }
        }) as? JsonObject
        return result?.a("closers")?.mapNotNull { it as? JsonObject }.orEmpty()
    }

    /** A fork that failed: its conversation goes away without a trace (never shown in the list). */
    private suspend fun discard(child: String) {
        deletedIds += child
        dao.delete(child); dao.deleteEvents(child)
        capabilities.forgetSoftwareSkills(child)
        ShotStore.deleteSession(context, child)
        states.remove(child); ownedRoots -= child
        _status.update { it - child }
        clearConversationInstructions(child)
    }

    private suspend fun clearConversationInstructions(sessionId: String) {
        try {
            conversationInstructions.write(sessionId, "")
        } catch (error: java.io.IOException) {
            android.util.Log.w(TAG, "could not remove conversation instructions", error)
        }
    }

    private suspend fun toast(text: String) = withContext(Dispatchers.Main) {
        android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
    }

    // ---- SDK callbacks ---------------------------------------------------------------------------

    /** Maps a dsh event seq to its log seq (see [LogSeqs]); the log's newest seq is read only when a generation starts. */
    private suspend fun logSeq(sessionId: String, gen: Int, seq: Long): Long =
        logSeqs.mapped(sessionId, gen, seq) ?: logSeqs.start(sessionId, gen, seq, flowOf(sessionId).value.events.maxOfOrNull { it.seq } ?: -1L).also { mapped ->
            if (mapped != seq) android.util.Log.i(TAG, "session $sessionId gen $gen: engine seq $seq was already logged; logging from $mapped")
        }

    /** A notification of [source]'s generation [gen] (the embedded engine, or a computer's dsh, #51). */
    suspend fun onNotification(method: String, params: JsonObject, gen: Int, source: SdkEngine = engine) {
        if (method.startsWith("android.ext.")) { extensions.get().onNotification(method, params); return }
        if (method == "subagent.started") {
            val parent = params.s("parentSessionId") ?: return
            val child = params.s("childSessionId") ?: return
            if (rootOf(parent) in deletedIds) return
            if (source.hostId == null) workspaces.inherit(parent, child)
            if (dao.get(child) == null) {
                val now = System.currentTimeMillis()
                dao.upsert(SessionEntity(child, "", now, now, ruleIdOfSession(parent), parentId = parent, hostId = source.hostId))
            }
            return
        }
        if (method == "user-question.cancelled") { params.s("requestId")?.let(::cancelQuestion); return }
        val sessionId = params.s("sessionId") ?: return
        if (sessionId in deletedIds || rootOf(sessionId) in deletedIds) return
        when (method) {
            "android.session.cancelling", "android.session.cancelled" -> {
                if (source.hostId != null || gen <= source.retiredGeneration) return
                val local = localDispatch[sessionId]?.takeIf { it.cancelling } ?: return
                if (method == "android.session.cancelling") cancelSessionRequests(flowOf(sessionId).value)
                else local.noticesDrained.complete(Unit)
            }
            "android.assistant.reply" -> {
                if (gen <= source.retiredGeneration) return
                // Scheduled and child agents may emit frames without a chat open. Only update
                // loaded sessions, and keep this path free of database writes and status updates.
                states[sessionId]?.update { live ->
                    if (live.running && live.hostId == source.hostId) live.withAssistantFrame(params) else live
                }
                states[sessionId]?.value?.let(checkpoints::capture)
            }
            "session.event" -> {
                val event = params.o("event") ?: return
                val type = event.s("type") ?: return
                val seq = logSeq(sessionId, gen, event.l("seq") ?: return)
                val time = event.l("time") ?: System.currentTimeMillis()
                if (type in UNLOGGED) return
                val op = event["surfaceOp"]
                val slimmed = slim(type, event.o("data") ?: JsonObject(emptyMap()))
                val data = slimmed.let {
                    val d = if (type == "assistant/message") it.withPublicSummary(states[sessionId]?.value?.assistantPreview) else it
                    // Keep a non-append surfaceOp (the pruner's `replace` of an old tool result): it is not a new result.
                    if (op == null || (op is JsonPrimitive && op.contentOrNull == "append")) d else JsonObject(d + (SURFACE_OP_KEY to op))
                }
                // Hold the flow across the insert. A reload afterwards would see this event as a duplicate.
                val flow = flowOf(sessionId)
                val resumingSteer = type == "turn/start" && flow.value.awaitingSteerRecovery()
                if (dao.get(sessionId) != null) dao.insertEvent(EventEntity(sessionId, seq, type, data.toString(), time))
                else if (source.androidExtensions) noteBackgroundSession(sessionId)
                val logged = LoggedEvent(seq, type, time, data)
                var appended = false
                mutate(flow) { s ->
                    appended = s.events.none { it.seq == seq }
                    if (!appended) s else s.copy(
                        events = s.events + logged,
                        assistantPreview = s.assistantPreview?.takeUnless { preview ->
                            type == "turn/end" || (type in ASSISTANT_SETTLEMENTS && preview.turn == data.i("turn") && preview.step == data.i("step"))
                        },
                    ).withLogged(logged)
                }
                if (appended && (type == "turn/start" || type == "turn/end")) turnGrants.remove(sessionId)
                if (appended && resumingSteer) appendLocal(sessionId, "app/notice", buildJsonObject {
                    put("text", context.getString(R.string.steer_resumed))
                })
                if (appended && source === engine && gen > source.retiredGeneration) logMission(sessionId, logged)
                logged.recordEngineUsage(EngineMetrics.shared, gen, local = source === engine && gen > source.retiredGeneration, appended = appended)
                if (type == "session/title") data.s("title")?.let { onEngineTitle(sessionId, it) }
                if (source.hostId == null && type == "turn/end") {
                    recordWorkspaceChanges(sessionId, time)
                }
            }
            "session.status" -> {
                // A torn-down generation's status (its tail drained after the loss) is not this run's.
                if (gen <= source.retiredGeneration) return
                val running = params.s("status") == "running"
                if (source.hostId == null && localDispatch[sessionId]?.let { local ->
                        synchronized(local) {
                            local.cancelling.also { if (it && !running) local.engineIdle = true }
                        }
                    } == true) return
                // A repeated idle while the session waits for the network must not end (or re-arm) the wait.
                if (!running) {
                    val live = flowOf(sessionId).value
                    // Don't dispatch another prompt or announce completion during the SDK idle handoff.
                    if (live.waitingForNetwork || live.awaitingSteerRecovery()) return
                }
                dao.setRunning(sessionId, running)
                mutate(sessionId) { it.copy(running = running, startingEngine = false, runStartedAt = if (running) (it.runStartedAt ?: System.currentTimeMillis()) else null,
                    assistantPreview = it.assistantPreview.takeIf { running }) }
                if (!running) onTurnFinished(sessionId)
            }
        }
    }

    @Volatile private var backgroundSeen = false

    /** A plugin's background session ran ([SessionVisibility]): 设置 → 扩展 may suggest 引擎常驻 (#52). Stored once. */
    private suspend fun noteBackgroundSession(sessionId: String) {
        if (backgroundSeen || ruleIdOfSession(sessionId) != null) return
        backgroundSeen = true
        if (!settings.current().pluginBackgroundSeen) runCatching { settings.setPluginBackgroundSeen() }
    }

    /**
     * Drops the bulky model stream from assistant events, keeping its first-token time and (for a
     * failed `assistant/attempt`, whose usage exists only in the stream) its last usage report.
     */
    private fun slim(type: String, data: JsonObject): JsonObject {
        return if (type in ASSISTANT_SETTLEMENTS) slimAssistantData(data) else data
    }

    suspend fun onServerRequest(method: String, params: JsonObject, gen: Int, source: SdkEngine): JsonElement {
        val id = params.s("sessionId") ?: throw JsonRpcException(-32602, "missing session")
        val owner = rootOf(id)
        val row = dao.get(owner)
        val live = states[owner]?.value
        fun matches() = (row != null || live != null) &&
            permissionSourceMatches(if (row != null) row.hostId else live?.hostId, source.hostId, gen, source.generation) &&
            owner !in deletedIds && source.sdkIfReady() != null
        if (!matches()) throw JsonRpcException(-32602, "inactive conversation or host")
        val result = when (method) {
            "approval/request" -> buildJsonObject { put("outcome", approve(params)) }
            "user-question/ask" -> ask(params)
            else -> throw JsonRpcException(-32601, "unsupported $method")
        }
        if (!matches()) throw JsonRpcException(-32602, "conversation disconnected")
        return result
    }

    private suspend fun approve(p: JsonObject, review: Boolean = false): String {
        // Approvals belong to the root conversation. dsh sends them for root sessions only (a subagent's
        // approval policy is pinned to `never`); a child id would resolve to its root here.
        val sessionId = rootOf(p.s("sessionId") ?: return "rejected")
        val tool = p.s("toolName") ?: return "rejected"
        val ruleId = ruleIdOfSession(sessionId)
        if (ruleId != null) {
            // An automation allowlist cannot answer an interactive outgoing-message review.
            if (requiresAttendedSend(tool)) return "rejected"
            // Unattended: never prompt; allow only what the rule's owner approved.
            val spec = rules.get(ruleId)?.let { RpcJson.decodeFromString(RuleSpec.serializer(), it.specJson) }
            return if (spec != null && tool in spec.allowedTools) "allowed-once" else "rejected"
        }
        val preset = currentPermission(sessionId)
        val risk = capabilities.descriptor(tool)?.risk ?: Risk.write
        android.util.Log.i(TAG, "approval $tool (risk $risk) for $sessionId (from ${p.s("sessionId")}), preset ${preset.id}")
        val originalReason = p.s("reason")
        val extensionReason = extensionApprovalReason(originalReason, tool)
        val explicitAsk = review || extensionReason != null
        automaticToolApproval(preset, tool, risk, explicitAsk)?.let { return if (it) "allowed-once" else "rejected" }
        val key = UUID.randomUUID().toString()
        val callId = p.s("callId")
        val flow = flowOf(sessionId)
        val turn = flow.value.approvalTurn()
        val events = callEvents(sessionId, p.s("sessionId"), callId, tool)
        if (currentPermission(sessionId) != preset || flow.value.approvalTurn() != turn) return "rejected"
        val args = events?.lastOrNull { it.type == "tool/call" && it.data.s("callId") == callId && it.data.s("name") == tool }?.data?.s("arguments")
        val grant = if (turn != null && canGrantToolForTurn(tool, risk, explicitAsk))
            turnApprovalScope(tool, args)?.let { turn to it } else null
        if (grant != null && turnGrants[sessionId]?.contains(grant) == true) return "allowed-once"
        val deferred = CompletableDeferred<ApprovalOutcome>()
        approvals[key] = deferred
        val outcome = awaitCard(sessionId, PendingApproval(key, sessionId, tool, callId, extensionReason ?: originalReason,
            args, risk, canAllowTurn = grant != null, screenGroup = grant?.second?.startsWith("screen:") == true,
            modelPurpose = events?.approvalPurpose(tool, callId)), key, approvals, deferred) {
            if (!AppVisibility.isForeground) announceWaiting(sessionId, context.getString(R.string.notif_approval_title), context.getString(R.string.notif_approval_text, tool))
        }
        android.util.Log.i(TAG, "approval $tool answered $outcome; preset now ${flowOf(sessionId).value.preset.id}")
        if (currentPermission(sessionId) != preset || flow.value.approvalTurn() != turn) return "rejected"
        return when (outcome) {
            ApprovalOutcome.AllowOnce -> "allowed-once"
            ApprovalOutcome.AllowTurn -> if (grant != null) {
                turnGrants.getOrPut(sessionId) { ConcurrentHashMap.newKeySet() }.add(grant)
                states.refresh(flow)
                "allowed-once"
            } else "rejected"
            ApprovalOutcome.Reject -> "rejected"
        }
    }

    // Raw chat history is never part of automatic recall. Even Full requires an exact, one-off grant.
    internal suspend fun memoryHistory(sessionId: String, callId: String, term: String, offset: Int): List<String>? {
        val access = memoryAccess(sessionId) ?: return null
        require(term.length in 2..80 && offset in 0..39 && io.github.jackwener.dsh.core.mainchat.safeMemoryText(term))
        val scopeName = if (access.projectId == null) "普通对话" else "本项目"
        val key = UUID.randomUUID().toString()
        val answer = CompletableDeferred<ApprovalOutcome>()
        approvals[key] = answer
        val outcome = awaitCard(sessionId, PendingApproval(key, sessionId, "memory_search", callId,
            "允许本次搜索${scopeName}中你发过的「$term」，并向当前模型提供最多 5 条匹配原文？", null,
            Risk.sensitive, canAllowTurn = false), key, approvals, answer) {
            if (!AppVisibility.isForeground) announceWaiting(sessionId, context.getString(R.string.notif_approval_title), context.getString(R.string.notif_approval_text, "memory_search"))
        }
        if (outcome != ApprovalOutcome.AllowOnce || memoryAccess(sessionId) !== access) return null
        val snapshot = workspaces.state.value
        val ids = dao.all().asReversed().asSequence().map { it.id }.filter { id ->
            id != sessionId && id !in deletedIds && ruleIdOfSession(id) == null &&
                snapshot.memorySpace(id, 0)?.let { it.projectId == access.projectId } == true
        }.take(100).toList()
        if (ids.isEmpty()) return emptyList()
        val matches = dao.memoryHistory(ids, term).mapNotNull { event ->
            val data = runCatching { event.toLogged().data }.getOrNull() ?: return@mapNotNull null
            if (data.o("source")?.s("kind") != "user") return@mapNotNull null
            val text = textOf(data["content"]).trim()
            if (text.length !in 2..500 || !text.contains(term, ignoreCase = true) || text.startsWith(APP_PROMPT_PREFIX) ||
                !io.github.jackwener.dsh.core.mainchat.safeMemoryText(text)) return@mapNotNull null
            "历史原文（非当前偏好） ${event.time} $text"
        }.distinct().drop(offset).take(5)
        return matches.takeIf { memoryAccess(sessionId) === access && workspaces.state.value == snapshot && ids.none { it in deletedIds } }
    }

    internal suspend fun approveGlobalMemory(sessionId: String, callId: String, write: Boolean, args: JsonObject): Boolean {
        val access = memoryAccess(sessionId, write) ?: return false
        val project = workspaces.project(access.projectId ?: return false) ?: return false
        val tool = if (write) "memory_update" else "memory_search"
        val action = if (write) "写入全局记忆" else "查询全局记忆并将结果用于本项目"
        val headline = "允许项目「${project.name}」本次${action}？\n$args"
        val key = UUID.randomUUID().toString()
        val answer = CompletableDeferred<ApprovalOutcome>()
        approvals[key] = answer
        val outcome = awaitCard(sessionId, PendingApproval(key, sessionId, tool, callId, headline, null,
            if (write) Risk.write else Risk.sensitive, canAllowTurn = false), key, approvals, answer) {
            if (!AppVisibility.isForeground) announceWaiting(sessionId, context.getString(R.string.notif_approval_title), context.getString(R.string.notif_approval_text, tool))
        }
        return outcome == ApprovalOutcome.AllowOnce && memoryAccess(sessionId, write) === access
    }

    /** File grants and workspace identity still apply in Full; Ask confirms the exact transfer. */
    internal suspend fun approveAgentExport(
        sessionId: String, callId: String, path: String, move: Boolean,
        destinationDirectory: suspend (WorkspaceBinding) -> String,
    ): Pair<WorkspaceBinding, String>? {
        val owner = rootOf(sessionId)
        val entity = dao.get(owner) ?: return null
        if (entity.parentId != null || entity.hostId != null || entity.ruleId != null || ruleIdOfSession(owner) != null) return null
        val state = flowOf(owner)
        val binding = workspaces.binding(owner) ?: return null
        if (!state.value.running || currentPermission(owner) == PermissionPreset.ReadOnly) return null
        val directory = destinationDirectory(binding)
        if (currentPermission(owner) == PermissionPreset.Full) {
            return (binding to directory).takeIf {
                owner !in deletedIds && state.value.running && workspaces.binding(owner) == binding &&
                    currentPermission(owner) == PermissionPreset.Full
            }
        }
        val tool = if (move) AgentExportTools.MOVE else AgentExportTools.COPY
        val risk = if (move) Risk.dangerous else Risk.write
        val key = UUID.randomUUID().toString()
        val answer = CompletableDeferred<ApprovalOutcome>()
        approvals[key] = answer
        val headline = context.getString(if (move) R.string.agent_move_approval else R.string.agent_copy_approval, path, directory)
        val outcome = awaitCard(owner, PendingApproval(key, owner, tool, callId, headline, null, risk, canAllowTurn = false), key, approvals, answer) {
            if (!AppVisibility.isForeground) announceWaiting(owner, context.getString(R.string.notif_approval_title), context.getString(R.string.notif_approval_text, tool))
        }
        return (binding to directory).takeIf {
            outcome == ApprovalOutcome.AllowOnce && state.value.running && currentPermission(owner) != PermissionPreset.ReadOnly &&
                workspaces.binding(owner) == binding
        }
    }

    internal suspend fun approveBrowserDownload(
        callId: String,
        offer: BrowserAttachmentOffer,
        builtIn: Boolean,
        allowAutomaticBackground: Boolean,
        missingCompanionGrant: Boolean = false,
        waitForConfirmation: suspend (suspend () -> ApprovalOutcome) -> ApprovalOutcome,
    ): BrowserAttachmentApproval? {
        val owner = offer.binding.sessionId
        val entity = dao.get(owner) ?: return null
        if (entity.parentId != null || entity.hostId != null || entity.ruleId != null || ruleIdOfSession(owner) != null) return null
        val state = flowOf(owner)
        val attempt = attempts[owner]
        fun currentTurnStart(): Long? = state.value.events.lastOrNull { it.type == "turn/start" }?.seq
        val turnStart = currentTurnStart() ?: return null
        val preset = currentPermission(owner)
        if (!state.value.running || preset == PermissionPreset.ReadOnly) return null
        if (preset == PermissionPreset.Full && missingCompanionGrant) {
            throw BrowserFailure("jian_download_authorization_required",
                "简应用的公开附件下载尚未授权或已过期。请到 SugarDot → 设置 → 多应用联通 → 授权下载，一次授权后返回；本次未提交下载，也无需先确认同一文件。")
        }
        val automatic = allowAutomaticBackground && preset == PermissionPreset.Full
        fun isCurrent(): Boolean = owner !in deletedIds && state.value.running && state.value.preset != PermissionPreset.ReadOnly &&
            (!automatic || state.value.preset == PermissionPreset.Full) &&
            attempts[owner] == attempt && currentTurnStart() == turnStart && workspaces.binding(owner) == offer.binding

        if (!isCurrent()) return null
        if (!automatic) {
            val outcome = waitForConfirmation {
                val key = UUID.randomUUID().toString()
                val answer = CompletableDeferred<ApprovalOutcome>()
                val source = offer.url.toString().let { if (it.length > 240) it.take(239) + "…" else it }
                val headline = context.getString(R.string.browser_download_approval, source, "$DOWNLOAD_DIRECTORY/${offer.name}",
                    offer.mimeType ?: context.getString(R.string.browser_download_unknown),
                    offer.size?.let { android.text.format.Formatter.formatShortFileSize(context, it) } ?: context.getString(R.string.browser_download_unknown))
                val tool = BrowserTools.DOWNLOAD
                approvals[key] = answer
                awaitCard(owner, PendingApproval(key, owner, tool, callId, headline, null, Risk.write,
                    canAllowTurn = false), key, approvals, answer) {
                    if (!AppVisibility.isForeground) announceWaiting(owner, context.getString(R.string.notif_approval_title), context.getString(R.string.notif_approval_text, tool))
                }
            }
            if (outcome != ApprovalOutcome.AllowOnce || !isCurrent()) return null
        }
        return BrowserAttachmentApproval(::isCurrent, "t$turnStart", builtIn) { path ->
            if (owner in deletedIds || workspaces.binding(owner) != offer.binding) {
                throw BrowserFailure("download_workspace_changed", "The private workspace changed. No file was saved.")
            }
            appendLocal(owner, BROWSER_DOWNLOAD_SAVED, buildJsonObject {
                put("callId", callId)
                put("turnStart", turnStart)
                put("root", offer.binding.rootPath)
                put("path", path)
            })
        }
    }

    /**
     * Shows [card] in [owner]'s composer slot (queued behind earlier cards of its kind) until
     * [deferred] is answered, or the request is cancelled because its engine generation ended. The
     * card always leaves the slot, even when the waiting coroutine is cancelled.
     */
    private suspend fun <T> awaitCard(owner: String, card: Any, key: String, registry: MutableMap<String, CompletableDeferred<T>>,
                                      deferred: CompletableDeferred<T>, announce: suspend () -> Unit): T {
        val started = android.os.SystemClock.elapsedRealtime()
        try {
            mutate(owner) { it.withPending(card) }
            if (card is PendingApproval && currentPermission(owner) == PermissionPreset.ReadOnly)
                approvals[key]?.complete(ApprovalOutcome.Reject)
            if (!deferred.isCompleted) announce()
            return deferred.await()
        } finally {
            registry.remove(key)
            withContext(NonCancellable) {
                mutate(owner) { it.withoutPending(key) }
                if ((card is PendingApproval || card is PendingPermission) && owner !in deletedIds) {
                    runCatching { appendLocal(owner, "app/authorization-wait", buildJsonObject {
                        put("durationMs", android.os.SystemClock.elapsedRealtime() - started)
                    }) }
                }
            }
        }
    }

    private suspend fun callEvents(root: String, own: String?, callId: String?, tool: String): List<LoggedEvent>? {
        if (callId.isNullOrBlank()) return null
        val sessions = listOfNotNull(own, root).distinct().map { flowOf(it) }
        // The RPC request and its tool event can arrive on different coroutines.
        return withTimeoutOrNull(500L) {
            combine(sessions) { states ->
                states.firstOrNull { state -> state.events.asReversed().any {
                    it.type == "tool/call" && it.data.s("callId") == callId && it.data.s("name") == tool
                } }?.events
            }.first { it != null }
        }
    }

    fun answerApproval(requestKey: String, outcome: ApprovalOutcome) = approvals[requestKey]?.complete(outcome) == true

    /** Complete exactly one outstanding card as skipped, then use the normal chat transport.
     * A second tap, a stale session, or a completed card cannot post another message. */
    internal fun messageFromCard(owner: String, card: Any, text: String): Boolean {
        val flow = states[owner] ?: return false
        if (owner in deletedIds || !flow.value.canReplyTo(card, text)) return false
        val skipped = when (card) {
            is PendingApproval -> approvals[card.requestKey]?.complete(ApprovalOutcome.Reject)
            is PendingPermission -> permissions[card.requestKey]?.complete(false)
            is PendingTakeover -> takeovers[card.requestKey]?.complete(TakeoverAnswer.Skip)
            is PendingQuestion -> completeQuestion(card.requestKey,
                card.questions.associate { it.id to (emptyList<String>() to null) })
            else -> false
        }
        if (skipped != true) return false
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            if (states[owner] === flow && owner !in deletedIds) {
                send(owner, text.trim(), now = flow.value.steerable)
            }
        }
        return true
    }

    private fun endBrowserTask(sessionId: String) {
        val task = browserTasks.remove(sessionId) ?: return
        task.finish()
        states[sessionId]?.value?.questions?.filter { it.jianSpaceCard }?.forEach { spaceCards[it.requestKey]?.complete(null) }
        if (task.used) scope.launch { runCatching { jianBrowser.get().revoke(task.owner) } }
    }

    internal fun checkBrowserOpen(sessionId: String) {
        // A rejected picker also blocks attempts to retry via the default WebView in this turn.
        browserTasks[sessionId]?.checkActive()
    }

    internal suspend fun browserTask(sessionId: String): JianBrowserTask {
        val live = flowOf(sessionId).value
        if (!live.running || live.hostId != null || ruleIdOfSession(sessionId) != null || sessionId in deletedIds ||
            localDispatch[sessionId]?.cancelling == true) throw BrowserFailure("not_authorized", "当前任务无法使用简浏览器。")
        val task = browserTasks.computeIfAbsent(sessionId) { JianBrowserTask(null) }
        task.checkActive()
        task.used = true
        return task
    }

    internal suspend fun chooseBrowserSpace(sessionId: String, task: JianBrowserTask): JianSpace = task.choose {
        val key = UUID.randomUUID().toString()
        val item = PendingQuestion.Question("space", null, "选择简浏览器空间", "仅用于本次任务",
            JianSpace.entries.map { PendingQuestion.Option(it.label, it.description) }, false, allowCustom = false)
        val deferred = CompletableDeferred<JianSpace?>()
        spaceCards[key] = deferred
        withTimeoutOrNull(120_000L) {
            awaitCard(sessionId, PendingQuestion(key, sessionId, listOf(item), jianSpaceCard = true), key, spaceCards, deferred) {
                if (browserTasks[sessionId] !== task || !flowOf(sessionId).value.running) deferred.complete(null)
                else if (task.currentChoice() != null) deferred.complete(task.currentChoice())
                else if (!AppVisibility.isForeground) announceWaiting(sessionId, item.text, null)
            }
        }
    }

    internal suspend fun approveScreenAction(id: String, callId: String, tool: String, reason: String): Boolean {
        if (notebookPrompt(id) == null) return false
        return approve(buildJsonObject {
            put("sessionId", id)
            put("callId", callId)
            put("toolName", tool)
            put("reason", reason)
        }, review = true) == "allowed-once"
    }

    internal suspend fun approveJianClick(sessionId: String, callId: String, origin: String, label: String): Boolean {
        return approveBrowserAction(sessionId, callId, origin, label, "click", "jian_browser_click")
    }

    internal suspend fun approveBrowserAction(sessionId: String, callId: String, origin: String, label: String,
                                               action: String, tool: String = "browser_act"): Boolean {
        val owner = rootOf(sessionId)
        val live = flowOf(owner)
        if (ruleIdOfSession(owner) != null || live.value.hostId != null || !live.value.running) return false
        // This is the single review point for browser_act, after the backend resolves the target.
        if (action in setOf("scroll", "back")) return currentPermission(owner) != PermissionPreset.ReadOnly
        val outcome = approve(buildJsonObject {
            put("sessionId", owner)
            put("callId", callId)
            put("toolName", tool)
            put("reason", "$origin · $action · $label")
        }, review = browserRequiresReview(action, label))
        return outcome == "allowed-once" && owner !in deletedIds && live.value.running &&
            currentPermission(owner) != PermissionPreset.ReadOnly
    }

    /** First-party card. Its choices go neither to the model nor the notification preview. */
    internal suspend fun askPage(owner:String, key:String, labels:List<String>, detail:String, bitmap:android.graphics.Bitmap, open:()->Unit):Pair<String,String> {
        val options=listOf("A · ${labels[0]}", "B · ${labels[1]}", "都不是")
        val item=PendingQuestion.Question(key,null,"你要哪一个？",detail,options.map { PendingQuestion.Option(it,null) },false,true)
        val deferred=CompletableDeferred<JsonElement>()
        questions[key]=deferred
        val reply=awaitCard(owner,PendingQuestion(key,owner,listOf(item),localPreview=bitmap,showPage=open),key,questions,deferred) {} as? JsonObject
        val row=(reply?.get("answers") as? JsonArray)?.singleOrNull() as? JsonObject
        if ((row?.get("id") as? JsonPrimitive)?.contentOrNull!=key) return "skip" to ""
        val choice=((row["selected"] as? JsonArray)?.singleOrNull() as? JsonPrimitive)?.contentOrNull
        val note=(row["custom"] as? JsonPrimitive)?.contentOrNull.orEmpty().take(400)
        return (listOf("a","b","neither").getOrNull(options.indexOf(choice)) ?: if(note.isBlank()) "skip" else "other") to note
    }

    internal suspend fun pickJianOption(sessionId: String, title: String, options: List<String>, detail: String? = null): Int? {
        val owner = rootOf(sessionId)
        if (ruleIdOfSession(owner) != null) return null
        val key = UUID.randomUUID().toString()
        val item = PendingQuestion.Question(
            id = "selection", header = null, text = title, detail = detail,
            options = options.map { PendingQuestion.Option(it, null) }, multi = false, allowCustom = false,
        )
        val deferred = CompletableDeferred<JsonElement>()
        questions[key] = deferred
        val reply = awaitCard(owner, PendingQuestion(key, owner, listOf(item)), key, questions, deferred) {
            if (!AppVisibility.isForeground) announceWaiting(owner, context.getString(R.string.notif_question_title), null)
        } as? JsonObject ?: return null
        val row = (reply["answers"] as? JsonArray)?.singleOrNull() as? JsonObject ?: return null
        if ((row["id"] as? JsonPrimitive)?.contentOrNull != item.id || row["custom"] != null) return null
        val choice = ((row["selected"] as? JsonArray)?.singleOrNull() as? JsonPrimitive)?.contentOrNull ?: return null
        return options.indexOf(choice).takeIf { it >= 0 }
    }

    private suspend fun ask(p: JsonObject): JsonElement {
        val sessionId = p.s("sessionId") ?: throw JsonRpcException(-32602, "no session")
        // A subagent's own id has no rule prefix; the conversation it belongs to (its root) decides.
        val owner = rootOf(sessionId)
        if (ruleIdOfSession(owner) != null) throw JsonRpcException(-32000, "PROVIDER_ERROR: unattended session cannot ask the user")
        // Server request IDs are scoped to their peer. Never use them as process-wide card keys.
        val key = UUID.randomUUID().toString()
        val qs = p.a("questions")?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            PendingQuestion.Question(
                id = o.s("id") ?: return@mapNotNull null,
                header = o.s("header"),
                text = o.s("question") ?: o.s("text") ?: "",
                detail = o.s("detail"),
                options = o.a("options")?.mapNotNull { opt ->
                    when (opt) {
                        is JsonObject -> opt.s("label")?.let { PendingQuestion.Option(it, opt.s("description")) }
                        is JsonPrimitive -> PendingQuestion.Option(opt.content, null)
                        else -> null
                    }
                } ?: emptyList(),
                multi = o.b("multiSelect") == true,
            )
        } ?: emptyList()
        val deferred = CompletableDeferred<JsonElement>()
        questions[key] = deferred
        return awaitCard(owner, PendingQuestion(key, owner, qs), key, questions, deferred) {
            if (!AppVisibility.isForeground) announceWaiting(owner, context.getString(R.string.notif_question_title), qs.firstOrNull()?.text)
        }
    }

    private suspend fun rootOf(sessionId: String): String {
        var id = sessionId
        repeat(8) { id = dao.get(id)?.parentId ?: return id }
        return id
    }

    /** Called when the runtime cancels a pending question (`user-question.cancelled`). */
    fun cancelQuestion(requestKey: String) { questions[requestKey]?.completeExceptionally(JsonRpcException(-32000, "cancelled")) }

    internal fun answerSpace(q: PendingQuestion, label: String?): Boolean {
        if (!q.jianSpaceCard || states[q.sessionId]?.value?.question !== q) return false
        return spaceCards[q.requestKey]?.complete(JianSpace.entries.singleOrNull { it.label == label }) == true
    }

    /** answers: questionId -> selected labels plus an optional custom text. */
    fun answerQuestion(requestKey: String, answers: Map<String, Pair<List<String>, String?>>) =
        completeQuestion(requestKey, answers) == true

    private fun completeQuestion(requestKey: String, answers: Map<String, Pair<List<String>, String?>>): Boolean? {
        return questions[requestKey]?.complete(buildJsonObject {
            putJsonArray("answers") {
                answers.forEach { (id, a) -> addJsonObject {
                    put("id", id)
                    put("selected", buildJsonArray { a.first.forEach { add(it) } })
                    a.second?.takeIf { it.isNotBlank() }?.let { put("custom", it) }
                } }
            }
        })
    }

    /**
     * A device tool needs an Android permission that is not granted. Shows the permission card in
     * the composer slot and suspends until the user grants (true, the call is retried) or declines.
     */
    suspend fun requestPermission(sessionId: String, toolName: String, what: String, permissionId: String? = null): Boolean {
        val owner = rootOf(sessionId)
        val id = permissionId ?: permissionIdFor(what)
        return systemPermissionRequests.request(owner, id ?: what) { deferred ->
            val key = UUID.randomUUID().toString()
            permissions[key] = deferred
            awaitCard(owner, PendingPermission(key, owner, toolName, id, what), key, permissions, deferred) {
                if (!AppVisibility.isForeground) announceWaiting(owner, context.getString(R.string.perm_card_strip), what)
            }
        }
    }

    fun answerPermission(requestKey: String, granted: Boolean) { permissions[requestKey]?.complete(granted) }

    /**
     * A step only the user can do (hand_to_user, a protected page): the 我来处理 / 跳过 card. On 我来处理
     * [handOver] puts the app on the user's screen (false: it already is there) and the card turns into
     * 处理好了 / 我自己做完了 / 不做了. Returns the final answer; [TakeoverAnswer.Abort] also when the
     * request is cancelled with its engine generation.
     */
    suspend fun requestTakeover(sessionId: String, toolName: String, reason: String, kind: String, handOver: suspend () -> Boolean): TakeoverAnswer {
        val owner = rootOf(sessionId)
        val key = UUID.randomUUID().toString()
        var card = PendingTakeover(key, owner, toolName, reason, kind)
        try {
            var deferred = CompletableDeferred<TakeoverAnswer>().also { takeovers[key] = it }
            mutate(owner) { it.withPending(card) }
            announceWaiting(owner, context.getString(R.string.takeover_title), reason, Notifications.ID_SESSION_TAKEOVER)
            val first = deferred.await()
            if (first != TakeoverAnswer.Start) return first
            // Taps while the app moves still reach the first, answered card and are dropped.
            val moved = handOver()
            deferred = CompletableDeferred<TakeoverAnswer>().also { takeovers[key] = it }
            card = card.copy(stage = PendingTakeover.Stage.HandedOver, moved = moved)
            mutate(owner) { it.withTakeover(card) }
            return deferred.await()
        } finally {
            takeovers.remove(key)
            withContext(NonCancellable) {
                runCatching { Notifications.cancelSession(context, owner, Notifications.ID_SESSION_TAKEOVER) }
                mutate(owner) { it.withoutPending(key) }
            }
        }
    }

    fun answerTakeover(requestKey: String, answer: TakeoverAnswer) { takeovers[requestKey]?.complete(answer) }

    /**
     * A card of [sessionId]'s conversation waits for the user: its notification in slot [id] (SessionNotices:
     * only for the user's own sessions, muted or not). Also the unlock wait of a device call (CapabilityHub).
     */
    suspend fun announceWaiting(sessionId: String, headline: String, detail: String?, id: Int = Notifications.ID_SESSION) {
        val owner = rootOf(sessionId)
        SessionNotices.waiting(context, owner, dao.get(owner), flowOf(owner).value.title, headline, detail, id)
    }

    /** The wait announced in slot [id] is over. */
    suspend fun clearWaiting(sessionId: String, id: Int) = Notifications.cancelSession(context, rootOf(sessionId), id)

    /** Engine refused a step because a token/cost budget is exhausted. */
    suspend fun onBudgetExceeded(p: JsonObject) {
        val sessionId = p.s("sessionId") ?: return
        appendLocal(rootOf(sessionId), "app/notice", buildJsonObject {
            put("text", context.getString(R.string.budget_exceeded, p.s("kind") ?: "", p.s("used") ?: "", p.s("limit") ?: ""))
        })
    }

    /** A device call of [sessionId] waits for the phone to be unlocked. Ignored for a session that is no longer running. */
    suspend fun setWaitingForUnlock(sessionId: String, waiting: Boolean) = withContext(NonCancellable) {
        mutate(rootOf(sessionId)) {
            if ((waiting && !it.running) || it.waitingForUnlock == waiting) it
            else it.copy(waitingForUnlock = waiting, unlockSince = if (waiting) System.currentTimeMillis() else null)
        }
    }

    private suspend fun onTurnFinished(sessionId: String) {
        turnGrants.remove(sessionId)
        if (missions.peek(sessionId)?.let { it.active && it.turn != null } == true) haltMission(sessionId, "interrupted")
        if (missions.peek(sessionId)?.terminal != false && waitForNetwork(sessionId)) return
        val flow = flowOf(sessionId)
        val local = localDispatch[sessionId]
        val epoch = local?.stopEpoch?.get()
        val next = flow.takeNextWhenIdle()
        if (next != null) {
            states.refresh(flow)
            checkpoints.capture(flow.value); reportQueue(flow.value)
            scope.launch { if (local == null || local.stopEpoch.get() == epoch) prompt(sessionId, next.text, space = next.space) }
            return
        }
        val live = flow.value
        if (live.running) return
        if (!hasRunning(live.hostId)) engineOf(live.hostId).scheduleIdleShutdown()
        // Only the user's own conversations (#43): a plugin's background session has no row, a subagent has a parent.
        val row = dao.get(sessionId) ?: return
        if (!SessionVisibility.userFacing(sessionId, row)) return
        if (!isViewed(sessionId) || !AppVisibility.isForeground) dao.setUnread(sessionId, true)
        if (!AppVisibility.isForeground) {
            val last = Projector.conversation(live.events, running = false).turns.lastOrNull()
            SessionNotices.turnFinished(context, sessionId, row, live.title, last)
        }
    }

    /**
     * The turn just ended failed with a network-type model error ([NETWORK_CODES], already retried
     * for ~25 s by dsh's llm-retry) while the phone has no validated internet, e.g. the agent itself
     * turned Wi‑Fi off. Instead of a final failure the session stays running, waiting (no wake lock)
     * for the network, and then gets one continuation prompt. One automatic continuation per turn
     * (shared with [onEngineLost], see [autoContinued]): the continuation turn failing offline again
     * is a final failure. Stop or a new prompt ends the wait. Returns whether it waits.
     */
    private suspend fun waitForNetwork(sessionId: String): Boolean {
        val flow = flowOf(sessionId)
        val end = flow.value.events.lastOrNull { it.type == "turn/start" || it.type == "turn/end" }?.takeIf { it.type == "turn/end" } ?: return false
        val reason = end.data.o("reason")
        if (reason?.s("kind") != "error" || reason.o("error")?.s("code") !in NETWORK_CODES) return false
        if (!safeForAutomaticRecovery(flow.value.events)) return false
        // A computer's dsh (#51) has its own network: the phone being offline says nothing about its errors.
        if (flow.value.hostId != null) return false
        if (dao.get(sessionId)?.parentId != null || Connectivity.online(context) || !autoContinued.add(sessionId)) return false
        android.util.Log.w(TAG, "session $sessionId: turn failed offline; continuing when the network is back")
        // Marked running like a live turn, so an app restart meanwhile shows it as interrupted (继续).
        dao.setRunning(sessionId, true)
        mutate(sessionId) { it.copy(running = true, waitingForNetwork = true, runStartedAt = System.currentTimeMillis()) }
        appendLocal(sessionId, "app/notice", buildJsonObject { put("kind", NETWORK_WAIT); put("text", context.getString(R.string.network_wait)) })
        scope.launch {
            combine(Connectivity.onlineFlow(context), flow) { online, s -> online || !s.waitingForNetwork }.first { it }
            if (!flow.value.waitingForNetwork) return@launch
            mutate(sessionId) { it.copy(waitingForNetwork = false) }
            resumeAutomatically(sessionId, recoveryPrompt("networkRestored"), remote = false)
        }
        return true
    }

    /**
     * The engine channel closed unexpectedly (AC8). dsh's `session/resume` only repairs the
     * interrupted final turn (closes dangling tool calls) and cannot continue it, so recovery is:
     * after the [RestartPolicy][io.github.jackwener.dsh.core.engine.RestartPolicy] backoff
     * ([retryInMs]) each interrupted root session is resumed (prompt() does that once per engine
     * generation) and sent one continuation prompt that tells the model what happened. A session
     * gets one automatic continuation per turn; a second loss in the same turn, or an open circuit
     * breaker ([retryInMs] == null), leaves the visible engine_lost error with its 继续 button.
     */
    suspend fun onEngineLost(gen: Int, retryInMs: Long?, source: SdkEngine = engine, localExitCode: Int? = null) {
        if (stopping) return
        val hostId = source.hostId
        val remote = hostId != null
        val detail = if (remote) null else localExitCode?.let { context.getString(R.string.engine_child_exit_detail, it) }
        // A native SIGSEGV is not a transient transport loss. Retrying the interrupted turn can
        // immediately re-enter the same native/image path, producing a loop of provider errors.
        // Leave a visible retry action for the user instead.
        val nativeCrash = !remote && localExitCode == 139
        android.util.Log.w(TAG, "${if (remote) "remote $hostId" else "engine"} gen $gen lost; retry in $retryInMs ms${if (nativeCrash) " (native crash; auto-resume disabled)" else ""}")
        cancelPending(hostId)
        // A session waiting for the network has no turn in the engine; its continuation starts a new one.
        val waiting = states.values.map { it.value }.filter { it.waitingForNetwork }.map { it.sessionId }.toSet()
        // Only the lost runtime's conversations (#51).
        val running = states.values.map { it.value }.filter { it.running && it.hostId == hostId }.map { it.sessionId }.toSet() +
            dao.running().filter { it.hostId == hostId }.map { it.id } - waiting
        val roots = mutableListOf<String>()
        running.filterNot { hostId == null && localDispatch[it]?.cancelling == true }.forEach { id ->
            dao.setRunning(id, false)
            if (dao.get(id)?.parentId == null) roots += id
            else mutate(id) { it.idle() }
        }
        val recoveryCandidates = mutableListOf<String>()
        roots.forEach { id ->
            preservePartialReply(id)
            haltMission(id, "interrupted")
            if (missions.peek(id)?.terminal != false && !nativeCrash && retryInMs != null && safeForAutomaticRecovery(flowOf(id).value.events) && autoContinued.add(id)) {
                recoveryCandidates += id
                // Continues the same task: its queue stays and is sent after the continuation, as usual;
                // steers the lost engine never ran join it (the resumed engine drops them).
                mutate(id) { it.steersQueued().copy(running = true, startingEngine = true, runStartedAt = System.currentTimeMillis(), waitingForUnlock = false, assistantPreview = null) }
                appendLocal(id, "app/notice", buildJsonObject {
                    put("kind", ENGINE_RECOVERING)
                    put("text", listOfNotNull(context.getString(if (remote) R.string.remote_recovering else R.string.engine_recovering), detail).joinToString("\n"))
                })
            } else {
                mutate(id) { it.idle() }
                if (!remote) recordWorkspaceChanges(id)
                appendLocal(id, "app/error", buildJsonObject {
                    if (remote) {
                        put("kind", RemoteErrors.KIND); put("code", RemoteException.Kind.Disconnected.name)
                        put("message", context.getString(R.string.err_remote_lost))
                    } else {
                        put("kind", "engine_lost")
                        put("message", listOfNotNull(context.getString(if (retryInMs == null) R.string.err_engine_crash_loop else R.string.err_engine_lost), detail).joinToString("\n"))
                    }
                })
            }
        }
        if (retryInMs == null) return
        val resume = recoveryCandidates.toList()
        if (resume.isEmpty()) return
        scope.launch {
            delay(retryInMs)
            // Skip sessions the user stopped during the backoff.
            resume.filter { flowOf(it).value.running }.forEach { id -> scope.launch {
                resumeAutomatically(id, if (remote) recoveryPrompt("computerDisconnected") else recoveryPrompt("engineRestarted"), remote)
            } }
        }
    }

    private suspend fun resumeAutomatically(id: String, text: String, remote: Boolean) {
        val allowed = remote || withContext(Dispatchers.Main.immediate) {
            AppVisibility.isForeground || io.github.jackwener.dsh.core.platform.AutoStart.allowed(context)
        }
        if (!flowOf(id).value.running) return
        if (allowed) prompt(id, text, ruleIdOfSession(id))
        else fail(id, "engine_lost", context.getString(R.string.auto_resume_paused), null, null)
    }

    private companion object {
        const val TAG = "SessionStore"
        val ASSISTANT_SETTLEMENTS = setOf("assistant/message", "assistant/attempt")
        const val RESUME_RETRY_MS = 1_000L
        /** Tools that send messages to other people; the only ones full access still asks about. */

        /** Model error codes of a request that could not reach the provider (dsh LlmError). */
        val NETWORK_CODES = setOf("TRANSPORT", "TIMEOUT")

        /** App-local record of a user rename (#89). */
        const val USER_TITLE = "app/title"
        /** Log-only records the phone UI never shows; they carry the whole prompt and tool schema. */
        val UNLOGGED = setOf("request/header", "request/context", "system/message", "developer/message", "session/end-seed",
            // The title call's request (#89): it repeats the first message and reply.
            "session/title-llm-request",
            // A web search's DeepSeek Messages request (dsh 0.2.2); the web_search call and result show it.
            "web/deepseek-search-llm-request",
            // Ignore obsolete work-mode metadata in old logs and the engine's model-selection record.
            "plugin:android-mode/selected", "model/selection")

        /** Maps a PermissionMissingException description to a PermissionCatalog id. */
        fun permissionIdFor(what: String): String? {
            val w = what.lowercase()
            return when {
                "accessibility" in w -> "accessibility"
                "notification access" in w -> "notif_access"
                "all files" in w -> "files"
                "do not disturb" in w -> "dnd"
                "modify system" in w -> "write_settings"
                "shizuku" in w -> null
                "termux" in w -> "termux"
                "location" in w -> "location"
                "bluetooth" in w -> "bluetooth"
                else -> null
            }
        }
    }
}
