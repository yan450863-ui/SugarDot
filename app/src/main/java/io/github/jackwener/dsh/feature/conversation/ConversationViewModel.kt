package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.jackwener.dsh.core.capability.AgentScreen
import io.github.jackwener.dsh.core.capability.ScreenRoute
import io.github.jackwener.dsh.core.capability.routeFor
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.session.ApprovalOutcome
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.PendingApproval
import io.github.jackwener.dsh.core.session.PendingQuestion
import io.github.jackwener.dsh.core.session.Projector
import io.github.jackwener.dsh.core.session.ResolvedModel
import io.github.jackwener.dsh.core.session.SessionModel
import io.github.jackwener.dsh.core.session.SessionModels
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.session.TakeoverAnswer
import io.github.jackwener.dsh.core.session.TurnError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import io.github.jackwener.dsh.core.remote.RemoteEngines
import io.github.jackwener.dsh.core.remote.RemoteHost
import io.github.jackwener.dsh.core.remote.RemoteHostStore
import io.github.jackwener.dsh.core.remote.RemoteKind
import io.github.jackwener.dsh.core.remote.RemoteState
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.*
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Which representation of the session the top-bar toggle shows. */
enum class SessionView { Chat, Details }

/**
 * Live state, the conversation projected from its event log, and composer actions.
 * Shared by the home screen and the quick panel.
 */
@OptIn(ExperimentalCoroutinesApi::class)
open class ConversationController(
    protected val store: SessionStore,
    protected val engine: EngineManager,
    private val settingsRepo: SettingsRepository,
    protected val remoteHosts: RemoteHostStore,
    protected val remotes: RemoteEngines,
) : ViewModel() {
    private val sessionId = MutableStateFlow(store.lastSessionId() ?: store.newSessionId())
    val id: String get() = sessionId.value
    val currentId: StateFlow<String> = sessionId
    internal fun updateDelegation(mode: io.github.jackwener.dsh.core.data.SubagentMode?, limit: Int?, result: (Boolean?) -> Unit) {
        viewModelScope.launch {
            val synced = try { store.updateDelegation(mode, limit) }
            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { null }
            result(synced)
        }
    }
    internal fun subagents(parentId: String) = store.observeChildren(parentId)
    internal suspend fun setSessionSubagent(parentId: String, model: String?) {
        require(!retiredPhoneRoute(null, model)) { "请选择可用的模型" }
        store.setSessionSubagent(parentId, model)
    }
    internal fun buddyProgress(childId: String) = flow {
        emitAll(store.state(childId))
    }.distinctUntilChangedBy { Triple(it.events.size, it.running, it.assistantPreview != null) }
        .map { child ->
            val turn = Projector.conversation(child.events, child.running).turns.lastOrNull()
            BuddyProgress(turn, io.github.jackwener.dsh.core.session.sessionActivity(child, turn),
                child.events.lastOrNull()?.time ?: 0L)
        }.flowOn(Dispatchers.Default)
    val workspaceRepository = store.workspaces
    val conversationInstructions = store.conversationInstructions
    val workspaceChangeRepository = store.workspaceChanges
    val currentWorkspace = combine(currentId, workspaceRepository.state) { current, index -> index.bindings[current] }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    internal val workspaceArtifacts = combine(currentWorkspace, workspaceChangeRepository.revision) { binding, _ -> binding }
        .mapLatest { binding ->
            binding?.let { workspace ->
                val sets = workspaceChangeRepository.history(workspace.sessionId)
                val byTurn = sets.asReversed().asSequence().filter { change -> change.rootPath == workspace.rootPath }
                    .mapNotNull { change -> change.turnEndedAt?.let { end -> end to change } }.toMap()
                WorkspaceArtifacts(workspace, byTurn) { path, preview ->
                    openWorkspaceFile(workspace.sessionId, workspace.rootPath, path, preview)
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private val mutableDetailsTab = MutableStateFlow(2)
    val detailsTab: StateFlow<Int> = mutableDetailsTab
    data class RequestedWorkspaceFile(val sessionId: String, val rootPath: String, val relativePath: String, val preview: Boolean)
    val requestedWorkspaceFile = MutableStateFlow<RequestedWorkspaceFile?>(null)
    val workspaceDetails = MutableStateFlow<kotlinx.serialization.json.JsonObject?>(null)
    val workspaceError = MutableStateFlow<String?>(null)
    private val preparations = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<Result<Unit>>>()
    val preparingWorkspaces = MutableStateFlow<Set<String>>(emptySet())

    protected fun prepareWorkspace(targetId: String, action: suspend () -> Unit) {
        val previous = preparations[targetId]
        val pending = viewModelScope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            previous?.await()
            try {
                runCatching { action() }.also { result ->
                    if (id == targetId) workspaceError.value = result.exceptionOrNull()?.message
                }
            } finally { preparingWorkspaces.value = preparingWorkspaces.value - targetId }
        }
        preparations[targetId] = pending
        preparingWorkspaces.value = preparingWorkspaces.value + targetId
        pending.start()
    }

    suspend fun awaitWorkspace(targetId: String = id) {
        while (true) {
            val pending = preparations[targetId] ?: return
            val result = pending.await()
            if (preparations[targetId] === pending) { result.getOrThrow(); return }
        }
    }

    fun refreshWorkspaceDetails(stepId: String? = null) = viewModelScope.launch {
        val requested = id
        val result = runCatching { store.workspaceDetails(requested, stepId) }
        if (id == requested) {
            workspaceDetails.value = result.getOrNull()
            workspaceError.value = result.exceptionOrNull()?.message
        }
    }

    fun openDetails(tab: Int = 2) {
        requestedWorkspaceFile.value = null
        mutableDetailsTab.value = tab
        view.value = SessionView.Details
    }

    internal fun closeDetails() {
        view.value = SessionView.Chat
    }

    fun openWorkspaceFile(targetId: String, rootPath: String, relativePath: String, preview: Boolean) {
        if (id != targetId || workspaceRepository.binding(targetId)?.rootPath != rootPath) return
        requestedWorkspaceFile.value = RequestedWorkspaceFile(targetId, rootPath, relativePath, preview)
    }

    suspend fun ensureWorkspace(targetId: String = id): io.github.jackwener.dsh.core.workspace.WorkspaceBinding {
        awaitWorkspace(targetId)
        val target = store.state(targetId).value
        check(target.hostId == null) { "远程会话使用主机上的工作目录" }
        val legacy = if (workspaceRepository.binding(targetId) == null && target.events.any { it.seq >= 0 })
            Projector.workingDirectory(target.events) else null
        return workspaceRepository.ensure(targetId, legacy)
    }

    val engineState: StateFlow<EngineState> = engine.state
    val settings: StateFlow<Settings> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    internal val nativeDeepSeekAvailable = engine.nativeDeepSeekAvailable

    val live: StateFlow<SessionLive> = sessionId.flatMapLatest { id -> flow { emitAll(store.state(id)) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, SessionLive(sessionId.value))

    /**
     * The conversation's model (#53): its own, or the settings default (a new conversation, rows from
     * before #53); [ResolvedModel.fellBack] when its own is no longer available. The composer's chip
     * shows and changes this, never the default.
     */
    val model: StateFlow<ResolvedModel> = combine(live, settings) { l, st ->
        SessionModels.resolveConversation(l, st)
    }
        .stateIn(viewModelScope, SharingStarted.Eagerly, SessionModels.resolve(null, Settings()))

    /**
     * A model / effort change of a running conversation reaches its next model request (the engine
     * switches the route between steps); the composer says so while it runs.
     */
    val modelChangePending: StateFlow<Boolean> = live.map { it.running }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    internal val conversationBySession: StateFlow<Pair<String, Conversation>?> = flow {
        var previous: SessionLive? = null
        var conversation = Conversation()
        live.collect { frame ->
            val old = previous
            // The first text of each attempt is immediate. Only batch subsequent remote deltas.
            val prior = old?.assistantPreview
            val previewFrame = frame.assistantPreview
            val state = if (frame.hostId != null && old?.sessionId == frame.sessionId &&
                prior != null && prior.text.isNotBlank() && previewFrame?.attemptId == prior.attemptId &&
                previewFrame != prior) {
                kotlinx.coroutines.delay(96L)
                live.value
            } else frame
            if (old?.sessionId != state.sessionId || old.events !== state.events || old.running != state.running) {
                conversation = Projector.conversation(state.events, state.running)
            } else if (old.assistantPreview == state.assistantPreview) return@collect
            previous = state
            val preview = state.assistantPreview?.let { pending ->
                val visible = stableStreamPrefix(pending.text)
                if (visible === pending.text) pending else pending.copy(text = visible)
            }
            emit(state.sessionId to Projector.withAssistantPreview(conversation, preview))
        }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val conversation: StateFlow<Conversation> = conversationBySession
        .map { it?.second ?: Conversation() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Conversation())

    /** Remote mode (#51): the computer this conversation runs on and its link, or null (this phone). */
    internal val phoneModels get() = store.phoneModels
    internal fun phoneEngine(host: String) = remotes.engine(host)
    val remote: StateFlow<RemoteView?> = combine(live.map { it.hostId }.distinctUntilChanged(), remoteHosts.hosts, remotes.states) { hostId, hosts, states ->
        hostId?.let { id -> RemoteView(id, hosts.firstOrNull { it.id == id }, states[id] ?: RemoteState.Idle) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The shown conversation among its forks (#2): the line above its messages. */
    val lineage: StateFlow<io.github.jackwener.dsh.core.session.Lineage> = sessionId.flatMapLatest { id -> store.lineage(id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, io.github.jackwener.dsh.core.session.Lineage())

    val view = MutableStateFlow(SessionView.Chat)
    init {
        store.setViewing(this, id)
        // The conversation shown here was deleted (here, in the app's drawer while the quick panel shows it, …):
        // a new one, never a message under the deleted id (#57; the engine still has that session).
        viewModelScope.launch { store.deleted.collect { if (it == sessionId.value) newSession() } }
    }

    open fun open(id: String) {
        sessionId.value = id
        requestedWorkspaceFile.value = null
        closeDetails()
        workspaceDetails.value = null
        store.setViewing(this, id)
    }

    open fun newSession() {
        sessionId.value = store.newSessionId()
        requestedWorkspaceFile.value = null
        closeDetails()
        workspaceDetails.value = null
        store.setViewing(this, sessionId.value)
    }

    /** The session's preset is the store's own; [live] can still be the previous session's right after open/newSession. */
    internal val mission = sessionId.flatMapLatest { key -> flow { emitAll(store.missionState(key)) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null as io.github.jackwener.dsh.core.session.Mission?)

    internal fun taskAction(key: String, expected: io.github.jackwener.dsh.core.session.Mission?,
        action: io.github.jackwener.dsh.core.session.MissionAction?, raw: String = "", value: String = "",
        images: List<Pair<String, String>> = emptyList(), space: io.github.jackwener.dsh.core.ecosystem.JianSpace? = null,
        result: (Boolean) -> Unit = {}) = viewModelScope.launch {
        val ok = runCatching {
            if (sessionId.value != key) return@runCatching false
            awaitWorkspace(key)
            sessionId.value == key && store.taskAction(key, expected, action, raw, value, images, space)
        }.getOrDefault(false)
        result(ok)
    }

    fun send(text: String, images: List<Pair<String, String>> = emptyList(), now: Boolean = false,
             space: io.github.jackwener.dsh.core.ecosystem.JianSpace? = null,
             picked: List<ImageAttachment> = emptyList()) = viewModelScope.launch {
        val requested = sessionId.value
        val draft = draftFor(requested)
        val outgoing = draft.outgoing
        val accepted = try {
            awaitWorkspace(requested)
            withContext(Dispatchers.IO) { store.send(requested, text, images, now = now, space = space) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            workspaceError.value = e.message
            false
        }
        if (!accepted) {
            if (draft.outgoing === outgoing) draft.outgoing = outgoing?.copy(failed = true)
            draft.images.addAll(0, picked)
            draft.restoreMessage(text)
        }
    }

    /** The composer took [SessionLive.restoredDraft] (queued messages handed back after a stop or failure). */
    fun consumeRestoredDraft() = store.consumeRestoredDraft(sessionId.value)

    fun pauseTask(id: String) = viewModelScope.launch { store.pauseTask(id) }
    fun stop(id: String) = viewModelScope.launch { store.stop(id) }
    /** Ends the link to this conversation's computer (its runs stop); the next message connects again. */
    fun disconnectRemote(hostId: String) { remotes.disconnect(hostId) }
    fun connectRemote(hostId: String) { remotes.engine(hostId).connect() }
    /**
     * 编辑 / 重试 (#2): a new version of the conversation from before message [messageId], which sends [text]
     * ([kept]: the original's attachments, [images]: new ones). It is shown at once; the source again if the fork fails.
     */
    fun resend(messageId: String, kind: io.github.jackwener.dsh.core.session.ForkKind, text: String, images: List<Pair<String, String>>,
               kept: List<kotlinx.serialization.json.JsonObject>, space: io.github.jackwener.dsh.core.ecosystem.JianSpace? = null) = viewModelScope.launch {
        store.resend(sessionId.value, messageId, kind, text, images, kept, ::open, space)
    }
    /** 从这里分叉 (#2): a new conversation up to the end of a turn (before [nextMessageId]; null: all of it). */
    fun fork(nextMessageId: String?) = viewModelScope.launch { store.fork(sessionId.value, nextMessageId, ::open) }
    fun retry(e: TurnError) = viewModelScope.launch { store.retry(sessionId.value, e) }
    /** 继续 on a turn's end card (work remains). */
    fun continueTask() = viewModelScope.launch { store.continueTask(sessionId.value) }
    fun messageFromCard(owner: String, card: Any, text: String): Boolean =
        owner == sessionId.value && store.messageFromCard(owner, card, text)

    fun approve(a: PendingApproval, outcome: ApprovalOutcome): Boolean = store.answerApproval(a.requestKey, outcome)
    fun answer(q: PendingQuestion, answers: Map<String, Pair<List<String>, String?>>): Boolean =
        if (q.jianSpaceCard) store.answerSpace(q, answers["space"]?.first?.singleOrNull()) else store.answerQuestion(q.requestKey, answers)
    fun skipQuestion(q: PendingQuestion): Boolean = answer(q, q.questions.associate { it.id to (emptyList<String>() to null) })
    fun answerPermission(requestKey: String, granted: Boolean) = store.answerPermission(requestKey, granted)
    fun answerTakeover(requestKey: String, answer: TakeoverAnswer) = store.answerTakeover(requestKey, answer)
    fun removeQueued(id: String) = store.removeQueued(sessionId.value, id)
    fun editQueued(id: String): String? = store.editQueued(sessionId.value, id)
    fun sendQueuedNow(id: String) = viewModelScope.launch { store.sendQueuedNow(sessionId.value, id) }
    fun setPreset(owner: String, p: PermissionPreset?) = viewModelScope.launch {
        if (owner == sessionId.value) store.setPreset(owner, p)
    }
    /** This conversation's model ([provider] "" = DeepSeek); the default (设置 → 模型服务) stays as it is. */
    fun setModel(provider: String, m: String) = viewModelScope.launch {
        if (retiredPhoneRoute(provider, m)) return@launch
        val id = sessionId.value
        val live = store.state(id).value
        val picked = SessionModel(provider, m)
        val st = settings.value
        if (sessionId.value != id || !SessionModels.available(picked, st)) return@launch
        val current = SessionModels.resolveConversation(live, st).selection
        if (current.provider != provider || current.model != m) store.setModel(id, picked)
        if (SessionModels.acceptsRecentChoice(live)) settingsRepo.rememberConversationModel(provider, m)
    }

    internal fun fastRoute(id: String) = store.fastRoutes[id]?.takeUnless { retiredPhoneRoute(it.first, it.second) }
    internal fun confirmModelSelection(id: String, provider: String, model: String, level: String?, effortChanged: Boolean, fast: Boolean? = null) = viewModelScope.launch {
        if (sessionId.value != id || retiredPhoneRoute(provider, model)) return@launch
        val st = settings.value
        val live = store.state(id).value
        if (sessionId.value != id) return@launch
        val saved = live.model
        val resolved = SessionModels.resolveConversation(live, st)
        val current = resolved.selection
        val sameModel = current.provider == provider && current.model == model
        val picked = SessionModel(provider, model)
        if (!SessionModels.available(picked, st)) return@launch
        if (fast != null) {
            if (fast) store.fastRoutes[id] = provider to model else store.fastRoutes.remove(id)
        }
        if (sameModel && !effortChanged) {
            if (SessionModels.acceptsRecentChoice(live)) settingsRepo.rememberConversationModel(provider, model)
            return@launch
        }
        val supportedLevel = effortChanged && level != null && provider != io.github.jackwener.dsh.core.extensions.BETA_PROVIDER &&
            if (picked.isDeepSeek) io.github.jackwener.dsh.core.data.Effort.entries.any { it.id == level }
            else SessionModels.resolve(picked, st).reasoning(st.reasoningCatalog)?.level(level) != null
        val followsFixedDefault = sameModel && resolved.followsDefault && !SessionModels.prefersLastModel(live, st)
        val next = when {
            supportedLevel -> picked.withReasoningOverride(level, followsDefault = followsFixedDefault)
            followsFixedDefault -> picked.withReasoningOverride(null, followsDefault = true)
            else -> picked
        }
        if (next != saved) store.setModel(id, next)
        if (SessionModels.acceptsRecentChoice(live)) settingsRepo.rememberConversationModel(provider, model)
    }

    /** The screen is in front again: its session counts as seen (unread dot, notification). */
    fun markSeen() = store.setViewing(this, id)

    /** The conversation's working directory (#76): chosen for its first message, else its own; null = home. */
    val workingDirectory: StateFlow<String?> = combine(currentId, conversationBySession, store.pendingWorkingDirectories, workspaceRepository.state) { id, frame, pending, index ->
        val binding = index.bindings[id]
        io.github.jackwener.dsh.core.session.pendingSessionDirectory(binding?.takeIf { it.pendingProjectRoot }?.rootPath, pending[id])
            ?: frame?.takeIf { it.first == id }?.second?.cwd ?: binding?.rootPath
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    fun setWorkingDirectory(path: String, onDone: (Boolean) -> Unit) = viewModelScope.launch { onDone(store.setWorkingDirectory(sessionId.value, path).isSuccess) }

    override fun onCleared() { store.setViewing(this, null) }
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    store: SessionStore,
    engine: EngineManager,
    settings: SettingsRepository,
    private val agentScreen: AgentScreen,
    remoteHosts: RemoteHostStore,
    remotes: RemoteEngines,
    internal val browsers: io.github.jackwener.dsh.core.browser.BrowserController,
    internal val downloads: io.github.jackwener.dsh.core.ecosystem.BackgroundDownloads,
    internal val multiAppDiagnostics: io.github.jackwener.dsh.core.ecosystem.MultiAppDiagnostics,
    internal val repositoryAccess: io.github.jackwener.dsh.core.feedback.RepositoryAccess,
    internal val taskDrawerHistory: TaskDrawerHistory,
    internal val updater: io.github.jackwener.dsh.core.update.AppUpdater,
) : ConversationController(store, engine, settings, remoteHosts, remotes) {
    init { downloads.restore() }

    /** The workspace the drawer lists and new conversations run in (#51): null = this phone, else a remote host id. */
    val workspace: StateFlow<String?> = remoteHosts.workspace.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val hosts: StateFlow<List<RemoteHost>> = remoteHosts.hosts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    internal val peers get() = store.peerLinks
    internal suspend fun processPhoneCall(id: String, link: io.github.jackwener.dsh.core.remote.PeerLinks.Link,
        call: io.github.jackwener.dsh.core.remote.PeerCall, confirm: suspend () -> Boolean) =
        store.handlePhoneCall(id,link,call,{
            currentId.value == id && live.value.sessionId == id && live.value.hostId == null && workspace.value == null &&
                io.github.jackwener.dsh.core.platform.AppVisibility.isForeground
        },confirm)
    internal val lanFiles get() = store.lanFiles
    internal suspend fun canTransfer(id: String) = currentId.value == id && live.value.sessionId == id &&
        live.value.hostId == null && store.allowsDeviceMutation(id)
    val remoteStates: StateFlow<Map<String, RemoteState>> = remotes.states

    internal suspend fun desktopSession(host: RemoteHost) = remoteHosts.desktopSession(host)

    internal fun selectDesktop(host: RemoteHost, id: String?) {
        viewModelScope.launch { remoteHosts.selectDesktop(host, id) }
    }

    internal fun desktopChat(hostId: String, connection: RemoteState.Connected) =
        io.github.jackwener.dsh.core.remote.DesktopChat(remotes.engine(hostId), connection)

    private val activeTemporary = MutableStateFlow<TemporaryChat?>(null)
    internal val temporary: StateFlow<TemporaryChat?> = activeTemporary
    private var temporaryRequest: kotlinx.coroutines.Job? = null

    private fun leaveTemporary() {
        temporaryRequest?.cancel()
        temporaryRequest = null
        activeTemporary.value = null
    }

    internal fun stopTemporary() { temporaryRequest?.cancel() }

    internal fun sendTemporary(chat: TemporaryChat) {
        if (activeTemporary.value !== chat || chat.busy || chat.input.text.isBlank()) return
        val question = chat.input.text.trim()
        chat.input = androidx.compose.ui.text.input.TextFieldValue()
        chat.error = ""
        chat.busy = true
        chat.messages.add("user" to question)
        temporaryRequest = viewModelScope.launch {
            try {
                val reply = temporaryReply(java.util.UUID.randomUUID().toString(), chat.messages.toList(), chat.instruction)
                if (activeTemporary.value === chat) chat.messages.add("assistant" to reply)
            } catch (e: Exception) {
                chat.messages.removeAt(chat.messages.lastIndex)
                if (chat.input.text.isBlank()) chat.input = androidx.compose.ui.text.input.TextFieldValue(question)
                if (e is kotlinx.coroutines.CancellationException) throw e
                chat.error = e.localizedMessage.orEmpty()
            } finally { chat.busy = false }
        }
    }
    suspend fun gitDiff(target: String): JsonObject {
        val binding = ensureWorkspace(target)
        val peer = engine.control()
        peer.request("android/workspace/bind", buildJsonObject {
            put("sessionId", target); put("rootPath", workspaceRepository.pathForLinux(binding.rootPath))
        })
        return peer.request("android/workspace/git-diff", buildJsonObject { put("sessionId", target) }).jsonObject
    }
    fun openTemporary() {
        leaveTemporary()
        activeTemporary.value = TemporaryChat()
        closeDetails()
    }
    suspend fun temporaryReply(requestId: String, messages: List<Pair<String, String>>, instruction: String): String {
        val selected = SessionModels.default(settings.value)
        check(!retiredPhoneRoute(selected.provider, selected.model)) { "请先在模型服务中选择可用的模型" }
        val route = engine.sessionRoute(selected)
        val peer = engine.sdk(route)
        return try {
            peer.request("android/temporary/reply", buildJsonObject {
                put("id", requestId); put("provider", route.provider); put("model", route.model)
                if (route.effort.isNotEmpty()) put("reasoningEffort", route.effort)
                put("instruction", instruction)
                messages.getOrNull(messages.lastIndex - 1)?.takeIf { it.first == "assistant" }
                    ?.let { visualFeedback(it.second) }?.let { put("visualFeedback", it) }
                putJsonArray("messages") { messages.forEach { (role, text) -> addJsonObject { put("role", role); put("text", text) } } }
            }).jsonObject.getValue("text").jsonPrimitive.content
        } finally {
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    kotlinx.coroutines.withTimeoutOrNull(2000) { runCatching { peer.request("android/temporary/cancel", buildJsonObject { put("id", requestId) }) } }
                }
            }
        }
    }

    init {
        val initial = id
        val selected = workspaceRepository.state.value.selectedProjectId
        prepareWorkspace(initial) {
            val existing = store.observeSession(initial).first()
            if (existing != null || workspaceRepository.binding(initial) != null) {
                store.state(initial)
                return@prepareWorkspace
            }
            val host = remoteHosts.workspace.first()
            store.setHost(initial, host)
            if (host == null && selected != null) store.selectProject(initial, selected)
        }
    }

    override fun newSession() {
        leaveTemporary()
        super.newSession()
        val target = id
        prepareWorkspace(target) {
            val host = remoteHosts.workspace.first()
            store.setHost(target, host)
            // Only the project-specific action creates a bound chat. Never inherit the previous row's project.
            if (host == null && id == target) workspaceRepository.setSelectedProject(null)
        }
    }

    fun moveSessionToProject(sessionId: String, projectId: String?, done: (String?) -> Unit) {
        viewModelScope.launch {
            val error = try {
                awaitWorkspace(sessionId)
                if (store.moveSessionToProject(sessionId, projectId) && id == sessionId) {
                    requestedWorkspaceFile.value = null
                    workspaceDetails.value = null
                }
                null
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failure.message?.takeIf { it.isNotBlank() } ?: "移动对话失败，请重试"
            }
            done(error)
        }
    }

    fun selectProject(projectId: String?) {
        leaveTemporary()
        if (live.value.exists || live.value.running) super.newSession()
        val target = id
        prepareWorkspace(target) {
            workspaceRepository.setSelectedProject(projectId)
            store.setHost(target, null)
            store.selectProject(target, projectId)
        }
    }

    fun newSessionInProject(projectId: String) {
        leaveTemporary()
        super.newSession()
        val target = id
        prepareWorkspace(target) {
            store.setHost(target, null)
            store.selectProject(target, projectId)
            if (id == target) workspaceRepository.setSelectedProject(projectId)
        }
    }


    override fun open(id: String) {
        leaveTemporary()
        super.open(id)
        prepareWorkspace(id) {
            store.state(id)
            if (this.id == id) workspaceRepository.setSelectedProject(workspaceRepository.binding(id)?.projectId)
        }
    }


    /** Switches the workspace; the screen moves to a new conversation there. */
    fun setWorkspace(hostId: String?) = viewModelScope.launch {
        if (hostId != null && remoteHosts.get(hostId)?.workspaceHost != true) return@launch
        if (hostId != remoteHosts.workspace.first()) {
            remoteHosts.setWorkspace(hostId)
            newSession()
        }
        if (hostId != null) connectRemote(hostId)
    }

    /** The open conversation's agent display (live preview), or null. */
    val agentDisplay: StateFlow<Int?> = combine(currentId, agentScreen.displays) { id, m -> m[id] }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val screenRoute = combine(currentId, agentScreen.operations) { id, active -> active.values.routeFor(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ScreenRoute.Unknown)

    /** Preview frames are publishable only for the conversation's currently owned display. */
    suspend fun agentFrame(displayId: Int, maxWidth: Int): ImageBitmap? {
        val sessionId = currentId.value
        if (agentScreen.current(sessionId) != displayId) return null
        val jpeg = agentScreen.frame(displayId, maxWidth) ?: return null
        return withContext(Dispatchers.Default) {
            val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return@withContext null
            if (currentId.value != sessionId || agentScreen.current(sessionId) != displayId ||
                io.github.jackwener.dsh.core.capability.tools.ScreenTools.isBlank(bitmap)) {
                bitmap.recycle()
                null
            } else bitmap.asImageBitmap()
        }
    }

    fun previewControl(session: String, display: Int, enabled: Boolean) = agentScreen.previewControl(session, display, enabled)

    fun previewTouch(display: Int, from: android.graphics.PointF, to: android.graphics.PointF, ms: Int,
                     done: (Boolean) -> Unit) = viewModelScope.launch {
        done(runCatching { agentScreen.previewTouch(id, display, from, to, ms) }.getOrDefault(false))
    }

    /** 我来接管: the agent screen's app moves to the user's screen; the agent stops acting there until the user writes. */
    fun takeOverAgentScreen(onDone: (Boolean) -> Unit) = viewModelScope.launch { onDone(agentScreen.handToUser(id, byUser = true) != null) }

    /** The workspace's conversations (#51): this phone's, or one computer's. */
    val sessions: StateFlow<List<SessionEntity>> = combine(store.conversations, remoteHosts.workspace) { rows, ws ->
        rows.filter { it.hostId == ws }
    }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val rowStatus: StateFlow<Map<String, RowStatus>> = store.status
    // Settings manages this phone's history even while the drawer shows a remote workspace.
    internal val archivedConversations = store.conversations.map { rows -> rows.filter { it.hostId == null && it.archived } }
    val tasks = store.tasks.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    fun continueTask(id: String) = viewModelScope.launch { store.continueTask(id) }

    /** Text to drop into the composer (e.g. "新建" on the automation screen). */
    val prefill = MutableStateFlow<String?>(null)

    fun newSession(prefillText: String?) { newSession(); prefill.value = prefillText }

    fun rename(id: String, title: String) = viewModelScope.launch { store.renameByUser(id, title) }
    fun pin(id: String, pinned: Boolean) = viewModelScope.launch { store.setPinned(id, pinned) }
    internal fun manageHistory(selected: List<SessionEntity>, delete: Boolean) = viewModelScope.launch {
        for (row in selected) {
            val current = store.historyEntry(row.id) ?: continue
            if (current.hostId != null || !current.archived ||
                !current.canManageHistory(rowStatus.value[row.id] ?: RowStatus.Idle)) continue
            if (delete) store.delete(row.id) else store.setArchived(row.id, false)
            if (delete && row.id == this@HomeViewModel.id) newSession()
        }
    }

    fun archive(id: String, archived: Boolean) = viewModelScope.launch {
        store.setArchived(id, archived)
        if (archived && id == this@HomeViewModel.id) newSession()
    }
    internal fun batchSessions(ids: Set<String>, deleting: Boolean, project: String?, done: (Set<String>) -> Unit) {
        viewModelScope.launch {
            val failed = mutableSetOf<String>()
            for (target in ids) try {
                val row = checkNotNull(store.historyEntry(target))
                check(row.canManageHistory(rowStatus.value[target] ?: RowStatus.Idle))
                if (deleting) {
                    store.delete(target)
                    if (target == id) newSession()
                } else {
                    awaitWorkspace(target)
                    if (store.moveSessionToProject(target, project) && target == id) {
                        requestedWorkspaceFile.value = null
                        workspaceDetails.value = null
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failed += target }
            done(failed)
        }
    }

    fun delete(id: String) = viewModelScope.launch {
        store.delete(id)
        if (id == this@HomeViewModel.id) newSession()
    }
}

@HiltViewModel
class QuickViewModel @Inject constructor(
    store: SessionStore,
    engine: EngineManager,
    settings: SettingsRepository,
    @ApplicationContext val context: Context,
    remoteHosts: RemoteHostStore,
    remotes: RemoteEngines,
) : ConversationController(store, engine, settings, remoteHosts, remotes)

/** The computer a remote conversation runs on (#51): [host] null once its entry was deleted. */
data class RemoteView(val hostId: String, val host: RemoteHost?, val state: RemoteState) {
    /** The composer's model label: host · model. */
    val label: String get() = host?.let {
        val detail = if (it.displayKind == RemoteKind.Ssh) it.model else it.lastProject
        listOf(it.displayName, detail).filter(String::isNotBlank).joinToString(" · ")
    }.orEmpty()
}
