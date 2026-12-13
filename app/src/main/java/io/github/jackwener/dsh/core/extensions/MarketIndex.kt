package io.github.jackwener.dsh.core.extensions

import io.github.jackwener.dsh.core.engine.RpcJson
import java.io.InputStream
import java.net.URI
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.longOrNull

/**
 * dsh plugin-market index format 1 (scratch/dsh `.agents/notes/implemented/feature/
 * 2026-10-02-plugin-market-index-format.md`). It validates a local or fetched directory
 * for discovery independently of the engine and reports invalid fields by their JSON path.
 */
object MarketIndex {
    const val DEFAULT_URL = "https://plugin.dshdesk.com/data/plugin-index.json"

    private val oldDefaultUrls = setOf(
        "https://cdn.jsdelivr.net/gh/jackwener/DSH-Android@main/plugins/index.json",
        "https://cdn.jsdelivr.net/gh/jackwener/DeepseekHarness-Android@main/plugins/index.json",
    )

    fun isDefault(url: String): Boolean = url == DEFAULT_URL

    /** Rewrite former defaults while preserving user-specified order, matching the engine. */
    fun migrateIndexes(urls: List<String>): List<String> = urls.map { if (it in oldDefaultUrls) DEFAULT_URL else it }.distinct()

    data class Document(val title: LocalizedText, val description: LocalizedText?, val metadata: MarketIndexMetadata, val plugins: List<MarketEntry>)

    class InvalidIndex(val path: String, reason: String) : Exception("$path: $reason")

    private val NAME = Regex("^(?:@[a-z0-9][a-z0-9._~-]*/)?[a-z0-9][a-z0-9._~-]*$")
    private val LANG = Regex("^[a-z]{2,8}(-[a-z0-9]{1,8})*$")
    private const val NUMBER = "(?:0|[1-9]\\d*)"
    private const val PRE_RELEASE = "(?:$NUMBER|\\d*[a-zA-Z-][0-9a-zA-Z-]*)"
    private val SEMVER = Regex("^$NUMBER\\.$NUMBER\\.$NUMBER(?:-$PRE_RELEASE(?:\\.$PRE_RELEASE)*)?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?$")
    private val COMMIT = Regex("^[0-9a-f]{40}$")
    private val PATH_SEGMENT = Regex("^[A-Za-z0-9._@+-]+$")
    private val DATA_ICON = Regex("^data:image/(?:svg\\+xml|png|jpeg|webp);base64,([A-Za-z0-9+/]+={0,2})$")
    private val WHITESPACE = Regex("[\\s\\p{Z}]+")

    @Serializable
    private data class Directory<Plugin>(
        val format: JsonElement? = null,
        val title: JsonElement? = null,
        val description: JsonElement? = null,
        val metadata: JsonElement? = null,
        val plugins: List<Plugin>? = null,
    )

    fun parse(text: String, indexUrl: String): Document = text.byteInputStream().use { parse(it, indexUrl) }

    @OptIn(ExperimentalSerializationApi::class)
    internal fun parse(input: InputStream, indexUrl: String): Document {
        val reader = PluginReader(indexUrl)
        val root = try {
            RpcJson.decodeFromStream(Directory.serializer(reader), input)
        } catch (_: IllegalArgumentException) {
            // Streaming JSON wraps serializer exceptions. Preserve the precise bad field for diagnostics.
            throw reader.failure ?: InvalidIndex("$", "invalid index JSON")
        }
        val format = (root.format as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        if (format != 1L) throw InvalidIndex("$.format", "must be 1")
        val title = localized(root.title, "$.title") ?: throw InvalidIndex("$.title", "required")
        val description = localized(root.description, "$.description")
        val meta = root.metadata?.let {
            if (it !is JsonObject) throw InvalidIndex("$.metadata", "must be an object")
            runCatching { RpcJson.decodeFromJsonElement(MarketIndexMetadata.serializer(), it) }.getOrElse { throw InvalidIndex("$.metadata", "invalid") }
        } ?: MarketIndexMetadata()
        val entries = root.plugins ?: throw InvalidIndex("$.plugins", "must be an array")
        entries.forEachIndexed { position, entry ->
            val metadata = entry.metadata
            metadata.category?.let {
                if (it !in meta.categories) throw InvalidIndex("$.plugins[$position].metadata.category", "undeclared category $it")
            }
            metadata.labels.forEach {
                if (it !in meta.labels) throw InvalidIndex("$.plugins[$position].metadata.labels", "undeclared label $it")
            }
            metadata.sortKeys.keys.forEach {
                if (it !in meta.sortKeys) throw InvalidIndex("$.plugins[$position].metadata.sortKeys", "undeclared sort key $it")
            }
        }
        return Document(title, description, meta, entries)
    }

    private class PluginReader(private val indexUrl: String) : KSerializer<MarketEntry> by MarketEntry.serializer() {
        private val seen = HashSet<String>()
        var failure: InvalidIndex? = null
            private set

        override fun deserialize(decoder: Decoder): MarketEntry = try {
            readEntry(decoder)
        } catch (e: InvalidIndex) {
            failure = e
            throw e
        }

        private fun readEntry(decoder: Decoder): MarketEntry {
            val path = "$.plugins[${seen.size}]"
            val plugin = (decoder as JsonDecoder).decodeJsonElement() as? JsonObject ?: throw InvalidIndex(path, "not an object")
            val name = (plugin["name"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: throw InvalidIndex("$path.name", "required")
            if (name.length > 214 || !NAME.matches(name)) throw InvalidIndex("$path.name", "not a valid package name")
            if (!seen.add(name)) throw InvalidIndex("$path.name", "duplicate")
            plugin["title"]?.let { localized(it, "$path.title") }
            plugin["description"]?.let { localized(it, "$path.description") }
            val versions = plugin["versions"] as? JsonArray ?: throw InvalidIndex("$path.versions", "required")
            if (versions.isEmpty()) throw InvalidIndex("$path.versions", "must not be empty")
            val versionSet = HashSet<String>()
            versions.forEachIndexed { position, version -> checkVersion(version, "$path.versions[$position]", versionSet) }
            (plugin["dist-tags"] as? JsonObject)?.forEach { (tag, target) ->
                val version = (target as? JsonPrimitive)?.contentOrNull
                if (version == null || version !in versionSet) throw InvalidIndex("$path.dist-tags.$tag", "target is not a listed version")
            }
            val entry = try {
                RpcJson.decodeFromJsonElement(MarketEntry.serializer(), rawPlugin(plugin, versions))
            } catch (_: IllegalArgumentException) {
                throw InvalidIndex(path, "invalid plugin fields")
            }
            entry.homepage?.let { if (httpUri(it) == null) throw InvalidIndex("$path.homepage", "must be an http(s) URL") }
            entry.repository?.let { repository ->
                val address = httpUri(repository.url)
                if (address == null || address.rawQuery != null || address.rawFragment != null) throw InvalidIndex("$path.repository.url", "invalid repository URL")
                repository.directory?.let { checkPackagePath(it, "$path.repository.directory") }
            }
            val ordered = entry.versions.sortedWith { left, right -> compareVersion(right.version, left.version) }
            val preferred = ordered.firstOrNull { !isPrerelease(it.version) } ?: ordered.first()
            return entry.copy(
                icon = entry.icon?.let { icon(it, indexUrl, "$path.icon") },
                versions = ordered,
                defaultVersion = preferred.version,
            )
        }
    }

    /** Ignore live engine annotations supplied by a remote index. */
    private fun rawPlugin(plugin: JsonObject, versions: JsonArray): JsonObject {
        val fields = plugin - setOf("defaultVersion", "installation", "webOnly")
        val metadata = fields["metadata"]
        val cleaned = when (metadata) {
            JsonNull -> fields - "metadata"
            is JsonObject -> fields + ("metadata" to JsonObject(metadata.filterValues { it != JsonNull }.mapValues { (key, value) ->
                if (key == "sortKeys" && value is JsonObject) JsonObject(value.filterValues { it != JsonNull }) else value
            }))
            else -> fields
        }
        val rawVersions = JsonArray(versions.map { JsonObject((it as JsonObject) - setOf("install", "compatibility")) })
        return JsonObject(cleaned + ("versions" to rawVersions))
    }

    private fun localized(el: JsonElement?, path: String): LocalizedText? {
        when (el) {
            null -> return null
            is JsonPrimitive -> {
                val s = el.contentOrNull
                if (!el.isString || s.isNullOrBlank()) throw InvalidIndex(path, "must be non-blank text")
                return LocalizedText.of(s)
            }
            is JsonObject -> {
                if ("en" !in el) throw InvalidIndex(path, "must contain en")
                val map = el.mapValues { (k, v) ->
                    if (!LANG.matches(k)) throw InvalidIndex("$path.$k", "bad language id")
                    val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
                    if (s.isNullOrBlank()) throw InvalidIndex("$path.$k", "must be non-blank text")
                    s
                }
                return LocalizedText(map)
            }
            else -> throw InvalidIndex(path, "must be text")
        }
    }

    private fun checkVersion(el: JsonElement, p: String, seen: MutableSet<String>) {
        val o = el as? JsonObject ?: throw InvalidIndex(p, "not an object")
        val version = (o["version"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: throw InvalidIndex("$p.version", "required")
        if (!SEMVER.matches(version)) throw InvalidIndex("$p.version", "not an exact version")
        if (!seen.add(version)) throw InvalidIndex("$p.version", "duplicate")
        val ts = (o["publishTimestamp"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: throw InvalidIndex("$p.publishTimestamp", "required integer")
        if (ts < 0 || ts >= 100_000_000_000L) throw InvalidIndex("$p.publishTimestamp", "out of range")
        o["engines"]?.let { metadata ->
            val engines = metadata as? JsonObject ?: throw InvalidIndex("$p.engines", "must be an object")
            engines["dsh"]?.let { entry ->
                val dsh = (entry as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                if (dsh.isNullOrBlank() || dsh.startsWith("workspace:")) throw InvalidIndex("$p.engines.dsh", "must be a version range")
            }
        }
        val source = o["source"] as? JsonObject ?: throw InvalidIndex("$p.source", "required")
        when ((source["type"] as? JsonPrimitive)?.contentOrNull) {
            "npm" -> (source["registry"] as? JsonPrimitive)?.contentOrNull?.let { r ->
                val u = httpUri(r)
                if (u == null || u.rawQuery != null || u.rawFragment != null)
                    throw InvalidIndex("$p.source.registry", "must be an http(s) URL without credentials, query or fragment")
            }
            "git" -> {
                val url = (source["url"] as? JsonPrimitive)?.contentOrNull ?: throw InvalidIndex("$p.source.url", "required")
                val u = httpUri(url)
                val segments = u?.rawPath.orEmpty().removePrefix("/").split('/')
                if (u == null || u.scheme != "https" || segments.size < 2 || segments.any { it.isEmpty() } ||
                    u.rawQuery != null || u.rawFragment != null || url.endsWith(".tgz", true) || url.endsWith(".tar.gz", true)) {
                    throw InvalidIndex("$p.source.url", "must be a canonical https repository URL")
                }
                val commit = (source["commit"] as? JsonPrimitive)?.contentOrNull
                if (commit == null || !COMMIT.matches(commit)) throw InvalidIndex("$p.source.commit", "must be a 40-hex commit")
                (source["path"] as? JsonPrimitive)?.contentOrNull?.let { checkPackagePath(it, "$p.source.path") }
            }
            else -> throw InvalidIndex("$p.source.type", "must be npm or git")
        }
    }

    private fun checkPackagePath(path: String, key: String) {
        if (path.split('/').any { it == "." || it == ".." || !PATH_SEGMENT.matches(it) }) throw InvalidIndex(key, "invalid")
    }

    private fun httpUri(text: String): URI? = runCatching { URI(text) }.getOrNull()?.takeIf {
        it.scheme in setOf("http", "https") && it.host != null && it.rawUserInfo == null
    }

    /** Resolves a relative icon against the index URL; only https (or same-origin) URLs and small data URLs pass. */
    private fun icon(icon: String, indexUrl: String, path: String): String {
        if (icon.startsWith("data:")) {
            val payload = DATA_ICON.matchEntire(icon)?.groupValues?.get(1) ?: throw InvalidIndex(path, "unsupported data URL")
            val size = payload.length / 4 * 3 - payload.takeLastWhile { it == '=' }.length
            if (payload.length % 4 != 0 || size > 32 * 1024) throw InvalidIndex(path, "invalid data URL")
            return icon
        }
        val base = runCatching { URI(indexUrl) }.getOrNull() ?: throw InvalidIndex(path, "bad index URL")
        val resolved = runCatching { base.resolve(icon) }.getOrNull() ?: throw InvalidIndex(path, "bad URL")
        val sameOrigin = resolved.scheme == base.scheme && resolved.host == base.host && resolved.port == base.port
        if (resolved.host == null || resolved.rawUserInfo != null || resolved.scheme != "https" && !sameOrigin) throw InvalidIndex(path, "must be https or same origin")
        return resolved.toString()
    }

    private fun isPrerelease(version: String) = '-' in version.substringBefore('+')

    private fun compareVersion(a: String, b: String): Int {
        val left = a.substringBefore('+')
        val right = b.substringBefore('+')
        val leftCore = left.substringBefore('-').split('.')
        val rightCore = right.substringBefore('-').split('.')
        for (i in leftCore.indices) {
            compareNumeric(leftCore[i], rightCore[i]).let { if (it != 0) return it }
        }
        val leftTag = left.substringAfter('-', "")
        val rightTag = right.substringAfter('-', "")
        if (leftTag.isEmpty() || rightTag.isEmpty()) return leftTag.isEmpty().compareTo(rightTag.isEmpty())
        val leftParts = leftTag.split('.')
        val rightParts = rightTag.split('.')
        for (i in 0 until minOf(leftParts.size, rightParts.size)) {
            val x = leftParts[i]
            val y = rightParts[i]
            val xNumeric = x.all { it in '0'..'9' }
            val yNumeric = y.all { it in '0'..'9' }
            val result = when {
                xNumeric && yNumeric -> compareNumeric(x, y)
                xNumeric != yNumeric -> yNumeric.compareTo(xNumeric)
                else -> x.compareTo(y)
            }
            if (result != 0) return result
        }
        return leftParts.size.compareTo(rightParts.size)
    }

    private fun compareNumeric(a: String, b: String) = a.length.compareTo(b.length).takeIf { it != 0 } ?: a.compareTo(b)

    /** The install arguments of the format (`<name>@<version>` for npm; `git+<url>.git#<commit>[&path:/<path>]`). */
    fun installSpec(name: String, v: MarketVersion): String = v.install?.spec ?: when (v.source?.type) {
        "git" -> {
            val url = v.source.url.orEmpty().removeSuffix(".git")
            "git+$url.git#${v.source.commit}" + (v.source.path?.let { "&path:/$it" } ?: "")
        }
        else -> "$name@${v.version}"
    }

    /**
     * Plain local matching for the installed list and an offline index: every word of [text] must
     * occur in the name, author, keywords or any language of the title/description. CJK text also
     * matches by two-character pieces (dsh's search splits Chinese the same way).
     */
    fun matches(text: String, haystack: List<String?>): Boolean =
        matcher(text)(haystack.filterNotNull().joinToString("\n").lowercase())

    internal fun matcher(text: String): (String) -> Boolean {
        val terms = text.lowercase().split(WHITESPACE).filter(String::isNotEmpty).flatMap { word ->
            if (word.length > 2 && word.all { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }) {
                word.windowed(2)
            } else listOf(word)
        }.distinct()
        return { haystack -> terms.all { it in haystack } }
    }

    fun haystack(e: MarketEntry): List<String?> =
        listOf(e.name, e.author) + e.metadata.keywords + e.title?.all.orEmpty() + e.description?.all.orEmpty()
}
