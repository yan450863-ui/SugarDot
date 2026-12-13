package io.github.jackwener.dsh.core.update

import kotlinx.serialization.json.*
import java.security.PublicKey

internal const val ANDROID_ENGINE_RUNTIME = "android-node24-v1"

internal data class EngineHost(
    val packageName: String,
    val code: Long,
    val abi: String,
    val bundledSha: String,
    val runtime: String,
)

/** The signature covers the exact payload bytes, including compatibility, URL and release notes. */
internal data class EngineUpdateManifest(
    val revision: Long,
    val version: String,
    val host: EngineHost,
    val artifact: ReleaseAsset,
    val notes: Map<String, String>,
    val raw: String,
) {
    fun fits(installed: EngineHost) = host == installed
    // GitHub and the signed mirror can use different whitespace around the same signed payload.
    fun matchesApproval(approved: EngineUpdateManifest?, installed: EngineHost) =
        approved != null && fits(installed) && copy(raw = approved.raw) == approved
    fun newerThan(currentRevision: Long, currentSha: String) =
        revision > currentRevision && artifact.sha256 != currentSha && artifact.sha256 != host.bundledSha
    fun notesFor(language: String) = notes[language] ?: notes["en"] ?: notes.values.firstOrNull().orEmpty()

    companion object {
        private const val PROJECT = "yan450863-ui/SugarDot"
        const val REPO = "https://github.com/$PROJECT"
        const val MAX_ARCHIVE = 128L * 1024 * 1024
        private val hex = Regex("[0-9a-f]{64}")
        private val nativeVersion = Regex("""0\.2\.2-rc\.5-android-arm64-[0-9a-f]{10}""")

        fun supports(host: EngineHost, version: String) =
            host.packageName == UpdateManifest.SUGARDOT_PACKAGE && host.code > 0 &&
                host.abi == UpdateManifest.ARM64 && host.runtime == ANDROID_ENGINE_RUNTIME &&
                hex.matches(host.bundledSha) && nativeVersion.matches(version)

        fun sources(abi: String): List<EngineIndexSource> {
            require(abi == UpdateManifest.ARM64)
            val path = "updates/sugardot-engine-$abi.json"
            return listOf(
                EngineIndexSource("https://raw.githubusercontent.com/$PROJECT/main/$path"),
                EngineIndexSource("https://api.github.com/repos/$PROJECT/contents/$path?ref=main", "application/vnd.github.raw+json"),
                EngineIndexSource("$REPO/raw/refs/heads/main/$path"),
            )
        }

        fun parse(raw: String, keys: List<PublicKey>): EngineUpdateManifest {
            val m = verifiedUpdatePayload(raw, keys)
            // Legacy clients only understand format 1 and must also reject native bundles.
            require(m.number("format") == 2L) { "unknown engine format" }
            val revision = m.number("revision").also { require(it > 0) }
            val name = m.text("version")
            val host = EngineHost(m.text("packageName"), m.number("hostVersionCode"), m.text("abi"),
                m.text("baseEngineSha256"), m.text("runtime"))
            require(supports(host, name)) { "unsupported Android engine or host" }
            val sha = m.text("sha256").also { require(hex.matches(it) && it != host.bundledSha) }
            val size = m.number("size").also { require(it in 1..MAX_ARCHIVE) }
            val file = "SugarDot-Agent-$revision-${host.abi}.zip"
            val url = "$REPO/releases/download/agent-engine-$revision/$file"
            require(m.text("url") == url) { "unexpected engine source" }
            val notes = m["notes"]?.jsonObject?.mapValues { (_, v) -> v.jsonPrimitive.content } ?: emptyMap()
            return EngineUpdateManifest(revision, name, host, ReleaseAsset(size, sha, listOf(url), "zip"), notes, raw)
        }

        private fun JsonObject.text(key: String): String {
            val value = this[key] as? JsonPrimitive ?: throw IllegalArgumentException("missing $key")
            require(value.isString) { "$key must be text" }
            return value.content
        }
        private fun JsonObject.number(key: String): Long {
            val value = this[key] as? JsonPrimitive ?: throw IllegalArgumentException("missing $key")
            require(!value.isString) { "$key must be an integer" }
            return requireNotNull(value.longOrNull) { "$key must be an integer" }
        }
    }
}
