package io.github.jackwener.dsh.core.capability

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.platform.DisplayTiers
import io.github.jackwener.dsh.core.platform.DeviceShell
import io.github.jackwener.dsh.core.platform.IShellService
import io.github.jackwener.dsh.service.DshAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** One task as the shell service reports it (IShellService.tasks). */
data class TaskRow(val taskId: Int, val displayId: Int, val packageName: String, val topActivity: String, val standard: Boolean, val visible: Boolean?) {
    companion object {
        fun parse(raw: String?): List<TaskRow> = raw.orEmpty().lineSequence().mapNotNull { l ->
            val p = l.split('\t')
            if (p.size < 6) return@mapNotNull null
            TaskRow(p[0].toIntOrNull() ?: return@mapNotNull null, p[1].toIntOrNull() ?: return@mapNotNull null, p[2], p[3], p[4] == "1",
                when (p[5]) { "1" -> true; "0" -> false; else -> null })
        }.toList()

        /** [pkg] is what the user is looking at on the main screen (a visible task, or the top one when visibility is unknown). */
        fun inUseOnMain(rows: List<TaskRow>, pkg: String): Boolean =
            rows.filter { it.displayId == Display.DEFAULT_DISPLAY }.withIndex().any { (i, t) -> t.packageName == pkg && (t.visible ?: (i == 0)) }

        /**
         * The task an agent action opened on the user's screen: the main screen's top task changed
         * since [topBefore], is an ordinary app (not home/recents, not [excluded]) and did not come
         * from the agent display by a takeover ([handedOver]). Null when nothing spilled over.
         */
        fun spilled(rows: List<TaskRow>, topBefore: Int?, excluded: Set<String>, handedOver: Int?): TaskRow? {
            val top = rows.firstOrNull { it.displayId == Display.DEFAULT_DISPLAY } ?: return null
            if (top.taskId == topBefore || top.taskId == handedOver || !top.standard || top.packageName.isEmpty() || top.packageName in excluded) return null
            return top
        }

        /** "Open with…" / share pickers: left on the main screen for the user to choose. */
        fun isChooser(t: TaskRow) = t.packageName == "android" || "intentresolver" in t.packageName ||
            "Resolver" in t.topActivity || "Chooser" in t.topActivity
    }
}

/**
 * Where a screen/app call acts: the session's agent display, or the user's screen ([note] says why).
 * [off]: the agent display is off and could not be brought back; the call should fail with agent_display_off and this message.
 */
data class ScreenTarget(val displayId: Int, val agent: Boolean, val note: String? = null, val off: String? = null) {
    internal val route: ScreenRoute get() = when {
        off != null -> ScreenRoute.Unavailable
        agent -> ScreenRoute.Agent
        else -> ScreenRoute.Main
    }
}

/** The runtime's resolved destination, not a model's requested tool argument. */
enum class ScreenRoute { Unknown, Main, Agent, Unavailable }

data class ScreenOperation(val sessionId: String, val route: ScreenRoute, val mutates: Boolean)

/** During parallel calls, any real main-screen operation takes precedence over the background label. */
internal fun Collection<ScreenOperation>.routeFor(sessionId: String): ScreenRoute {
    val active = filter { it.sessionId.substringBefore('/') == sessionId.substringBefore('/') }
    return when {
        active.any { it.route == ScreenRoute.Main } -> ScreenRoute.Main
        active.any { it.route == ScreenRoute.Agent } -> ScreenRoute.Agent
        active.any { it.route == ScreenRoute.Unavailable } -> ScreenRoute.Unavailable
        else -> ScreenRoute.Unknown
    }
}


/**
 * The agent's own screen (docs/AGENT-SCREEN-V2.md §1): one virtual display per conversation,
 * created through the shell service on the first app_launch / app_open_link, released after 10 idle minutes
 * (and with the shell service, i.e. when DSH exits). Apps opened there are muted until they leave
 * it or the user opens them on the main screen. Without shell access, on Android 10 or with the setting
 * off, everything stays on the main screen.
 */
@Singleton
class AgentScreen @Inject constructor(
    @ApplicationContext private val context: Context,
    private val agentShell: DeviceShell,
    private val settings: SettingsRepository,
) {
    private class Slot(val service: IShellService, @Volatile var displayId: Int, @Volatile var flags: Int?) {
        /** In its own display (power) group (Android 13+ trusted display); null when the service did not say. */
        val ownGroup: Boolean? get() = flags?.let(DisplayTiers::ownGroup)
        @Volatile var lastUsed = SystemClock.elapsedRealtime()
        /** Waits that need the display kept (a takeover card): it is not released as idle meanwhile. */
        val holds = AtomicInteger()
        val muted: MutableSet<String> = ConcurrentHashMap.newKeySet()
        /** The task given to the user (hand_to_user / 我来接管), while it is on the main screen. */
        @Volatile var handedOver: TaskRow? = null
        /** The user took the app over from the preview; agent-screen actions stop until they speak. */
        @Volatile var userTookOver = false
    }

    private val operationSeq = AtomicLong()
    private val _operations = MutableStateFlow<Map<Long, ScreenOperation>>(emptyMap())
    val operations = _operations.asStateFlow()

    internal suspend fun <T> operating(sessionId: String, route: ScreenRoute, mutates: Boolean, action: suspend () -> T): T {
        val id = operationSeq.incrementAndGet()
        _operations.update { it + (id to ScreenOperation(sessionId, route, mutates)) }
        try { return action() } finally { _operations.update { it - id } }
    }

    private val slots = ConcurrentHashMap<String, Slot>()
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _displays = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** Conversation (root session id) → its agent display, for the live preview. */
    val displays: StateFlow<Map<String, Int>> = _displays.asStateFlow()
    private val _userTakeovers = MutableStateFlow<Set<String>>(emptySet())
    internal val userTakeovers = _userTakeovers.asStateFlow()
    /** Set while some app may be muted, so a DSH killed meanwhile gives the sound back on its next start. */
    private val prefs by lazy { context.getSharedPreferences("agent_screen", Context.MODE_PRIVATE) }

    init {
        scope.launch {
            while (true) {
                delay(TICK_MS)
                val now = SystemClock.elapsedRealtime()
                slots.forEach { (id, slot) ->
                    if (now - slot.lastUsed > IDLE_MS && slot.holds.get() == 0) {
                        mutex.withLock {
                            if (slots[id] === slot && now - slot.lastUsed > IDLE_MS && slot.holds.get() == 0) releaseLocked(id)
                        }
                    }
                }
                unmuteOnMain()
            }
        }
    }

    /** Why the latest attempt to create an agent screen failed ("SecurityException: …"); null once one was created. For Doctor and diagnostics. */
    @Volatile var lastCreateError: String? = null
        private set

    /**
     * Set when this device only allows the degraded, untrusted agent screen (#60: no ADD_TRUSTED_DISPLAY for shell),
     * e.g. "untrusted display: no ADD_TRUSTED_DISPLAY, SDK 31". Remembered for this build, so Doctor and diagnostics
     * know before the first screen of a new process.
     */
    val degradedReason: String?
        get() = degradedFromPrefs(prefs.getString(DEGRADED, null), Build.FINGERPRINT.orEmpty())

    private fun key(sessionId: String) = sessionId.substringBefore('/')
    private fun alive(displayId: Int) = context.getSystemService(DisplayManager::class.java).getDisplay(displayId) != null

    /** Why this call cannot use an agent screen (model-facing), or null when it can. */
    suspend fun unavailableReason(): String? = when {
        Build.VERSION.SDK_INT < 30 -> "the agent screen needs Android 11 or newer"
        !settings.current().agentScreen -> "the user turned off \"operate apps on the agent screen\" in SugarDot settings"
        !agentShell.available() -> agentShell.reason()
        else -> null
    }

    private fun Slot.valid() = agentShell.owns(service) && service.asBinder().isBinderAlive && alive(displayId)

    /** The session's live agent display, or null (a display lost with a shell service restart is dropped here). */
    fun current(sessionId: String): Int? {
        val k = key(sessionId)
        val s = slots[k] ?: return null
        if (s.valid()) return s.displayId
        if (slots.remove(k, s)) {
            publish()
            scope.launch { dispose(s) }
        }
        return null
    }

    /**
     * Resolves a tool's `screen` argument. [create]: app_launch / app_open_link may open the agent
     * screen; reads and gestures only use one that exists.
     */
    suspend fun target(sessionId: String, screen: String?, create: Boolean = false): ScreenTarget {
        if (screen == "main") return ScreenTarget(Display.DEFAULT_DISPLAY, false)
        // Turning the setting off also ends the agent screens that are open.
        if (current(sessionId) != null && !settings.current().agentScreen) release(sessionId)
        current(sessionId)?.let { touch(sessionId); return awake(sessionId, it) }
        if (!create) return unavailableTarget(
            "No background screen is open. Open an app with app_launch / app_open_link on screen: agent first.")
        val why = unavailableReason()
            ?: return ensure(sessionId)?.let { ScreenTarget(it, true) }
                ?: unavailableTarget(failureNote(lastCreateError))
        return unavailableTarget("Background screen unavailable: $why. The user's screen was not accessed.")
    }

    private fun unavailableTarget(reason: String) = ScreenTarget(Display.INVALID_DISPLAY, true, off = reason)

    private suspend fun ensure(sessionId: String): Int? = mutex.withLock {
        current(sessionId)?.let { return it }
        val slot = create() ?: return null
        slots[key(sessionId)] = slot
        publish()
        slot.displayId
    }

    /** A new agent display the size of the main screen (caller holds [mutex]), or null with [lastCreateError] set. */
    private suspend fun create(owner: IShellService? = null): Slot? {
        val m = DisplayMetrics().also {
            @Suppress("DEPRECATION") context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it)
        }
        var reason: String? = null
        val created = runCatching {
            withContext(Dispatchers.IO) {
                val svc = owner ?: agentShell.service()
                val id = svc.createDisplay(m.widthPixels, m.heightPixels, m.densityDpi)
                if (id < 0) {
                    reason = runCatching { svc.lastDisplayError() }.getOrNull()
                    null
                } else Slot(svc, id, flagsOf(svc, id))
            }
        }
        val slot = created.getOrNull()
        lastCreateError = if (slot == null) createFailure(reason, created.exceptionOrNull()) else null
        if (slot == null) Log.w(TAG, "agent screen not created: $lastCreateError")
        return slot
    }

    /** The flags [displayId] was created with (null: unknown, an older service), noting a degraded screen for diagnostics. */
    private fun flagsOf(service: IShellService, displayId: Int): Int? {
        val flags = runCatching { service.displayFlags(displayId) }.getOrNull()?.takeIf { it > 0 } ?: return null
        val degraded = DisplayTiers.degradedReason(flags, Build.VERSION.SDK_INT)
        if (degraded != null) Log.w(TAG, "agent display $displayId is degraded: $degraded")
        val stored = degraded?.let { Build.FINGERPRINT.orEmpty().replace('\t', ' ') + "\t" + it }
        if (prefs.getString(DEGRADED, null) != stored) prefs.edit().apply { if (stored == null) remove(DEGRADED) else putString(DEGRADED, stored) }.apply()
        return flags
    }

    private fun state(displayId: Int): Int =
        context.getSystemService(DisplayManager::class.java).getDisplay(displayId)?.state ?: Display.STATE_UNKNOWN

    /**
     * The session's agent display, checked to be on before a call uses it. Android can turn it off after a
     * long idle stretch (#56: black frames, no app); it is then woken, else recreated with its apps moved over.
     */
    private suspend fun awake(sessionId: String, displayId: Int): ScreenTarget {
        if (!displayOff(state(displayId))) return ScreenTarget(displayId, true)
        return mutex.withLock {
            val s = slots[key(sessionId)] ?: return@withLock ScreenTarget(displayId, true, off = offMessage(null))
            // Another call may have brought it back meanwhile.
            if (!displayOff(state(s.displayId))) return@withLock ScreenTarget(s.displayId, true)
            Log.w(TAG, "agent display ${s.displayId} is off (state ${state(s.displayId)})")
            if (runCatching { withContext(Dispatchers.IO) { s.service.wakeDisplay(s.displayId) } }.getOrDefault(false)) {
                repeat(10) {
                    if (!displayOff(state(s.displayId))) return@withLock ScreenTarget(s.displayId, true)
                    delay(100)
                }
            }
            if (!shouldRecreate(Build.VERSION.SDK_INT, state(Display.DEFAULT_DISPLAY), s.ownGroup)) return@withLock ScreenTarget(s.displayId, true, off = offMessage(null, mainOff = true))
            recreate(s)
        }
    }

    /** Replaces [s]'s display with a new one; its tasks are moved over (keeping their state) or, failing that, relaunched. */
    private suspend fun recreate(s: Slot): ScreenTarget {
        val old = s.displayId
        val carried = carryOver(tasks(s), old)
        val replacement = create(s.service) ?: return ScreenTarget(old, true, off = offMessage(lastCreateError))
        val id = replacement.displayId
        s.displayId = id
        s.flags = replacement.flags
        publish()
        val stuck = carried.filterNot { move(s, it.taskId, id) }
        // Content left on the old display goes with it (DESTROY_CONTENT_ON_REMOVAL); relaunched below.
        runCatching { withContext(Dispatchers.IO) { s.service.releaseDisplay(old) } }.onFailure { Log.w(TAG, "release failed", it) }
        stuck.map { it.packageName }.distinct().forEach { pkg ->
            val c = runCatching { context.packageManager.getLaunchIntentForPackage(pkg)?.component }.getOrNull() ?: return@forEach
            withContext(Dispatchers.IO) { s.service.exec("am start --display $id -n ${c.flattenToShortString()}", 10_000) }
        }
        Log.i(TAG, "agent display $old was off; recreated as $id with ${carried.size} task(s)")
        return ScreenTarget(id, true, recoveredNote(carried.map { label(it.packageName) }.distinct()))
    }

    fun touch(sessionId: String) { slots[key(sessionId)]?.lastUsed = SystemClock.elapsedRealtime() }

    /** Runs [block] (a wait for the user) with the session's agent screen kept from idle release. */
    suspend fun <T> holding(sessionId: String, block: suspend () -> T): T {
        val s = slots[key(sessionId)] ?: return block()
        s.holds.incrementAndGet()
        try {
            return block()
        } finally {
            s.holds.decrementAndGet()
            s.lastUsed = SystemClock.elapsedRealtime()
        }
    }

    suspend fun release(sessionId: String) {
        mutex.withLock { releaseLocked(key(sessionId)) }
    }

    /** Detach when the turn finishes, but do not close a display used by a newly started turn. */
    fun releaseAfterTurn(sessionId: String, stillIdle: () -> Boolean) {
        val k = key(sessionId)
        val expected = slots[k] ?: return
        scope.launch {
            mutex.withLock {
                if (slots[k] === expected && stillIdle()) releaseLocked(k)
            }
        }
    }

    private suspend fun releaseLocked(key: String) {
        val s = slots.remove(key) ?: return
        publish()
        dispose(s)
    }

    private suspend fun dispose(s: Slot) {
        s.muted.toList().forEach { unmute(s, it) }
        runCatching { withContext(Dispatchers.IO) { s.service.releaseDisplay(s.displayId) } }.onFailure { Log.w(TAG, "release failed", it) }
    }

    private fun publish() {
        _displays.update { slots.mapValues { it.value.displayId } }
        publishUserTakeovers()
    }

    private fun publishUserTakeovers() = _userTakeovers.update {
        slots.filterValues { it.userTookOver }.keys
    }

    // ---- sound ---------------------------------------------------------------------------------

    /**
     * Mutes [pkg] while it is on the session's agent screen (no-op when already muted). PLAY_AUDIO is
     * per app, so an app the user has open on the main screen is left alone.
     */
    suspend fun mute(sessionId: String, pkg: String?) {
        val s = slots[key(sessionId)]?.takeIf { it.valid() } ?: return
        if (pkg.isNullOrEmpty() || pkg == context.packageName || pkg in s.muted || TaskRow.inUseOnMain(tasks(s), pkg)) return
        prefs.edit().putBoolean(MUTE_PENDING, true).apply()
        if (runCatching { withContext(Dispatchers.IO) { s.service.setAudioMuted(pkg, true) } }.getOrDefault(false)) s.muted += pkg
    }

    /** The sound comes back once no conversation's agent screen holds [pkg] muted. */
    private suspend fun unmute(s: Slot, pkg: String) {
        if (!s.muted.remove(pkg) || slots.values.any { pkg in it.muted }) return
        val ok = runCatching { withContext(Dispatchers.IO) { s.service.setAudioMuted(pkg, false) } }.getOrDefault(false)
        if (ok && slots.values.all { it.muted.isEmpty() }) prefs.edit().remove(MUTE_PENDING).apply()
    }

    /** Muted apps the user opened on the main screen get their sound back. */
    private suspend fun unmuteOnMain() {
        if (slots.values.all { it.muted.isEmpty() }) return
        slots.values.filter { it.muted.isNotEmpty() }.groupBy { it.service }.values.forEach { group ->
            val rows = tasks(group.first())
            group.forEach { s -> s.muted.filter { TaskRow.inUseOnMain(rows, it) }.forEach { unmute(s, it) } }
        }
    }

    /** A previous DSH process ended with apps muted (killed before it could restore them): restore them now. */
    suspend fun restoreLeftoverMutes() {
        if (!prefs.getBoolean(MUTE_PENDING, false) || slots.isNotEmpty() || !agentShell.available()) return
        runCatching { withContext(Dispatchers.IO) { agentShell.service().restoreAudio() } }
            .onSuccess { prefs.edit().remove(MUTE_PENDING).apply() }.onFailure { Log.w(TAG, "restoring muted apps failed", it) }
    }

    // ---- tasks ---------------------------------------------------------------------------------

    suspend fun tasks(): List<TaskRow> = tasks(null)

    private suspend fun tasks(slot: Slot?): List<TaskRow> = runCatching { withContext(Dispatchers.IO) { TaskRow.parse((slot?.service ?: agentShell.service()).tasks()) } }.getOrDefault(emptyList())

    suspend fun inUseOnMain(pkg: String): Boolean = TaskRow.inUseOnMain(tasks(), pkg)

    internal suspend fun launchWouldTakeApp(pkg: String): Boolean {
        val focused = if (android.os.Build.VERSION.SDK_INT >= 30) DshAccessibilityService.instance?.focusedMainApp() else null
        if (pkg == context.packageName && focused != null && focused != pkg) {
            return androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState
                .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
        }
        return focused == pkg || inUseOnMain(pkg)
    }

    private suspend fun move(s: Slot, taskId: Int, displayId: Int) = runCatching { withContext(Dispatchers.IO) { s.service.moveTask(taskId, displayId) } }.getOrDefault(false)

    /** Moves the agent screen's top task (login and payment pages often open their own task) to the user's screen, with sound. */
    suspend fun handToUser(sessionId: String, byUser: Boolean = false): TaskRow? {
        val s = slots[key(sessionId)]?.takeIf { it.valid() } ?: return null
        val top = tasks(s).firstOrNull { it.displayId == s.displayId } ?: return null
        // Set first, so the pull-back watcher does not take the arriving task for a spill.
        s.handedOver = top
        if (!move(s, top.taskId, Display.DEFAULT_DISPLAY)) { s.handedOver = null; return null }
        if (byUser) {
            s.userTookOver = true
            publishUserTakeovers()
        }
        unmute(s, top.packageName)
        return top
    }

    /** Puts the handed-over task back on the agent screen (muted again). False when it is gone or could not move. */
    suspend fun takeBack(sessionId: String): Boolean {
        val s = slots[key(sessionId)]?.takeIf { it.valid() } ?: return false
        val t = s.handedOver ?: return false
        s.handedOver = null
        s.lastUsed = SystemClock.elapsedRealtime()
        if (tasks(s).none { it.taskId == t.taskId } || !move(s, t.taskId, s.displayId)) return false
        mute(sessionId, t.packageName)
        return true
    }

    /** The task stays with the user (我自己做完了): forget it without moving. */
    fun leaveWithUser(sessionId: String) { slots[key(sessionId)]?.handedOver = null }

    fun userTookOver(sessionId: String) = slots[key(sessionId)]?.userTookOver == true

    internal fun previewControl(session: String, display: Int, enabled: Boolean): Boolean {
        val slot = slots[key(session)] ?: return false
        if (slot.displayId != display || slot.handedOver != null || display <= 0) return false
        slot.userTookOver = enabled
        publishUserTakeovers()
        return true
    }

    internal suspend fun previewTouch(session: String, display: Int, from: android.graphics.PointF,
                                      to: android.graphics.PointF, duration: Int): Boolean {
        val target = context.getSystemService(DisplayManager::class.java).getDisplay(display) ?: return false
        val size = android.graphics.Point().also { target.getRealSize(it) }
        fun x(point: android.graphics.PointF) = (point.x * size.x).toInt().coerceIn(0, size.x - 1)
        fun y(point: android.graphics.PointF) = (point.y * size.y).toInt().coerceIn(0, size.y - 1)
        return gesture(session, display, x(from), y(from), x(to), y(to), duration, manual = true)
    }

    /** Dispatch only through the service owning this conversation's display. Never retry an uncertain tap. */
    internal suspend fun gesture(sessionId: String, displayId: Int, x: Int, y: Int,
                                 endX: Int = x, endY: Int = y, duration: Int = 0, manual: Boolean = false): Boolean {
        val slot = slots[key(sessionId)] ?: return false
        val command = gestureCommand(displayId, x, y, endX, endY, duration) ?: return false
        return withContext(Dispatchers.IO) {
            if (slots[key(sessionId)] !== slot || !slot.valid() || slot.displayId != displayId ||
                slot.userTookOver != manual || slot.handedOver != null || displayOff(state(displayId))) return@withContext false
            touch(sessionId)
            slot.service.exec(command, 3000L + duration).substringBefore('\n') == "0"
        }
    }

    internal suspend fun editorKeys(sessionId: String, d: Int, pkg: String, text: String): Boolean {
        val slot = slots[key(sessionId)] ?: return false
        return withContext(Dispatchers.IO) {
            if (current(sessionId) != d || slot.userTookOver || !slot.valid() || slot.displayId != d) return@withContext false
            runCatching { slot.service.editorKeys(d, pkg, text) }.getOrDefault(false)
        }
    }

    internal suspend fun <T> withEditorFocus(sessionId: String, d: Int, block: suspend () -> T?): T? {
        if (!canSwitchKeyboard(sessionId, d) || showsProtected(d)) return null
        val service = slots[key(sessionId)]?.service ?: return null
        return withContext(Dispatchers.IO) {
            if (!runCatching { service.editorFocus(d, true) }.getOrDefault(false)) return@withContext null
            try {
                if (current(sessionId) == d && !userTookOver(sessionId)) block() else null
            } finally {
                runCatching { service.editorFocus(d, false) }
            }
        }
    }

    internal suspend fun canSwitchKeyboard(sessionId: String, displayId: Int): Boolean {
        val slot = slots[key(sessionId)] ?: return false
        if (slot.userTookOver || !slot.valid() || slot.displayId != displayId || slot.flags?.let(DisplayTiers::ownFocus) != true) return false
        // Older shell services and ROMs may not support policy readback.
        val local = withContext(Dispatchers.IO) { runCatching { slot.service.hasLocalIme(displayId) }.getOrDefault(false) }
        return local && !slot.userTookOver && slots[key(sessionId)] === slot && slot.displayId == displayId
    }

    /** The user spoke again: agent-screen actions may resume, and an app they took over stays theirs. */
    fun clearUserTakeover(sessionId: String) {
        val s = slots[key(sessionId)] ?: return
        if (s.userTookOver) s.handedOver = null
        s.userTookOver = false
        publishUserTakeovers()
    }

    /** Main-screen state before an agent-screen action, for [pullBack]. */
    class Watch internal constructor(internal val topBefore: Int?, internal val since: Long)

    suspend fun watch(sessionId: String): Watch? {
        val s = slots[key(sessionId)]?.takeIf { it.valid() } ?: return null
        return Watch(tasks(s).firstOrNull { it.displayId == Display.DEFAULT_DISPLAY }?.taskId, SystemClock.elapsedRealtime())
    }

    /**
     * An app the action opened on the user's screen (a payment app opened from a button) is moved back
     * to the agent screen; only moved, never reopened, so the app that opened it stays its caller.
     * A system chooser stays with the user. Checked now and, in the background, until 3 s after the action.
     * Returns a model-facing note, or null.
     */
    suspend fun pullBack(sessionId: String, w: Watch?): String? {
        w ?: return null
        check(sessionId, w)?.let { return it }
        scope.launch {
            while (SystemClock.elapsedRealtime() - w.since < SPILL_WINDOW_MS) {
                delay(500)
                if (check(sessionId, w) != null) break
            }
        }
        return null
    }

    private suspend fun check(sessionId: String, w: Watch): String? {
        val s = slots[key(sessionId)]?.takeIf { it.valid() } ?: return null
        // The user clicked something on their own screen meanwhile: what opened there is theirs.
        if (DshAccessibilityService.lastMainClickAt > w.since) return null
        val t = TaskRow.spilled(tasks(s), w.topBefore, setOf(context.packageName, SYSTEM_UI), s.handedOver?.taskId) ?: return null
        val label = label(t.packageName)
        if (TaskRow.isChooser(t)) return "A system chooser (\"open with…\") appeared on the user's screen; ask the user to pick an app there."
        if (!move(s, t.taskId, s.displayId)) return null
        mute(sessionId, t.packageName)
        return "$label (${t.packageName}) opened on the user's screen after this action and was moved back to the agent screen."
    }

    fun label(pkg: String): String = runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    // ---- frames --------------------------------------------------------------------------------

    /** Latest frame as JPEG ([maxWidth] 0 = full size), or null. */
    suspend fun frame(displayId: Int, maxWidth: Int = 0): ByteArray? {
        val s = slots.values.firstOrNull { it.displayId == displayId && it.valid() } ?: return null
        if (displayOff(state(displayId))) return null
        return try {
            withContext(Dispatchers.IO) { s.service.captureDisplay(displayId, maxWidth) }
                ?.takeIf { s.displayId == displayId && s.valid() && !displayOff(state(displayId)) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /** An app window is present but samples stay uniformly black. This may be a protected page; do not act blind. */
    suspend fun showsProtected(displayId: Int): Boolean {
        if (runCatching { DshAccessibilityService.instance?.snapshot(displayId)?.packageName }.getOrNull() == null) return false
        val s = slots.values.firstOrNull { it.displayId == displayId && it.valid() } ?: return false
        suspend fun blank() = runCatching { withContext(Dispatchers.IO) { s.service.frameBlank(displayId) } }.getOrDefault(-1) == 1
        if (!blank()) return false
        delay(300)
        return blank()
    }

    internal companion object {
        const val TAG = "AgentScreen"
        const val IDLE_MS = 10 * 60_000L
        const val TICK_MS = 5_000L
        const val MUTE_PENDING = "mute_pending"
        const val DEGRADED = "degraded"
        const val SPILL_WINDOW_MS = 3_000L
        const val SYSTEM_UI = "com.android.systemui"

        /** The reason for the app (Doctor, diagnostics, logs): the service's own, else the call's exception. */
        internal fun gestureCommand(display: Int, x: Int, y: Int, endX: Int, endY: Int, ms: Int): String? {
            if (display <= 0 || minOf(x, y, endX, endY) < 0 || ms !in 0..5000) return null
            return if (ms == 0) "input -d $display tap $x $y" else "input -d $display swipe $x $y $endX $endY $ms"
        }

        fun createFailure(serviceReason: String?, callError: Throwable?): String = when {
            !serviceReason.isNullOrBlank() -> serviceReason
            callError != null -> io.github.jackwener.dsh.core.platform.ShellIdentity.describe(callError)
            else -> "the shell service returned no display and no reason"
        }

        /** Display.getState values in which the agent display shows nothing (a virtual display does not doze, so dozing counts as off). */
        fun displayOff(state: Int) = state == Display.STATE_OFF || state == Display.STATE_DOZE || state == Display.STATE_DOZE_SUSPEND

        /**
         * Whether a new display would be on. A trusted one gets its own display (power) group from Android 13, which
         * starts awake; before that, or untrusted (#60, no OWN_DISPLAY_GROUP), it shares the main screen's, so while the
         * user's screen is off a new one would be off as well. [ownGroup]: what the current display had (null: unknown,
         * then assumed from [sdk]); the new one gets the same kind.
         */
        fun shouldRecreate(sdk: Int, mainState: Int, ownGroup: Boolean? = null) = (ownGroup ?: (sdk >= 33)) || !displayOff(mainState)

        /** [stored] ("fingerprint\treason", see flagsOf) when it was recorded on this build [fingerprint]. */
        fun degradedFromPrefs(stored: String?, fingerprint: String): String? {
            val p = stored?.split('\t', limit = 2)?.takeIf { it.size == 2 } ?: return null
            return p[1].takeIf { p[0] == fingerprint.replace('\t', ' ') && it.isNotBlank() }
        }

        /** The apps to carry over from [displayId], oldest first so the most recent ends on top. */
        fun carryOver(rows: List<TaskRow>, displayId: Int): List<TaskRow> =
            rows.filter { it.displayId == displayId && it.standard && it.packageName.isNotEmpty() }.reversed()

        /** Model-facing note after the display was recreated. */
        fun recoveredNote(labels: List<String>): String = "The agent screen had been turned off by Android after a long idle period and was recreated" +
            (if (labels.isEmpty()) "; nothing was open on it, so open the app again with app_launch." else " with ${labels.joinToString(", ")} back on it; it may have reloaded, so check its state.")

        /** The agent_display_off error for the model: what happened and what it can do without ending the task. */
        fun offMessage(reason: String?, mainOff: Boolean = false): String = "The agent screen is turned off" +
            (if (mainOff) " because the phone's screen is off (on this device it follows the main screen)"
            else " (Android switched it off after a long idle period) and could not be recreated" + (reason?.let { ": $it" } ?: "")) +
            ". Nothing was done on it. Try the call again in a moment; if it keeps failing, tell the user (restarting SugarDot brings the agent screen back) " +
            "or get the user's agreement before using screen: \"main\"."

        /** Model-facing error; no operation was made on the user's display. */
        fun failureNote(reason: String?): String = "The background screen could not be created on this device" +
            (reason?.let { " (后台屏创建失败：$it)" } ?: "") + ". The user's screen was not accessed."
    }
}
