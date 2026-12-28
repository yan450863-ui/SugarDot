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
 * ended normally, without a loop-guard stop, teach anything.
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
    private val reflections = LinkedHashMap<String, RouteTracker.End>()

    fun newTurn(sessionId: String, prompt: String) {
        synchronized(reflections) { reflections.remove(sessionId.substringBefore('/')) }
        tracker.newTurn(sessionId, prompt, notes.userRevision)
    }

    suspend fun observe(sessionId: String, tool: String, args: JsonObject, result: ToolResult) {
        if (tool == "app_note") return // Managing a record is not a screen action or a source for reflection.
        if (!tool.startsWith("app_") && !tool.startsWith("screen_") && tool != "browser_type" && tool != "hand_to_user") return
        if (!reflectOn()) {
            tracker.suppressLearning(sessionId)
            return
        }
        tracker.observe(sessionId, tool, args, result.ok, result.content.filterIsInstance<Content.Text>().joinToString("\n") { it.text }, result.outcome, result.errorCode)
    }

    internal suspend fun suggest(sessionId: String, pkg: String, text: String, kind: AppNotes.Kind): AppNotes.Outcome {
        if (!reflectOn()) return AppNotes.Outcome.Rejected("已关闭学习新经验。")
        val revision = tracker.revision(sessionId) ?: return AppNotes.Outcome.Rejected("本次任务已结束。")
        return notes.add(pkg, text, kind, revision)
    }

    internal fun managementList(sessionId: String, pkg: String): String? {
        if (tracker.revision(sessionId) != notes.userRevision || !notes.isInstalled(pkg)) return null
        return notes.managementList(pkg)
    }

    internal fun editOne(sessionId: String, pkg: String, id: String, action: String, text: String?): AppNotes.Outcome {
        val revision = tracker.revision(sessionId) ?: return AppNotes.Outcome.Rejected("本次任务已结束。")
        if (!notes.isInstalled(pkg)) return AppNotes.Outcome.Rejected("应用未安装。")
        val result = notes.editOne(pkg, id, action, text, revision)
        if (result is AppNotes.Outcome.Saved) tracker.edited(sessionId, revision)
        return result
    }

    /** `experience/turn {sessionId, ok}`: records the route and tells the engine whether to reflect on the turn. */
    suspend fun turnEnded(params: JsonObject): JsonObject {
        val sessionId = params.str("sessionId").orEmpty().substringBefore('/')
        val end = tracker.finish(sessionId, params.bool("ok") == true)
        val pkg = end.pkg
        val reflect = end.success && pkg != null && reflectOn() && notes.userRevision == end.revision && notes.isInstalled(pkg)
        if (reflect) {
            end.route?.let { (app, steps) -> notes.addRoute(app, steps, end.revision) }
            synchronized(reflections) {
                reflections[sessionId] = end
                if (reflections.size > 64) reflections.remove(reflections.keys.first())
            }
        }
        return buildJsonObject {
            put("reflect", reflect)
            if (reflect && pkg != null) { put("package", pkg); put("label", labelOf(pkg)) }
        }
    }

    /** `experience/notes {sessionId, package, notes: [{text, kind}]}`: the reflection's findings (filtered like app_note). */
    suspend fun reflected(params: JsonObject): Int {
        val sessionId = params.str("sessionId") ?: return 0
        val pkg = params.str("package") ?: return 0
        val end = synchronized(reflections) { reflections.remove(sessionId) } ?: return 0
        if (pkg != end.pkg || !reflectOn() || notes.userRevision != end.revision) return 0
        return (params["notes"] as? JsonArray).orEmpty().take(MAX_REFLECTED).count { e ->
            val o = e as? JsonObject ?: return@count false
            val text = o.str("text") ?: return@count false
            val kind = AppNotes.TOOL_KINDS.firstOrNull { it.name == o.str("kind") } ?: AppNotes.Kind.fact
            notes.add(pkg, text, kind, end.revision) is AppNotes.Outcome.Saved
        }
    }

    companion object { const val MAX_REFLECTED = 3 }
}

class RouteTracker {
    class End(val pkg: String?, val success: Boolean, val route: Pair<String, List<String>>?, val revision: Long)

    private class Turn(val revision: Long) {
        // Explicit edits may continue in this turn. Its earlier reflection must remain invalidated.
        var editRevision = revision
        /** The app this turn last worked in. */
        var pkg: String? = null
        /** Route since app_launch of [pkg]; null = none or broken. */
        var steps: MutableList<String>? = null
        var failed = false
    }

    private val turns = object : LinkedHashMap<String, Turn>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Turn>) = size > 64
    }

    @Suppress("UNUSED_PARAMETER")
    fun newTurn(sessionId: String, prompt: String, revision: Long = 0L) = synchronized(turns) {
        turns[sessionId.substringBefore('/')] = Turn(revision)
    }

    fun revision(sessionId: String): Long? = synchronized(turns) { turns[sessionId.substringBefore('/')]?.editRevision }

    internal fun edited(sessionId: String, previous: Long) = synchronized(turns) {
        turns[sessionId.substringBefore('/')]?.takeIf { it.editRevision == previous }?.editRevision = previous + 1
    }

    internal fun suppressLearning(sessionId: String) = synchronized(turns) {
        turns[sessionId.substringBefore('/')]?.apply { failed = true; steps = null }
        Unit
    }

    fun observe(sessionId: String, tool: String, args: JsonObject, ok: Boolean, text: String, outcome: ActionOutcome?, errorCode: String?) = synchronized(turns) {
        val t = turns[sessionId.substringBefore('/')] ?: return
        if (errorCode == "loop_guard" || text.contains(LOOP_STOP)) { t.failed = true; t.steps = null; return }
        if (errorCode in setOf("needs_user", "user_declined", "stale_target") || text.startsWith("This step needs the user") || errorCode == "user_took_over" || tool == "hand_to_user") { t.failed = true; t.steps = null; return }
        SWITCHED.find(text)?.groupValues?.get(1)?.let { p -> if (p != t.pkg) { t.pkg = p; t.steps = null } }
        val steps = t.steps
        when (tool) {
            "app_launch" -> if (ok) {
                t.pkg = args.str("package")
                t.steps = if (args.str("activity") == null) mutableListOf() else null
            }
            "app_open_link", "app_send_intent", "share_to_app" -> if (ok) { t.pkg = args.str("package") ?: t.pkg; t.steps = null }
            "screen_tap" -> {
                if (steps == null || !ok || outcome != ActionOutcome.Effective) return
                val label = TAPPED.find(text)?.groupValues?.get(1)?.trim()
                when {
                    args.str("kind") == "long" || (args.str("node") == null && args.str("text") == null) -> t.steps = null
                    label != null && label in BACK -> steps.removeLastOrNull()
                    label == null || !TeachingSteps.isSafe("点击「$label」") -> t.steps = null
                    else -> { steps += label; if (steps.size > MAX_STEPS) t.steps = null }
                }
            }
            "screen_key" -> if (steps != null && ok) { if (args.str("key") == "back") steps.removeLastOrNull() else t.steps = null }
            "screen_type", "browser_type" -> if (steps != null) t.steps = null
        }
    }

    fun route(sessionId: String): Pair<String, List<String>>? = synchronized(turns) {
        val t = turns[sessionId.substringBefore('/')] ?: return null
        val pkg = t.pkg ?: return null
        val steps = t.steps?.toList()?.takeIf { it.size >= 2 } ?: return null
        pkg to steps
    }

    /** The turn is over ([ok]: it ended normally); a later turn starts without a route. */
    fun finish(sessionId: String, ok: Boolean): End = synchronized(turns) {
        val root = sessionId.substringBefore('/')
        val t = turns[root] ?: return End(null, false, null, 0L)
        val success = ok && !t.failed
        val end = End(t.pkg, success, if (success) route(sessionId) else null, t.revision)
        turns.remove(root)
        end
    }

    companion object {
        const val MAX_STEPS = 6
        private const val LOOP_STOP = "[Loop guard] Stopped"
        private val TAPPED = Regex("Tapped(?: at -?\\d+,-?\\d+)? \\[([^\\]\\n]+)]")
        private val SWITCHED = Regex("Effect: switched to .* \\(([\\w.]+)\\)\\.")
        private val BACK = setOf("返回", "Back", "back", "Navigate up", "向上导航")
    }
}
