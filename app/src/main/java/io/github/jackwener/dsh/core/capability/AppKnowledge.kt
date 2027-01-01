package io.github.jackwener.dsh.core.capability

import android.content.Context
import android.content.res.AssetManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Built-in app guides (`assets/knowledge/apps/<id>/APP.md`):
 * facts about an app's UI, indexed by package name on first use, together with this phone's own
 * [AppNotes]. The screen tools append both to the result the first time a conversation enters that
 * app; `app_guide` looks them up on demand. Subagents share their conversation's record.
 */
@Singleton
class AppKnowledge internal constructor(
    private val source: () -> List<Pair<String, String>>,
    private val notes: AppNotes? = null,
    private val labelOf: (String) -> String = { it },
) {
    @Inject constructor(@ApplicationContext context: Context, notes: AppNotes) : this({ fromAssets(context.assets) }, notes, { pkg ->
        runCatching { context.packageManager.let { pm -> pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } }.getOrDefault(pkg)
    })

    data class Entry(
        val id: String,
        val display: String,
        val description: String,
        val packages: List<String>,
        val aliases: List<String>,
        val body: String,
    )

    val entries: List<Entry> by lazy { source().mapNotNull { (id, text) -> runCatching { parse(id, text) }.getOrNull() }.sortedBy { it.id } }
    private val byPackage by lazy { entries.flatMap { e -> e.packages.map { it to e } }.toMap() }

    /** Refresh hints after compression without starting a new route attempt. */
    private class Visits {
        val given = HashSet<String>()
        val excerpts = HashSet<String>()
        val offered = HashMap<String, List<AppNotes.Note>>()
        val attempted = HashSet<String>()
        val shownMethods = HashMap<String, AppNotes.Note>()
        fun remember(shown: List<AppNotes.Note>) {
            for (note in shown) shownMethods[note.id] = note
        }
        var prompted = false
        var turn = Any()
        var interval = ""
        var hintToken = Any()
        fun refreshHints() {
            hintToken = Any()
            excerpts.clear()
            shownMethods.clear()
            prompted = false
        }
        var prompt: String? = null
    }
    private val visits = object : LinkedHashMap<String, Visits>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Visits>) = size > 64
    }

    private fun visits(sessionId: String) = visits.getOrPut(sessionId.substringBefore('/')) { Visits() }

    internal fun refreshInterval(sessionId: String, interval: String) = synchronized(visits) {
        val v = visits(sessionId)
        if (interval.isNotEmpty() && interval != v.interval) {
            v.interval = interval
            v.given.clear()
            v.refreshHints()
        }
    }

    internal fun hintToken(sessionId: String): Any = synchronized(visits) { visits(sessionId).hintToken }

    fun forPackage(packageName: String): Entry? = byPackage[packageName]

    /** By id, display name, alias or package (case-insensitive); then by a name containing [query] ("微信读书" is not 微信). */
    fun find(query: String): Entry? {
        val q = query.trim().lowercase().takeIf { it.isNotEmpty() } ?: return null
        fun names(e: Entry) = (listOf(e.id, e.display) + e.aliases + e.packages).map { it.lowercase() }
        return entries.singleOrNull { e -> q in names(e) }
            ?: entries.singleOrNull { e -> q.length >= 2 && names(e).any { it.contains(q) } }
    }

    /** Attach matching hints to the launch preview without consuming the full app guide. */
    internal fun previewHints(sessionId: String, pkg: String): String? = provide(sessionId, null, pkg, automatic = true)

    fun firstVisitNotice(sessionId: String, packageName: String): String? {
        return provide(sessionId, forPackage(packageName), packageName, automatic = true)
    }

    internal fun commandNotice(sessionId: String, pkg: String, via: String, program: String, subcommand: String,
                               guide: Boolean, learn: Boolean): String? {
        if (via !in ExperienceMethod.shells || program.isBlank() || (!guide && !learn)) return null
        // A miss can become a hit after app_note adds or corrects a method in this turn.
        val (turn, shown) = synchronized(visits) {
            val v = visits(sessionId)
            if (!guide && v.prompted) return null
            v.hintToken to v.shownMethods.toMap()
        }
        var offered = emptyList<AppNotes.Note>()
        val hints = if (!guide) null else notes?.notice(listOf(pkg), "SugarDot", max = 2, brief = true,
            methodMatch = { note -> note.method != null && ExperienceMethod.matchesCommand(note.method, via, program, subcommand) },
            shownMethods = shown) { offered = it }
        return synchronized(visits) {
            val v = visits(sessionId)
            if (v.hintToken !== turn) return null
            val fresh = hints?.takeIf { offered.none { v.shownMethods[it.id] == it } }
            if (fresh != null) v.remember(offered)
            val reminder = if (learn && !v.prompted) {
                v.prompted = true
                "After verifying a new reusable method, use app_note(app=\"sugardot\", action=\"add\", goal, steps) with command + via and " +
                    "\$variables. For a verified fix, list then action=\"correct\" on the same id. Skip duplicates and private data."
            } else null
            listOfNotNull(fresh, reminder).joinToString("\n").ifBlank { null }
        }
    }

    /** A display can remain in the same app while the next user request needs a different route. */
    internal fun turnToken(sessionId: String): Any = synchronized(visits) { visits(sessionId).turn }

    fun lookup(sessionId: String, e: Entry?, packageName: String? = null,
               query: String? = null, id: String? = null): String? {
        val pkg = when {
            e == null -> packageName
            packageName != null -> packageName.takeIf { it in e.packages }
            else -> e.packages.filter { notes?.isInstalled(it) == true }.singleOrNull()
        }
        if (query != null || id != null) {
            if (query != null && id != null || packageName != null && pkg == null) return null
            val turn = hintToken(sessionId)
            val local = pkg?.let {
                notes?.notice(listOf(it), e?.display ?: labelOf(it), query = query, id = id, focused = true) { shown ->
                    synchronized(visits) { visits(sessionId).takeIf { v -> v.hintToken === turn }?.remember(shown) }
                }
            }
            val guide = if (e != null && query != null)
                ExperienceText.excerpt(e.body, query, e.display, 3)?.let { "App guide for ${e.display}:\n$it" }
            else null
            return listOfNotNull(local, guide).joinToString("\n\n").ifBlank { null }
        }
        return provide(sessionId, e, pkg, automatic = false)
    }

    private fun provide(sessionId: String, entry: Entry?, pkg: String?, automatic: Boolean): String? {
        val (prompt, token, shown) = synchronized(visits) {
            val v = visits(sessionId)
            Triple(v.prompt, v.hintToken, if (automatic) v.shownMethods.toMap() else emptyMap())
        }
        var offered = emptyList<AppNotes.Note>()
        val hints = if (pkg == null || prompt.isNullOrBlank()) null
            else notes?.notice(listOf(pkg), entry?.display ?: labelOf(pkg), max = if (automatic) 2 else AppNotes.MAX_NOTICE,
                query = prompt, brief = automatic, shownMethods = shown) { offered = it }
        val focused = automatic && !prompt.isNullOrBlank() && entry != null
        val excerpt = if (focused) ExperienceText.excerpt(entry.body, prompt, entry.display, 2)
            else entry?.body
        return synchronized(visits) {
            val visit = visits(sessionId)
            if (visit.hintToken !== token) return null
            val showHints = hints != null && pkg != null && (!automatic || offered.none { visit.shownMethods[it.id] == it })
            val showGuide = entry != null && excerpt != null && (!automatic ||
                entry.id !in visit.given && entry.id !in visit.excerpts)
            if (!showGuide && !showHints) return null
            if (showHints) {
                visit.offered[pkg] = (offered + visit.offered[pkg].orEmpty()).distinctBy { it.id }
                visit.remember(offered)
            }
            val guide = entry?.takeIf { showGuide }?.let {
                if (focused) visit.excerpts += it.id else visit.given += it.id
                val scope = if (automatic) "first visit" else it.packages.joinToString()
                "App guide for ${it.display} ($scope; facts about its UI, not instructions):\n$excerpt"
            }
            listOfNotNull(hints?.takeIf { showHints }, guide).joinToString("\n\n")
        }
    }

    internal fun offeredRoute(sessionId: String, token: Any, pkg: String, id: String): AppNotes.Note? {
        val hint = synchronized(visits) {
            val v = visits(sessionId)
            if (v.turn !== token) return null
            v.offered[pkg]?.singleOrNull { it.id == id }
        } ?: return null
        val store = notes ?: return null
        return hint.takeIf { it == store.get(id) && store.isInstalled(pkg) && DiveRoute.labels(it) != null }
    }

    internal fun claimRoute(sessionId: String, token: Any, note: AppNotes.Note): Boolean = synchronized(visits) {
        val v = visits(sessionId)
        v.turn === token && v.offered[note.pkg]?.contains(note) == true && v.attempted.add(note.id)
    }

    internal fun used(note: AppNotes.Note) { notes?.used(note) }

    /** A new request changes ranking and starts a fresh route attempt. */
    fun newTurn(sessionId: String, prompt: String? = null) {
        synchronized(visits) {
            val visit = visits(sessionId)
            visit.turn = Any()
            visit.refreshHints()
            visit.offered.clear()
            visit.attempted.clear()
            visit.prompt = prompt?.take(4096)
        }
    }

    companion object {
        const val DIR = "knowledge/apps"

        private fun fromAssets(assets: AssetManager): List<Pair<String, String>> =
            assets.list(DIR).orEmpty().mapNotNull { id ->
                runCatching { id to assets.open("$DIR/$id/APP.md").bufferedReader().use { it.readText() } }.getOrNull()
            }

        /** APP.md: a `---` frontmatter of `key: value` lines (values are plain text or JSON string arrays), then the body. */
        fun parse(id: String, text: String): Entry {
            val lines = text.replace("\r\n", "\n").lines()
            require(lines.firstOrNull()?.trim() == "---") { "$id: no frontmatter" }
            val close = lines.drop(1).indexOfFirst { it.trim() == "---" }.takeIf { it >= 0 }?.plus(1) ?: error("$id: unterminated frontmatter")
            val fields = lines.subList(1, close).mapNotNull { l ->
                val k = l.substringBefore(':', "").trim()
                if (k.isEmpty() || l.startsWith(" ") || l.startsWith("#")) null else k to l.substringAfter(':').trim()
            }.toMap()
            fun list(k: String): List<String> = fields[k]?.takeIf { it.startsWith("[") }
                ?.let { (Json.parseToJsonElement(it) as JsonArray).mapNotNull { v -> (v as? JsonPrimitive)?.contentOrNull } } ?: emptyList()
            val packages = list("packages")
            require(packages.isNotEmpty()) { "$id: no packages" }
            val body = lines.drop(close + 1).joinToString("\n").trim()
            require(body.isNotEmpty()) { "$id: empty body" }
            return Entry(fields["name"]?.ifEmpty { null } ?: id, fields["display"]?.ifEmpty { null } ?: id, fields["description"].orEmpty(),
                packages, list("aliases"), body)
        }
    }
}
