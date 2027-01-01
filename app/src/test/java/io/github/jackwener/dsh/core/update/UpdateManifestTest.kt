package io.github.jackwener.dsh.core.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class UpdateManifestTest {
    private val sha = "aa1b6d28eeed618be26a6dd35c247f4be8378dfbc5ba5f56f1454f0faf0b796a"
    private val signer = "2b37a375ead19476e5d0d9e38920032ea9822e880dcc7540a14e5ab6ac1f4f69"

    private fun manifest(
        format: String = "1", code: String = "22", minSdk: String = "29", urls: String = """["https://github.com/jackwener/DSH-Android/releases/download/v0.3.4/a.apk"]""",
        apkSha: String = "\"$sha\"", signerSha: String = "\"$signer\"", notes: String = """{"zh":"中文说明","en":"English notes"}""", extra: String = "",
    ) = """{"format":$format,"packageName":"io.github.jackwener.dsh","versionCode":$code,"versionName":"0.3.4","minSdk":$minSdk,
        "apk":{"name":"a.apk","size":100,"sha256":$apkSha,"urls":$urls},"signerSha256":$signerSha,"notes":$notes,"publishedAt":"2026-11-01T00:00:00Z"$extra}"""

    private fun invalidAt(text: String, pkg: String? = "io.github.jackwener.dsh"): String =
        try { UpdateManifest.parse(text, pkg); fail("accepted: $text"); "" } catch (e: UpdateManifest.Invalid) { e.path }

    @Test fun parsesAValidManifest() {
        val m = UpdateManifest.parse(manifest(), "io.github.jackwener.dsh")
        assertEquals(22L, m.versionCode)
        assertEquals("0.3.4", m.versionName)
        assertEquals(29, m.minSdk)
        assertEquals(UpdateManifest.Apk("a.apk", 100, sha, listOf("https://github.com/jackwener/DSH-Android/releases/download/v0.3.4/a.apk")), m.apk)
        assertEquals(signer, m.signerSha256)
        assertEquals("2026-11-01T00:00:00Z", m.publishedAt)
    }

    @Test fun digestsAreNormalized() {
        val colons = signer.uppercase().chunked(2).joinToString(":")
        val m = UpdateManifest.parse(manifest(apkSha = "\"${sha.uppercase()}\"", signerSha = "\"$colons\""))
        assertEquals(sha, m.apk.sha256)
        assertEquals(signer, m.signerSha256)
    }

    @Test fun unknownFieldsAreIgnored() {
        assertEquals(22L, UpdateManifest.parse(manifest(extra = ""","future":{"x":1}""")).versionCode)
    }

    @Test fun notesIncludeOnlyUninstalledVersions() {
        val m = UpdateManifest.parse(manifest(extra = ""","earlierChanges":[
            {"versionCode":20,"versionName":"0.3.2","notes":{"en":"Already installed"}},
            {"versionCode":21,"versionName":"0.3.3","publishedAt":"2026-12-30","notes":{"en":"Skipped version"}},
            {"versionCode":23,"versionName":"0.3.5","notes":{"en":"Future version"}}
        ]"""))
        assertEquals(listOf("0.3.4" to "中文说明", "0.3.3" to "Skipped version"), m.changesSince(20, "zh"))
        assertEquals("2026-12-30", m.earlierChanges.single { it.versionCode == 21L }.publishedAt)
        assertEquals(listOf("0.3.4" to "English notes"), m.changesSince(21, "en"))
        assertTrue(m.changesSince(22, "zh").isEmpty())
    }

    @Test fun rejectsWhatTheAppCannotTrust() {
        assertEquals("$", invalidAt("not json"))
        assertEquals("$", invalidAt("[1]"))
        assertEquals("$.format", invalidAt(manifest(format = "2")))
        assertEquals("$.format", invalidAt(manifest(format = "\"1\"")))
        assertEquals("$.versionCode", invalidAt(manifest(code = "0")))
        assertEquals("$.versionCode", invalidAt(manifest(code = "\"22\"")))
        assertEquals("$.minSdk", invalidAt(manifest(minSdk = "-1")))
        assertEquals("$.apk.urls[0]", invalidAt(manifest(urls = """["http://example.com/a.apk"]""")))
        assertEquals("$.apk.urls[1]", invalidAt(manifest(urls = """["https://a.example/a.apk","https://user:pw@b.example/a.apk"]""")))
        assertEquals("$.apk.urls", invalidAt(manifest(urls = "[]")))
        assertEquals("$.apk.sha256", invalidAt(manifest(apkSha = "\"abc\"")))
        assertEquals("$.signerSha256", invalidAt(manifest(signerSha = "null")))
        assertEquals("$.packageName", invalidAt(manifest(), pkg = "io.github.jackwener.dsh.debug"))
    }

    @Test fun notesPickTheUiLanguage() {
        val m = UpdateManifest.parse(manifest())
        assertEquals("中文说明", m.notesFor("zh"))
        assertEquals("English notes", m.notesFor("en"))
        assertEquals("English notes", m.notesFor("fr"))
        assertEquals("only", UpdateManifest.parse(manifest(notes = "\"only\"")).notesFor("zh"))
        assertEquals("中文", UpdateManifest.parse(manifest(notes = """{"zh":"中文"}""")).notesFor("en"))
        assertNull(UpdateManifest.parse(manifest(notes = "{}")).notesFor("zh"))
    }

    @Test fun offerComparesVersionSdkAndSkip() {
        val m = UpdateManifest.parse(manifest(code = "22", minSdk = "30"))
        assertEquals(Offer.Offer, Offer.of(m, installedCode = 21, sdk = 30, skippedCode = null))
        assertEquals(Offer.NotNewer, Offer.of(m, installedCode = 22, sdk = 34, skippedCode = null))
        assertEquals(Offer.NotNewer, Offer.of(m, installedCode = 23, sdk = 34, skippedCode = null))
        assertEquals(Offer.Unsupported, Offer.of(m, installedCode = 21, sdk = 29, skippedCode = null))
        assertEquals(Offer.Skipped, Offer.of(m, installedCode = 21, sdk = 34, skippedCode = 22))
        // Skipping 22 does not hide a later release.
        assertEquals(Offer.Offer, Offer.of(UpdateManifest.parse(manifest(code = "23")), installedCode = 21, sdk = 34, skippedCode = 22))
    }

    @Test fun historicalUpstreamFixtureIsNeverAcceptedForSugarDot() {
        val text = requireNotNull(javaClass.getResource("/updates/upstream-0.3.11.json")).readText()
        assertTrue(runCatching { UpdateManifest.parseGitHub(text) }.isFailure)
        val m = UpdateManifest.parse(text, "io.github.jackwener.dsh")
        assertEquals(signer, m.signerSha256)
        assertTrue(m.apk.urls.first().startsWith("https://github.com/jackwener/DSH-Android/releases/download/v${m.versionName}/"))
        assertTrue(m.notes.keys.containsAll(listOf("zh", "en")))
    }

    @Test fun restoredPromptOnlyApprovesTheSameOfficialRelease() {
        assertEquals("https://github.com/yan450863-ui/SugarDot/releases/latest/download/sugardot-update-arm64.json",
            UpdateManifest.GITHUB_SOURCE)
        val approved = UpdateManifest.parse(manifest())
        assertTrue(approved.copy(raw = "different whitespace").matchesOffer(approved))
        for (changed in listOf(
            approved.copy(versionCode = 23), approved.copy(versionCode = 21), approved.copy(versionName = "0.3.5"),
            approved.copy(apk = approved.apk.copy(sha256 = "f".repeat(64))),
            approved.copy(apk = approved.apk.copy(urls = listOf("https://example.org/old.apk"))),
            approved.copy(signerSha256 = "a".repeat(64)), approved.copy(minSdk = 31), approved.copy(notes = emptyMap()),
        )) assertTrue(!changed.matchesOffer(approved))
    }

    @Test fun publicUpdateChannelOnlyAcceptsTheOfficialStandaloneArm64Asset() {
        val abi = "arm64-v8a"
        val asset = "DSH-Android-Linux-0.3.4-standalone-$abi-release.apk"
        val url = "https://github.com/yan450863-ui/SugarDot/releases/download/v0.3.4/$asset"
        val official = manifest(urls = """["$url"]""")
            .replace("io.github.jackwener.dsh", "io.github.jackwener.dsh.linux.standalone")
            .replace("\"name\":\"a.apk\"", "\"name\":\"$asset\"")
        assertEquals(url, UpdateManifest.parseGitHub(official).apk.urls.single())
        for (foreign in listOf(official.replace("yan450863-ui/SugarDot", "jackwener/DSH-Android"),
            official.replace(abi, "x86_64"), official.replace(".standalone", ".beta"),
            official.replace("standalone-$abi-release", "beta-$abi-release"))) {
            assertTrue(runCatching { UpdateManifest.parseGitHub(foreign) }.isFailure)
        }
    }

    @Test fun patchClassificationAndPromptSnooze() {
        val day = UpdatePolicy.DAY_MS
        assertTrue(UpdatePolicy.isPatchRelease("2.1", "2.1.1"))
        assertTrue(UpdatePolicy.isPatchRelease("2.1.9", "2.1.10"))
        assertTrue(!UpdatePolicy.isPatchRelease("2.0.3", "2.1"))
        assertTrue(!UpdatePolicy.isPatchRelease("2.0.3", "2.1.1"))
        assertTrue(!UpdatePolicy.isPatchRelease("2.1.1", "2.1.1"))
        assertTrue(!UpdatePolicy.promptDue(5 * day, 5 * day + 1))
        assertTrue(UpdatePolicy.promptDue(5 * day, 6 * day))
        assertTrue(UpdatePolicy.promptDue(0, 1))
    }
}
