package io.github.jackwener.dsh.core.feedback

import io.github.jackwener.dsh.core.capability.str
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RepositoryUpgradeTest {
    @get:Rule val temporary = TemporaryFolder()
    private var now = 5_000_000L
    private var saved: String? = null
    private fun id(letter: Char) = "ghu_" + letter.toString().repeat(30)
    private fun result(letter: Char) = GitHubFeedbackApi.Poll.Authorized(
        id(letter), 300, "ghr_" + letter.toString().repeat(30), 6000)
    private fun newSession(rotate: (String, String) -> GitHubFeedbackApi.Poll.Authorized = { _, _ -> error("unexpected renewal") }) =
        RepositorySessions("app", { saved }, { saved = it }, { saved = null }, rotate) { now }

    @Test fun sameAccountAcrossChatsAndRestartOnlyRotatesOnce() = runBlocking {
        newSession().connect(0, "tester", result('a'))
        var calls = 0
        val sessions = newSession { client, token ->
            check(client == "app" && token == result('a').renewal)
            calls++
            result('b')
        }
        assertTrue(sessions.acquire(0).access == id('a'))
        now += 260_000
        coroutineScope {
            List(5) { async(Dispatchers.Default) { sessions.acquire(0).access == id('b') } }.awaitAll().forEach { assertTrue(it) }
        }
        assertEquals(1, calls)
        assertTrue(newSession().acquire(0).renewal == result('b').renewal)
        assertFalse(sessions.acquire(0).toString().contains("ghu"))
    }

    @Test fun disconnectWinsOverLateRefresh() = runBlocking {
        lateinit var sessions: RepositorySessions
        sessions = newSession { _, _ -> sessions.disconnect(); result('b') }
        sessions.connect(0, "tester", result('a'))
        now += 301_000
        val late = runCatching { sessions.acquire(1) }.exceptionOrNull()
        assertTrue(late is RepositorySessions.Changed)
        assertNull(saved)
        assertEquals(RepositoryAccess.State.Missing, sessions.status().first)
    }

    @Test fun expiredOrRevokedAccessStopsAndTransientFailureKeepsGrant() = runBlocking {
        var calls = 0
        val sessions = newSession { _, _ -> calls++; throw GitHubFeedbackApi.Rejected(if (calls == 1) 503 else 401) }
        sessions.connect(0, "tester", result('a'))
        now += 301_000
        assertTrue(runCatching { sessions.acquire(1) }.exceptionOrNull() is GitHubFeedbackApi.Rejected)
        assertTrue(runCatching { sessions.acquire(1) }.isFailure)
        assertEquals(1, calls)
        assertEquals(RepositoryAccess.State.Saved, sessions.status().first)
        now += 31_000
        assertTrue(runCatching { sessions.acquire(1) }.exceptionOrNull() is RepositorySessions.LoginRequired)
        assertEquals(RepositoryAccess.State.Expired, sessions.status().first)
        assertTrue(runCatching { sessions.acquire(2) }.isFailure)
        assertEquals(2, calls)
        assertEquals(RepositoryAccess.State.Expired to "tester", newSession().status())
        assertFalse(saved!!.contains(id('a')) || saved!!.contains(result('a').renewal!!))
    }

    @Test fun lateRejectionCannotReplaceReconnectedAccount() = runBlocking {
        val sessions = newSession()
        sessions.connect(0, "first", result('a'), web = true)
        val first = sessions.acquire(1)
        sessions.rejected(1, first)
        val reopened = newSession()
        assertTrue(runCatching { reopened.acquire(0) }.exceptionOrNull() is RepositorySessions.LoginRequired)
        reopened.connect(0, "second", result('b'), web = true)
        reopened.rejected(0, first)
        assertEquals(RepositoryAccess.State.Saved to "second", newSession().status())
        reopened.disconnect()
        assertEquals(RepositoryAccess.State.Missing to null, newSession().status())
    }

    @Test fun oldGrantWithoutRenewalStillWorksUntilExpiry() = runBlocking {
        saved = buildJsonObject {
            put("app", "app"); put("login", "tester"); put("access", id('x')); put("until", now + 120_000)
        }.toString()
        val sessions = newSession()
        assertEquals("tester", sessions.acquire(0).login)
        now += 121_000
        assertTrue(runCatching { sessions.acquire(0) }.exceptionOrNull() is RepositorySessions.LoginRequired)
    }

    @Test fun vaultChoiceNeverPersistsAndCannotResumeAfterDisconnect() = runBlocking {
        val sessions = newSession()
        val value = "github_pat_" + "x".repeat(40)
        assertFalse(RepositorySessions.fineGrained("unrelated"))
        sessions.useForSession(0, "tester", value)
        assertTrue(sessions.acquire(1).access == value)
        assertNull(saved)
        assertEquals(RepositoryAccess.State.Missing, newSession().status().first)
        now += 8 * 60 * 60_000L
        assertTrue(runCatching { sessions.acquire(1) }.isFailure)
        sessions.dropTemporary()
        assertTrue(runCatching { sessions.useForSession(1, "tester", value) }.isFailure)
        assertNull(saved)
    }

    @Test fun fixedCliOperationsOnly() {
        val commands = mapOf("gh repo list" to "repos", "gh repo view a/b" to "repo", "gh issue list --repo a/b" to "issues",
            "gh pr list --repo a/b" to "prs", "gh release list --repo a/b" to "releases",
            "gh release view v1.0 --repo a/b" to "release")
        for ((command, action) in commands) assertEquals(action, RepositoryAccess.parseCommand(command)?.str("action"))
        for (command in listOf("gh auth token", "gh release view .. --repo a/b", "gh repo view a/b?x",
            "gh release upload v1 file.apk --repo a/b", "gh pr list --repo a/b --web", "gh repo list\n", "gh repo view a/b&&id"))
            assertNull(RepositoryAccess.parseCommand(command))
        assertFalse(RepositoryApi.validQuery(buildJsonObject { put("action", "repos"); put("page", 0) }))
        assertFalse(RepositoryApi.validQuery(buildJsonObject { put("action", "status"); put("extra", true) }))
    }

    private fun client(reply: (Request) -> Pair<Int, String>) = OkHttpClient.Builder().addInterceptor { chain ->
        val r = chain.request()
        val (code, text) = reply(r)
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("test")
            .body(text.toResponseBody("application/json".toMediaType())).build()
    }.build()

    @Test fun webGrantRotatesOnWorkerAcrossRestarts() = runBlocking {
        var calls = 0
        val api = GitHubFeedbackApi(client { request ->
            assertEquals(GitHubWebLogin.TOKEN, request.url.toString())
            val body = checkNotNull(request.body)
            assertTrue(body.isOneShot())
            val form = Buffer().also { body.writeTo(it) }.readUtf8()
            assertFalse("client_secret" in form)
            if (calls == 0) assertTrue("code_verifier=" in form && "code=" in form)
            else assertTrue("refresh_token=" + result('a' + calls - 1).renewal in form)
            val pair = result('a' + calls++)
            200 to buildJsonObject {
                put("access_token", pair.token); put("token_type", "bearer"); put("expires_in", 28800)
                put("refresh_token", pair.renewal); put("refresh_token_expires_in", 15552000)
            }.toString()
        })
        fun restart() = RepositorySessions("app", { saved }, { saved = it }, { saved = null },
            { _, _ -> error("device route") }, api::webRenew) { now }
        restart().connect(0, "tester", api.webCode("app", "abcdefgh", "v".repeat(43)), web = true)
        repeat(2) {
            now += 28_800_000L
            assertTrue(restart().acquire(0).web)
        }
        assertEquals(3, calls)
    }

    @Test fun refreshUsesDeviceFlowOnlyAndKeepsRotatedPair() {
        val api = GitHubFeedbackApi(client { request ->
            assertEquals("https://github.com/login/oauth/access_token", request.url.toString())
            val body = requireNotNull(request.body)
            assertTrue(body.isOneShot())
            val form = Buffer().also { body.writeTo(it) }.readUtf8()
            assertTrue("grant_type=refresh_token" in form && "client_secret" !in form)
            assertNull(request.header("Authorization"))
            200 to buildJsonObject {
                put("access_token", id('b')); put("token_type", "bearer"); put("expires_in", 28800)
                put("refresh_token", result('b').renewal); put("refresh_token_expires_in", 15552000)
            }.toString()
        })
        val next = api.renew("app", checkNotNull(result('a').renewal))
        assertTrue(next.renewal == result('b').renewal && next.token == id('b'))
    }

    @Test fun filtersPrivateResponseFieldsAndPullRequests() = runBlocking {
        val api = RepositoryApi(client { request ->
            assertEquals("api.github.com", request.url.host)
            assertEquals("/repos/a/b/issues", request.url.encodedPath)
            assertEquals("GET", request.method)
            200 to """[{"number":2,"title":"keep","body":"omit"},{"number":3,"pull_request":{},"title":"omit"}]"""
        })
        val output = api.read(id('a'), checkNotNull(RepositoryAccess.parseCommand("gh issue list --repo a/b")))
        assertTrue("keep" in output.toString() && "omit" !in output.toString())
    }

    @Test fun initializesSelectedFilesThenTagsAndPublishesWithoutAssets() = runBlocking {
        val root = "a".repeat(40)
        val tree = "b".repeat(40)
        val commit = "c".repeat(40)
        var head: String? = null
        var tagged = false
        val writes = mutableListOf<String>()
        val api = RepositoryApi(client { request ->
            val route = request.url.encodedPath.removePrefix("/repos/a/b/")
            val body = request.body?.let {
                writes += request.method + " " + route
                Json.parseToJsonElement(Buffer().apply { it.writeTo(this) }.readUtf8()).jsonObject
            }
            when (route) {
                "branches" -> 200 to "[]"
                "git/ref/heads/trunk" -> if (head == null) 409 to "{}" else 200 to """{"object":{"sha":"$head"}}"""
                "contents/src/a%20%23.txt" -> {
                    assertEquals("YWJj", body!!.str("content"))
                    assertFalse("sha" in body)
                    head = root
                    201 to """{"commit":{"sha":"$root","parents":[],"tree":{"sha":"$tree"}}}"""
                }
                "git/blobs" -> 201 to """{"sha":"$tree"}"""
                "git/trees" -> {
                    assertEquals(tree, body!!.str("base_tree"))
                    assertEquals("src/b.kt", body.getValue("tree").jsonArray.single().jsonObject.str("path"))
                    201 to """{"sha":"$commit"}"""
                }
                "git/commits" -> {
                    assertEquals(JsonPrimitive(root), body!!.getValue("parents").jsonArray.single())
                    201 to """{"sha":"$commit"}"""
                }
                "git/refs/heads/trunk" -> {
                    assertEquals(JsonPrimitive(false), body!!["force"])
                    head = body.str("sha")
                    200 to "{}"
                }
                "git/commits/$commit" -> 200 to """{"sha":"$commit"}"""
                "git/matching-refs/tags/v1" -> if (tagged)
                    200 to """[{"ref":"refs/tags/v1","object":{"type":"commit","sha":"$commit"}}]"""
                    else 200 to """[{"ref":"refs/tags/v10"}]"""
                "git/refs" -> {
                    assertEquals("refs/tags/v1", body!!.str("ref"))
                    assertEquals(commit, body.str("sha"))
                    tagged = true
                    201 to "{}"
                }
                "releases" -> {
                    assertEquals("v1", body!!.str("tag_name"))
                    assertEquals(commit, body.str("target_commitish"))
                    201 to """{"id":7}"""
                }
                "releases/tags/v1" -> 200 to """{"id":7,"tag_name":"v1","html_url":"https://github.com/a/b/releases/tag/v1","draft":false,"assets":[]}"""
                else -> error(route)
            }
        })
        val branch = buildJsonObject { put("action", "branch"); put("repo", "a/b"); put("branch", "trunk") }
        assertEquals(JsonPrimitive(true), api.read(id('a'), branch)["empty"])
        val work = api.development(id('a'), "a/b") { true }
        val init = buildJsonObject {
            put("action", "init"); put("repo", "a/b"); put("branch", "trunk"); put("title", "First")
            put("prefix", "src"); putJsonArray("files") { add("a #.txt"); add("b.kt") }
        }
        assertEquals(commit, work.write(init, "trunk") { _, _ -> "abc".toByteArray() }.str("sha"))
        val tag = buildJsonObject { put("action", "tag"); put("repo", "a/b"); put("tag", "v1"); put("sha", commit) }
        assertEquals(commit, work.write(tag, "trunk") { _, _ -> error("files") }.str("sha"))
        val release = JsonObject(tag + mapOf("action" to JsonPrimitive("release"), "title" to JsonPrimitive("First")))
        val result = work.write(release, "trunk") { _, _ -> error("files") }
        assertEquals("0", result.str("assetCount"))
        assertEquals(commit, result.str("sha"))
        assertEquals(listOf("PUT contents/src/a%20%23.txt", "POST git/blobs", "POST git/trees", "POST git/commits",
            "PATCH git/refs/heads/trunk", "POST git/refs", "POST releases"), writes)
    }

    @Test fun uploadHasOnePostAndRequiresVerifiedReadback() = runBlocking {
        val bytes = "one immutable file".toByteArray()
        val methods = mutableListOf<String>()
        ReleaseSnapshot.snapshot(bytes.inputStream(), temporary.root, "file.apk", bytes.size.toLong()).use { file ->
            val api = RepositoryApi(client { request ->
                methods.add(request.method)
                if (request.method == "POST") {
                    assertEquals("uploads.github.com", request.url.host)
                    assertEquals("/repos/a/b/releases/12/assets", request.url.encodedPath)
                    assertEquals("file.apk", request.url.queryParameter("name"))
                    val body = checkNotNull(request.body)
                    assertTrue(body.isOneShot())
                    assertArrayEquals(bytes, Buffer().also { body.writeTo(it) }.readByteArray())
                    201 to """{"id":99,"name":"file.apk"}"""
                } else {
                    assertEquals("api.github.com", request.url.host)
                    assertEquals("/repos/a/b/releases/assets/99", request.url.encodedPath)
                    200 to buildJsonObject {
                        put("id", 99); put("state", "uploaded"); put("name", file.name); put("size", file.size)
                        put("digest", "sha256:" + file.sha256)
                    }.toString()
                }
            })
            assertEquals(99L, api.upload(id('a'), "a/b", 12, file).id())
        }
        assertEquals(listOf("POST", "GET"), methods)
        assertTrue(temporary.root.listFiles()!!.isEmpty())
    }

    @Test fun neverConfirmsWrongDigestOrRetriesUncertainWrites() = runBlocking {
        for (code in listOf(302, 503, 201)) {
            var posts = 0
            val api = RepositoryApi(client { request ->
                if (request.method == "POST") {
                    posts++
                    code to """{"id":1,"name":"a.zip"}"""
                } else 200 to """{"id":1,"name":"a.zip","state":"uploaded","size":1,"digest":"wrong"}"""
            })
            ReleaseSnapshot.snapshot(byteArrayOf(1).inputStream(), temporary.root, "a.zip", 1).use {
                assertTrue(runCatching { api.upload(id('a'), "a/b", 12, it) }.isFailure)
            }
            assertEquals(1, posts)
        }
    }

    @Test fun cancelledUploadStopsBeforeNetworkOrBeforeWriting() = runBlocking {
        var calls = 0
        val api = RepositoryApi(client { calls++; 500 to "{}" })
        ReleaseSnapshot.snapshot(byteArrayOf(1).inputStream(), temporary.root, "a.zip", 1).use {
            assertTrue(runCatching { api.upload(id('a'), "a/b", 12, it) { false } }.isFailure)
            assertTrue(runCatching { it.body { false }.writeTo(Buffer()) }.isFailure)
        }
        assertEquals(0, calls)
    }

    @Test fun filesMustBeReleaseArtifactsInWorkspace() {
        for (path in listOf("/tmp/a.apk", "../a.apk", ".git/a.zip", "dir/.env", "folder/a.keystore", "dir/a.zip\n"))
            assertTrue(runCatching { ReleaseSnapshot.pathParts(path) }.isFailure)
        assertEquals("file.apk", ReleaseSnapshot.pathParts("build/file.apk").last())
    }
}
