package io.github.jackwener.dsh.core.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URI

/**
 * The update manifest (format 1) is uploaded alongside the APK on GitHub Releases by
 * the project publisher. Everything the updater trusts is checked again on the phone:
 * the APK's SHA-256 against [Apk.sha256], then its package, versionCode and signer against the
 * installed app (ApkCheck) — [signerSha256] only lets the app refuse early, before a download.
 */
data class UpdateManifest(
    val versionCode: Long,
    val versionName: String,
    val minSdk: Int,
    val apk: Apk,
    /** SHA-256 of the release signing certificate (lowercase hex, no colons). */
    val signerSha256: String,
    /** Release notes (Markdown) by language (`zh`, `en`). */
    val notes: Map<String, String>,
    val publishedAt: String?,
    /** The raw text, kept so a found update survives a process restart without a new fetch. */
    val raw: String,
    val earlierChanges: List<ReleaseChange> = emptyList(),
) {
    data class Apk(val name: String, val size: Long, val sha256: String, val urls: List<String>)
    data class ReleaseChange(val versionCode: Long, val versionName: String, val notes: Map<String, String>,
                             val publishedAt: String? = null)

    /** Notes in the UI language ([lang] `zh` / `en` …), else English, else any. */
    fun notesFor(lang: String): String? = notes[lang] ?: notes["en"] ?: notes.values.firstOrNull()

    /** A cached offer only authorizes the release the user actually reviewed. */
    internal fun matchesOffer(offer: UpdateManifest): Boolean =
        versionCode == offer.versionCode && versionName == offer.versionName && minSdk == offer.minSdk &&
            apk == offer.apk && signerSha256 == offer.signerSha256 && notes == offer.notes

    fun changesSince(installedCode: Long, lang: String): List<Pair<String, String>> =
        (earlierChanges + ReleaseChange(versionCode, versionName, notes))
            .filter { it.versionCode > installedCode }.sortedByDescending { it.versionCode }
            .mapNotNull { change ->
                val description = change.notes[lang] ?: change.notes["en"] ?: change.notes.values.firstOrNull()
                description?.let { change.versionName to it }
            }

    class Invalid(val path: String, reason: String) : Exception("$path: $reason")

    companion object {
        const val FORMAT = 1L
        private const val REPO = "https://github.com/yan450863-ui/SugarDot"
        internal const val SUGARDOT_PACKAGE = "io.github.jackwener.dsh.linux.standalone"
        internal const val ARM64 = "arm64-v8a"
        internal const val GITHUB_SOURCE = "$REPO/releases/latest/download/sugardot-update-arm64.json"

        internal fun parseGitHub(text: String): UpdateManifest {
            val manifest = parse(text, SUGARDOT_PACKAGE, requirePackage = true)
            if (!Regex("[0-9]+(?:\\.[0-9]+){1,3}").matches(manifest.versionName)) {
                throw Invalid("$.versionName", "expected a stable SugarDot version")
            }
            val name = "DSH-Android-Linux-${manifest.versionName}-standalone-$ARM64-release.apk"
            val url = "$REPO/releases/download/v${manifest.versionName}/$name"
            if (manifest.apk.name != name || manifest.apk.urls != listOf(url)) {
                throw Invalid("$.apk", "expected the official SugarDot ARM64 release asset")
            }
            if (manifest.apk.size >= 2L * 1024 * 1024 * 1024) throw Invalid("$.apk.size", "too large for GitHub Releases")
            return manifest
        }

        private val HEX64 = Regex("^[0-9a-f]{64}$")
        private val json = Json { ignoreUnknownKeys = true }

        /** Parses and validates; [packageName]: when the manifest names a package it must be this one. */
        fun parse(text: String, packageName: String? = null, requirePackage: Boolean = false): UpdateManifest {
            val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: throw Invalid("$", "not a JSON object")
            if (root.long("format") != FORMAT) throw Invalid("$.format", "must be $FORMAT")
            val namedPackage = root.str("packageName")
            if (requirePackage && namedPackage == null) throw Invalid("$.packageName", "required")
            if (packageName != null && namedPackage != null && namedPackage != packageName) {
                throw Invalid("$.packageName", "does not match the installed app")
            }
            val code = root.long("versionCode")?.takeIf { it > 0 } ?: throw Invalid("$.versionCode", "must be a positive integer")
            val name = root.str("versionName")?.takeIf { it.isNotBlank() } ?: throw Invalid("$.versionName", "required")
            val minSdk = root.long("minSdk")?.takeIf { it in 1..1000 }?.toInt() ?: throw Invalid("$.minSdk", "must be an API level")
            val apk = root["apk"] as? JsonObject ?: throw Invalid("$.apk", "must be an object")
            val size = apk.long("size")?.takeIf { it > 0 } ?: throw Invalid("$.apk.size", "must be a positive integer")
            val sha = hex64(apk.str("sha256"), "$.apk.sha256")
            val urls = (apk["urls"] as? JsonArray)?.mapIndexed { i, u ->
                val s = (u as? JsonPrimitive)?.takeIf { it.isString }?.content
                val uri = s?.let { runCatching { URI(it) }.getOrNull() }
                if (uri?.scheme != "https" || uri.host.isNullOrEmpty() || uri.userInfo != null) throw Invalid("$.apk.urls[$i]", "must be an https URL")
                s
            } ?: throw Invalid("$.apk.urls", "must be an array")
            if (urls.isEmpty()) throw Invalid("$.apk.urls", "must not be empty")
            val apkName = apk.str("name")?.takeIf { it.isNotBlank() } ?: "DSH-Android-$name.apk"
            val signer = hex64(root.str("signerSha256"), "$.signerSha256")
            val notes = when (val n = root["notes"]) {
                null -> emptyMap()
                is JsonPrimitive -> n.contentOrNull?.takeIf { n.isString && it.isNotBlank() }?.let { mapOf("en" to it) } ?: throw Invalid("$.notes", "must be text")
                is JsonObject -> n.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }?.let { k to it } }.toMap()
                else -> throw Invalid("$.notes", "must be an object of texts")
            }
            val history = (root["earlierChanges"] as? JsonArray)?.take(80).orEmpty().mapNotNull { entry ->
                val row = entry as? JsonObject ?: return@mapNotNull null
                val previousCode = row.long("versionCode")?.takeIf { it in 1 until code } ?: return@mapNotNull null
                val previousName = row.str("versionName")?.takeIf { it.isNotBlank() && it.length <= 32 } ?: return@mapNotNull null
                val previousNotes = (row["notes"] as? JsonObject)?.mapNotNull { (language, value) ->
                    (value as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }
                        ?.content?.let { language to it }
                }?.toMap().orEmpty()
                ReleaseChange(previousCode, previousName, previousNotes, row.str("publishedAt"))
            }.distinctBy { it.versionCode }
            return UpdateManifest(code, name, minSdk, Apk(apkName, size, sha, urls), signer, notes, root.str("publishedAt"), text, history)
        }

        /** 64 hex digits; colons (keytool / apksigner style) and case are normalized away. */
        private fun hex64(s: String?, path: String): String =
            s?.replace(":", "")?.lowercase()?.takeIf { HEX64.matches(it) } ?: throw Invalid(path, "must be a SHA-256 hex digest")

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
    }
}

/** Whether a valid manifest is an update to offer this device. */
enum class Offer {
    /** Newer than the installed build, runs here, not skipped. */
    Offer,
    /** Same or older versionCode (a stale mirror, or already updated). */
    NotNewer,
    /** Needs a newer Android than this device has. */
    Unsupported,
    /** The user chose 跳过此版本 for this versionCode. */
    Skipped;

    companion object {
        fun of(m: UpdateManifest, installedCode: Long, sdk: Int, skippedCode: Long?): Offer = when {
            m.versionCode <= installedCode -> NotNewer
            m.minSdk > sdk -> Unsupported
            skippedCode != null && m.versionCode == skippedCode -> Skipped
            else -> Offer
        }
    }
}
