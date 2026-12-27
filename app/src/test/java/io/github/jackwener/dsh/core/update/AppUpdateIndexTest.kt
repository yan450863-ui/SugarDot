package io.github.jackwener.dsh.core.update

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class AppUpdateIndexTest {
    private val api = "https://api.github.com/repos/yan450863-ui/SugarDot/releases"
    private val backup = "https://updates.example.org/sugardot.json"
    private val name = "DSH-Android-Linux-3.1.15-standalone-arm64-v8a-release.apk"
    private val sha = "a".repeat(64)
    private val raw = """{"format":1,"packageName":"${UpdateManifest.SUGARDOT_PACKAGE}","versionCode":116,
        "versionName":"3.1.15","minSdk":29,"signerSha256":"${"b".repeat(64)}","notes":{"zh":"修复朗读"},
        "apk":{"name":"$name","size":5678,"sha256":"$sha",
        "urls":["https://github.com/yan450863-ui/SugarDot/releases/download/v3.1.15/$name"]}}"""
    private val release = """{"tag_name":"v3.1.15","draft":false,"prerelease":false,"assets":[
        {"name":"sugardot-update-arm64.json","id":48,"url":"https://other.invalid/","state":"uploaded",
        "size":${raw.toByteArray().size},"digest":"sha256:${Sha256.of(raw.byteInputStream())}"},
        {"name":"$name","state":"uploaded","size":5678,"digest":"sha256:$sha"}]}"""

    @Test fun quickPrimaryDoesNotUseApiQuota() = runBlocking {
        val calls = mutableListOf<String>()
        val m = fetchAppManifest(116) { url, _ -> calls += url; raw }
        assertEquals(listOf(UpdateManifest.GITHUB_SOURCE), calls)
        assertEquals(116L, m.versionCode)
    }

    @Test fun slowPrimaryUsesOnlyTheSameRepositoriesReleaseAsset() = runBlocking {
        val calls = mutableListOf<Pair<String, String>>()
        var cancelled = false
        val m = fetchAppManifest(115, staggerMs = 10) { url, accept ->
            calls += url to accept
            when (url) {
                UpdateManifest.GITHUB_SOURCE -> try { awaitCancellation() } finally { cancelled = true }
                "$api/latest" -> release
                "$api/assets/48" -> raw
                else -> error("unexpected destination")
            }
        }
        assertTrue(cancelled)
        assertEquals("修复朗读", m.notesFor("zh"))
        assertEquals("$api/assets/48" to "application/octet-stream", calls.last())
    }

    @Test fun rateLimitedApiDoesNotCancelASlowWorkingRelease() = runBlocking {
        val m = fetchAppManifest(115, staggerMs = 10) { url, _ ->
            if (url != UpdateManifest.GITHUB_SOURCE) throw UpdateHttpException(403, true)
            delay(50)
            raw
        }
        assertEquals(116L, m.versionCode)
    }

    @Test fun oldPrimaryStillTriesLatestApiAndKnownNewerCannotBeReplaced() {
        val old = raw.replace("116", "115")
        val m = runBlocking { fetchAppManifest(116) { url, _ -> when (url) {
            UpdateManifest.GITHUB_SOURCE -> old
            "$api/latest" -> release
            else -> raw
        } } }
        assertEquals(116L, m.versionCode)
        val failure = assertThrows(AllSourcesFailed::class.java) {
            runBlocking { fetchAppManifest(117) { url, _ -> if (url == "$api/latest") release else raw } }
        }
        assertTrue(appCheckError(failure).contains("旧版本"))
    }

    @Test fun invalidReleasesAndDigestMismatchesCannotBecomeOffers() {
        for (bad in listOf(
            release.replace("\"draft\":false", "\"draft\":true"), release.replace("\"prerelease\":false", "\"prerelease\":true"),
            release.replace("v3.1.15", "v3.1.16"), release.replace("v3.1.15", "agent-engine-7"),
            release.replace("uploaded", "open"), release.replace("\"id\":48", "\"id\":-1"),
            release.replace(sha, "c".repeat(64)), release.replace("5678", "1234"),
            release.replaceFirst("sha256:", "sha256:1"), release.replace("sugardot-update-arm64.json", "upstream.json"),
        )) {
            val error = assertThrows(AllSourcesFailed::class.java) {
                runBlocking { fetchAppManifest(115) { url, _ -> when (url) {
                    UpdateManifest.GITHUB_SOURCE, ATOM_INDEX -> throw UnknownHostException()
                    "$api/latest" -> bad
                    else -> raw
                } } }
            }
            assertTrue(appCheckError(error).contains("校验失败"))
        }
    }

    @Test fun atomUsesPinnedTagAndSameManifestWhenGithubIsOffline() = runBlocking {
        val base = "$ATOM_ASSETS/v3.1.15"
        val manifest = "sugardot-update-arm64.json"
        val atom = """{"prerelease":false,"tag_name":"v3.1.15","assets":[
            {"name":"$manifest","size":${raw.toByteArray().size},"browser_download_url":"$base/$manifest"},
            {"name":"$name","size":5678,"browser_download_url":"$base/$name"}]}"""
        suspend fun offer(response: String, accept: Boolean = true) = fetchAppManifest(116, acceptMirror = { accept }) { url, _ -> when (url) {
            ATOM_INDEX -> response
            "$base/$manifest" -> raw
            else -> throw UnknownHostException()
        } }
        val result = offer(atom)
        assertEquals(listOf("$base/$name", result.apk.urls.single()), result.releaseApk().urls)
        assertTrue(runCatching { offer(atom, false) }.isFailure)
        for (bad in listOf(atom.replace("false", "true"), atom.replace("5678", "8888"), atom.replace("3.1.15", "3.1.14"),
            atom.replace("atomgit.com", "example.invalid"), atom.replace("sugardot-releases", "another"))) {
            assertTrue(runCatching { offer(bad) }.isFailure)
        }
        val cdn = "https://file-cdn.gitcode.com/releases/test?signature=temporary"
        assertTrue(allowedReleaseLocation("$base/$name", cdn))
        assertFalse(allowedReleaseLocation("$base/$name", cdn.replace("https:", "http:")))
        assertFalse(allowedReleaseLocation("$base/$name", cdn.replace(".com/", ".com.example/")))
        assertFalse(allowedReleaseLocation(result.apk.urls.single(), cdn))
        assertTrue(allowedReleaseLocation(result.apk.urls.single(), "https://release-assets.githubusercontent.com/asset"))
        val state = UpdateState.Downloading(result, 1417, 5678)
        assertEquals(24, state.percent)
        assertNull(state.copy(total = 0).percent)
        assertTrue(state.transferring)
        assertFalse(UpdateState.Available(result, true).transferring)
    }

    @Test fun networkErrorsAndDeadlineDoNotReportUpToDate() {
        val network = assertThrows(AllSourcesFailed::class.java) {
            runBlocking { fetchAppManifest(116) { url, _ ->
                if (url == UpdateManifest.GITHUB_SOURCE) throw UnknownHostException()
                throw UpdateHttpException(403, true)
            } }
        }
        assertTrue(appCheckError(network).contains("解析"))
        val timeout = assertThrows(SocketTimeoutException::class.java) {
            runBlocking { fetchAppManifest(116, staggerMs = 5, deadlineMs = 60) { _, _ -> awaitCancellation() } }
        }
        assertTrue(appCheckError(timeout).contains("超时"))
    }

    private val keys by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair() }
    private val payload get() = """{"kind":"sugardot-release-v1","issuedAt":1000,"expiresAt":2000,"app":$raw,"engine":null}"""

    private fun signed(text: String = payload): String {
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keys.private)
            update(text.toByteArray())
            sign()
        }
        val encoder = Base64.getEncoder()
        return """{"payload":"${encoder.encodeToString(text.toByteArray())}","signature":"${encoder.encodeToString(signature)}"}"""
    }

    private fun verify(text: String) = verifyUpdateIndex(text, listOf(keys.public), now = 1500)

    @Test fun signedIndexChecksBothVersionsWithoutAnyWorkingGitHubHost() = runBlocking {
        val index = signed()
        val calls = mutableListOf<String>()
        fun request(url: String): String {
            calls += hostOf(url)
            if (url == backup) return index
            throw UnknownHostException()
        }
        val app = fetchAppManifest(115, indexUrl = backup, verifyIndex = ::verify) { url, _ -> request(url) }
        assertTrue(app.matchesOffer(UpdateManifest.parseGitHub(raw)))
        assertNull(fetchEngineIndex(UpdateManifest.ARM64, indexUrl = backup, verifyIndex = ::verify) { request(it.url) })
        assertEquals(listOf("github.com", "updates.example.org", "raw.githubusercontent.com", "updates.example.org"), calls)
    }

    @Test fun refusesUnsignedTamperedExpiredWrongTypeOrIncompleteCopies() {
        val valid = signed()
        val encoded = Base64.getEncoder().encodeToString(payload.toByteArray())
        val changed = Base64.getEncoder().encodeToString(payload.replace("116", "117").toByteArray())
        for (invalid in listOf(raw, valid.replace(encoded, changed), signed(payload.replace("2000", "1500")),
            signed(payload.replace("2000", "9999999")), signed(payload.replace("1000", "1950")),
            signed(payload.replace("sugardot-release-v1", "engine")), signed(payload.replace(",\"engine\":null", "")),
            signed(payload.replace("github.com/", "example.com/")))) {
            assertTrue(runCatching { verify(invalid) }.isFailure)
        }
    }

    @Test fun badBackupOrMissingObjectDoesNotMeanNoIndependentEngine() {
        for (status in listOf(404, 200)) {
            val failure = assertThrows(UnknownHostException::class.java) {
                runBlocking {
                    fetchEngineIndex(UpdateManifest.ARM64, indexUrl = backup, verifyIndex = ::verify) {
                        if (it.url != backup) throw UnknownHostException()
                        if (status == 404) throw UpdateHttpException(404, true)
                        "{}"
                    }
                }
            }
            assertEquals(EngineUpdateError.Dns, engineNetworkError(failure))
        }
    }

    @Test fun fallbackMustRespectNewestKnownVersionAndNeverBypassTheEngineVerifier() {
        val wrapped = signed(payload.replace("\"engine\":null", "\"engine\":\"unverified\""))
        val error = assertThrows(AllSourcesFailed::class.java) {
            runBlocking { fetchAppManifest(117, indexUrl = backup, verifyIndex = ::verify) { url, _ ->
                if (url == backup) wrapped else throw UnknownHostException()
            } }
        }
        assertTrue(appCheckError(error).contains("旧版本"))
        val engine = runBlocking { fetchEngineIndex(UpdateManifest.ARM64, indexUrl = backup, verifyIndex = ::verify) {
            if (it.url == backup) wrapped else throw UnknownHostException()
        } }
        assertEquals("unverified", engine)
        assertTrue(runCatching { EngineUpdateManifest.parse(requireNotNull(engine), listOf(keys.public)) }.isFailure)
    }
}
