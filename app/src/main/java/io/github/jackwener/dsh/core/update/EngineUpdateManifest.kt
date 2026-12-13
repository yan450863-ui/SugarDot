package io.github.jackwener.dsh.core.update

import kotlinx.serialization.json.*
import java.security.PublicKey

internal data class EngineHost(val packageName: String, val code: Long, val abi: String, val bundledSha: String)

/** The signature covers the exact payload bytes, including compatibility, URL and release notes. */
internal data class EngineUpdateManifest(
    val revision: Long,
    val version: String,
    val host: EngineHost,
    val artifact: UpdateManifest.Apk,
    val notes: Map<String, String>,
    val raw: String,
) {
    fun fits(installed: EngineHost) = host == installed
    fun matchesApproval(approved: EngineUpdateManifest?, installed: EngineHost) = fits(installed) && this == approved
    fun newerThan(currentRevision: Long, currentSha: String) = revision > currentRevision && artifact.sha256 != currentSha
    fun notesFor(language: String) = notes[language] ?: notes["en"] ?: notes.values.firstOrNull().orEmpty()

    companion object {
        private const val PROJECT = "yan450863-ui/SugarDot"
        const val REPO = "https://github.com/$PROJECT"
        const val MAX_ARCHIVE = 128L * 1024 * 1024
        private val hex = Regex("[0-9a-f]{64}")
        private val version = Regex("[A-Za-z0-9][A-Za-z0-9._+\\-]{0,127}")

        fun sources(abi: String): List<EngineIndexSource> {
            require(abi in setOf("arm64-v8a", "x86_64"))
            val path = "updates/sugardot-engine-$abi.json"
            return listOf(
                EngineIndexSource("https://raw.githubusercontent.com/$PROJECT/main/$path"),
                EngineIndexSource("https://api.github.com/repos/$PROJECT/contents/$path?ref=main", "application/vnd.github.raw+json"),
                EngineIndexSource("$REPO/raw/refs/heads/main/$path"),
            )
        }

        fun parse(raw: String, keys: List<PublicKey>): EngineUpdateManifest {
            val m = verifiedUpdatePayload(raw, keys)
            require(m.number("format") == 1L) { "unknown engine format" }
            val revision = m.number("revision").also { require(it > 0) }
            val name = m.text("version").also { require(version.matches(it)) }
            val pkg = m.text("packageName").also { require(it == UpdateManifest.SUGARDOT_PACKAGE) }
            val code = m.number("hostVersionCode").also { require(it > 0) }
            val abi = m.text("abi").also { require(it in setOf("arm64-v8a", "x86_64")) }
            val base = m.text("baseEngineSha256").also { require(hex.matches(it)) }
            val sha = m.text("sha256").also { require(hex.matches(it)) }
            val size = m.number("size").also { require(it in 1..MAX_ARCHIVE) }
            val file = "SugarDot-Agent-$revision-$abi.zip"
            val url = "$REPO/releases/download/agent-engine-$revision/$file"
            require(m.text("url") == url) { "unexpected engine source" }
            val notes = m["notes"]?.jsonObject?.mapValues { (_, v) -> v.jsonPrimitive.content } ?: emptyMap()
            return EngineUpdateManifest(revision, name, EngineHost(pkg, code, abi, base),
                UpdateManifest.Apk(file, size, sha, listOf(url)), notes, raw)
        }

        private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.let {
            require(it.isString); it.content
        }
        private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.let {
            require(!it.isString); requireNotNull(it.longOrNull)
        }
    }
}
