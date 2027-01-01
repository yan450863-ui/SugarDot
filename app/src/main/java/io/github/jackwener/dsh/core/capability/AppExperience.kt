package io.github.jackwener.dsh.core.capability

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.service.TeachingSteps
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Learning for the App 经验库 without asking the model: tap routes from a turn's own successful
 * steps ([RouteTracker]), and the notes the engine's post-turn reflection sends back. Only turns that
 * ended normally with verified navigation teach a route.
 */
@Singleton
class AppExperience internal constructor(
    private val notes: AppNotes,
    private val reflectOn: suspend () -> Boolean,
    private val labelOf: (String) -> String,
) {
    @Inject constructor(@ApplicationContext context: Context, notes: AppNotes, settings: SettingsRepository) : this(notes,
        { settings.current().reflectExperience },
        { pkg -> runCatching { context.packageManager.let { pm -> pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } }.getOrDefault(pkg) })

    val tracker = RouteTracker()
    internal suspend fun canCalibrate(sessionId: String) = reflectOn() && tracker.revision(sessionId) != null
    internal suspend fun learnEditor(call: CallContext, pkg: String, spot: AppNotes.EditorSpot, turn: Any?) {
        if (!call.viaEngine || call.unattended || '/' in call.sessionId || turn == null || !reflectOn()) return
        val revision = tracker.revision(call.sessionId) ?: return
        if (turn === tracker.token(call.sessionId)) notes.learnEditor(pkg, spot, revision)
    }

    internal fun editors(pkg: String, layout: String) = notes.editors(pkg, layout)

    internal fun hasEditor(pkg: String) = notes.all.value.any { it.pkg == pkg && it.editor != null && it.enabled && it.approved }

    internal fun savedEditor(pkg: String, layout: String, ime: String?, matches: (AppNotes.EditorSpot) -> Boolean): AppNotes.Note? {
        val candidates = editors(pkg, layout).filter { it.editor?.let(matches) == true }
        val first = candidates.firstOrNull()?.editor ?: return null
        if (!candidates.all { first.sameField(it.editor!!) }) return null
        return candidates.firstOrNull { it.editor?.ime == ime } ?: candidates.maxByOrNull { it.lastConfirmedAt }
    }

    private val reflections = LinkedHashMap<String, RouteTracker.End>()

    fun newTurn(sessionId: String, prompt: String) {
        synchronized(reflections) { reflections.remove(sessionId.substringBefore('/')) }
        tracker.newTurn(sessionId, prompt, notes.userRevision)
    }

    suspend fun observe(sessionId: String, tool: String, args: JsonObject, result: ToolResult,
                        turn: Any? = tracker.token(sessionId)) {
        if (turn == null) return
        if (tool in setOf("app_note", "app_guide", "screen_find")) return // Managing a record is not a screen action or a source for reflection.
        if (!tool.startsWith("app_") && !tool.startsWith("screen_") && tool != "browser_type" && tool != "hand_to_user") return
        if (!reflectOn()) {
            tracker.suppressLearning(sessionId, turn)
            return
        }
        tracker.observe(sessionId, tool, args, result.ok, result.outcome, result.navigation,
            result.errorCode == "route_stopped", turn)
    }

    internal suspend fun suggest(sessionId: String, pkg: String, text: String, kind: AppNotes.Kind,
                                 goal: String = "", method: JsonArray? = null): AppNotes.Outcome {
        if (!reflectOn()) return AppNotes.Outcome.Rejected("已关闭学习新经验。")
        val revision = tracker.revision(sessionId) ?: return AppNotes.Outcome.Rejected("本次任务已结束。")
        return notes.add(pkg, text, kind, revision, goal, method)
    }

    internal fun managementList(sessionId: String, pkg: String): String? {
        if (tracker.revision(sessionId) != notes.userRevision || !notes.isInstalled(pkg)) return null
        return notes.managementList(pkg)
    }

    internal suspend fun editOne(sessionId: String, pkg: String, id: String, action: String, text: String?, method: JsonArray? = null): AppNotes.Outcome {
        val revision = tracker.revision(sessionId) ?: return AppNotes.Outcome.Rejected("本次任务已结束。")
        if (!notes.isInstalled(pkg)) return AppNotes.Outcome.Rejected("应用未安装。")
        // Route changes must match an observed path even when the caller uses "update".
        if (action == "correct" || (action == "update" && notes.get(id)?.kind == AppNotes.Kind.route)) {
            val old = notes.get(id)
            val commands = ExperienceMethod.isToolMethod(old?.method) && ExperienceMethod.isToolMethod(method)
            if (!reflectOn() || (!commands && !tracker.verifiedIn(sessionId, pkg)))
                return AppNotes.Outcome.Rejected("请开启学习，并在当前应用核对更正后的入口。")
            if (old?.kind == AppNotes.Kind.route && (text == null ||
                    AppNotes.routeLabels(text) != tracker.route(sessionId)?.second))
                return AppNotes.Outcome.Rejected("更正的路线需要与本次实际核对的入口一致。")
        }
        val result = notes.editOne(pkg, id, action, text, revision, method)
        if (result is AppNotes.Outcome.Saved) tracker.edited(sessionId, revision)
        return result
    }

    /** `experience/turn {sessionId, ok}`: records the route and tells the engine whether to reflect on the turn. */
    suspend fun turnEnded(params: JsonObject): JsonObject {
        val sessionId = params.str("sessionId").orEmpty().substringBefore('/')
        val end = tracker.finish(sessionId, params.bool("ok") == true)
        val pkg = end.pkg
        val learn = end.success && pkg != null && reflectOn() && notes.userRevision == end.revision && notes.isInstalled(pkg)
        // Complete routes and duplicates need no second model call. Only a verified path that required
        // scrolling can benefit from a supplementary UI hint. Never export raw screen labels.
        if (learn) end.route?.let { (app, steps) -> notes.learnRoute(app, steps, end.revision) }
        // A verified swipe already carries direction and relative distance. No model call or raw pixels.
        if (learn && end.method != null && end.trace == null && end.target != null) {
            notes.add(pkg, end.target, AppNotes.Kind.entry, end.revision, end.target, end.method)
        }
        val reflect = learn && end.trace != null
        if (reflect) {
            synchronized(reflections) {
                reflections[sessionId] = end
                if (reflections.size > 64) reflections.remove(reflections.keys.first())
            }
        }
        return buildJsonObject {
            put("reflect", reflect)
            if (reflect) {
                put("package", pkg); put("label", labelOf(pkg)); put("trace", end.trace)
                put("reflectionId", end.reflectionId)
            }
        }
    }

    /** `experience/notes {sessionId, package, notes: [{text, kind}]}`: the reflection's findings (filtered like app_note). */
    suspend fun reflected(params: JsonObject): Int {
        val sessionId = params.str("sessionId") ?: return 0
        val pkg = params.str("package") ?: return 0
        val end = synchronized(reflections) {
            if (reflections[sessionId]?.reflectionId != params.str("reflectionId")) return 0
            reflections.remove(sessionId)
        } ?: return 0
        if (pkg != end.pkg || !reflectOn() || notes.userRevision != end.revision) return 0
        return (params["notes"] as? JsonArray).orEmpty().take(MAX_REFLECTED).count { e ->
            val o = e as? JsonObject ?: return@count false
            val text = o.str("text") ?: return@count false
            val kind = AppNotes.TOOL_KINDS.firstOrNull { it.name == o.str("kind") } ?: AppNotes.Kind.fact
            notes.add(pkg, text, kind, end.revision, end.target.orEmpty(), end.method) is AppNotes.Outcome.Saved
        }
    }

    companion object { const val MAX_REFLECTED = 1 }
}

class RouteTracker {
    class End(val pkg: String?, val success: Boolean, val route: Pair<String, List<String>>?, val revision: Long,
              val trace: String? = null, val method: JsonArray? = null, val target: String? = null) {
        val reflectionId by lazy { java.util.UUID.randomUUID().toString() }
    }

    private class Turn(val revision: Long) {
        var editRevision = revision
        var pkg: String? = null
        var window: Pair<Int, Int>? = null
        var steps: MutableList<String>? = null
        var arrived = false
        var failed = false
        var scrolled = false
        val actions = mutableListOf<JsonObject>()
        fun back() {
            // A reverse traversal does not necessarily undo a scroll or swipe.
            if (scrolled) stop() else {
                steps?.removeLastOrNull()
                actions.removeLastOrNull()
            }
        }

        fun stop() { failed = true; steps = null; arrived = false }
        fun start(app: String?) {
            pkg = app; window = null; steps = mutableListOf(); arrived = false; scrolled = false; actions.clear()
        }
    }

    private val turns = object : LinkedHashMap<String, Turn>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Turn>) = size > 64
    }

    @Suppress("UNUSED_PARAMETER")
    fun newTurn(sessionId: String, prompt: String, revision: Long = 0L) = synchronized(turns) {
        turns[sessionId.substringBefore('/')] = Turn(revision)
    }

    internal fun token(sessionId: String): Any? = synchronized(turns) { turns[sessionId.substringBefore('/')] }

    fun revision(sessionId: String): Long? = synchronized(turns) { turns[sessionId.substringBefore('/')]?.editRevision }

    internal fun verifiedIn(sessionId: String, pkg: String) = synchronized(turns) {
        turns[sessionId]?.let { it.pkg == pkg && it.arrived && !it.failed } == true
    }

    internal fun edited(sessionId: String, previous: Long) = synchronized(turns) {
        turns[sessionId.substringBefore('/')]?.takeIf { it.editRevision == previous }?.editRevision = previous + 1
    }

    internal fun suppressLearning(sessionId: String, turn: Any) = synchronized(turns) {
        turns[sessionId.substringBefore('/')]?.takeIf { it === turn }?.stop()
        Unit
    }

    fun observe(sessionId: String, tool: String, args: JsonObject, ok: Boolean, outcome: ActionOutcome?,
                sample: NavigationSample? = null, stoppedRoute: Boolean = false,
                turn: Any? = token(sessionId)): Unit = synchronized(turns) {
        val t = turns[sessionId.substringBefore('/')] ?: return
        if (t !== turn) return
        if (stoppedRoute && !t.failed && '/' !in sessionId) {
            // No earlier step may leak into a correction. Require a fresh read before learning again.
            t.start(null)
            return
        }
        if (!ok || tool == "hand_to_user" || '/' in sessionId) { t.stop(); return }
        if (t.failed) return
        if (tool == "app_launch") {
            if (args.str("activity") != null) t.stop() else t.start(args.str("package"))
            return
        }
        if (tool in setOf("app_open_link", "app_send_intent", "share_to_app", "browser_type", "screen_type",
                "screen_set_wheel") || "routeId" in args) { t.stop(); return }
        if (tool !in setOf("screen_read", "screen_tap", "screen_key", "screen_scroll", "screen_swipe")) return
        if (sample == null) { t.stop(); return }
        val key = sample.display to sample.window
        if (tool == "screen_read" && (sample.pkg != t.pkg || t.window != null && t.window != key)) t.start(sample.pkg)
        if (sample.pkg != t.pkg || t.window != null && t.window != key) { t.stop(); return }
        t.window = key
        val steps = t.steps ?: return
        if (tool == "screen_read") return
        if (outcome == ActionOutcome.NoEffect) { t.arrived = false; return }
        if (outcome != ActionOutcome.Effective) { t.stop(); return }
        t.arrived = false
        if (t.actions.size >= MAX_STEPS * 2) { t.stop(); return }
        when (tool) {
            "screen_tap" -> {
                val label = sample.label
                when {
                    args.str("kind") == "long" || (args.str("node") == null && args.str("text") == null) -> t.stop()
                    label == "返回" -> t.back()
                    label == null || !TeachingSteps.isSafe("点击「$label」") || steps.size >= MAX_STEPS -> t.stop()
                    else -> {
                        steps += label
                        t.actions += buildJsonObject { put("tap", label) }
                        t.arrived = sample.arrived
                    }
                }
            }
            "screen_key" -> if (args.str("key") == "back") t.back() else t.stop()
            "screen_scroll" -> {
                val direction = args.str("direction") ?: return t.stop()
                t.scrolled = true
                t.actions += buildJsonObject {
                    put("scroll", direction)
                    if ("node" in args) put("area", "current scrollable list")
                }
            }
            "screen_swipe" -> {
                val stroke = sample.stroke ?: return t.stop()
                t.scrolled = true
                t.actions += stroke
            }
        }
    }

    fun route(sessionId: String): Pair<String, List<String>>? = synchronized(turns) {
        val t = turns[sessionId.substringBefore('/')] ?: return null
        if (t.failed || !t.arrived || t.scrolled) return null
        val pkg = t.pkg ?: return null
        val steps = t.steps?.toList()?.takeIf { it.size >= 2 } ?: return null
        pkg to steps
    }

    fun finish(sessionId: String, ok: Boolean): End = synchronized(turns) {
        val root = sessionId.substringBefore('/')
        val t = turns[root] ?: return End(null, false, null, 0L)
        val success = ok && !t.failed
        val target = t.steps?.lastOrNull()?.takeIf { success && t.arrived && t.scrolled }
        val method = target?.let { JsonArray(t.actions.toList() + listOf(buildJsonObject { put("check", it) })) }
        val trace = t.steps?.takeIf { target != null && it.size >= 2 && t.actions.none { step -> "swipe" in step } }
            ?.joinToString(" → ", prefix = "Verified navigation with scrolling: ")
        val end = End(t.pkg, success, if (success) route(sessionId) else null, t.revision, trace, method, target)
        turns.remove(root)
        end
    }

    companion object { const val MAX_STEPS = 6 }
}
