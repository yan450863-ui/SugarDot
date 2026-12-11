package io.github.jackwener.dsh.core.update

import kotlinx.serialization.json.*
import java.security.PublicKey
import java.security.Signature
import java.util.Base64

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
    fun newerThan(currentRevision: Long, currentSha: String) = revision > currentRevision && artifact.sha256 != currentSha
    fun notesFor(language: String) = notes[language] ?: notes["en"] ?: notes.values.firstOrNull().orEmpty()

    companion object {
        const val REPO = "https://github.com/yan450863-ui/SugarDot"
        const val MAX_ARCHIVE = 128L * 1024 * 1024
        private val hex = Regex("[0-9a-f]{64}")
        private val version = Regex("[A-Za-z0-9][A-Za-z0-9._+\\-]{0,127}")

        fun source(abi: String): String {
            require(abi in setOf("arm64-v8a", "x86_64"))
            return "https://raw.githubusercontent.com/yan450863-ui/SugarDot/main/updates/sugardot-engine-$abi.json"
        }

        fun parse(raw: String, keys: List<PublicKey>): EngineUpdateManifest {
            require(raw.length <= HttpUpdateNet.MAX_MANIFEST) { "manifest too large" }
            val envelope = Json.parseToJsonElement(raw).jsonObject
            val payload = Base64.getDecoder().decode(envelope.text("payload"))
            val signature = Base64.getDecoder().decode(envelope.text("signature"))
            require(keys.any { key -> runCatching {
                Signature.getInstance("SHA256withRSA").run { initVerify(key); update(payload); verify(signature) }
            }.getOrDefault(false) }) { "invalid engine signature" }
            val m = Json.parseToJsonElement(payload.toString(Charsets.UTF_8)).jsonObject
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
