package io.github.jackwener.dsh.core.extensions

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketInstallTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val engine = FakeExtEngine().apply {
        on(ExtMethods.LIST, FakeExtEngine.list())
        on(ExtMethods.INSTALL, """{"result":{"application":"restart-required","restartRequired":true,"name":"@demo/phone","version":"2.0.0"}}""")
    }
    private val host = object : ExtHost {
        override fun busy() = true
        override suspend fun restartEngine() = Unit
    }
    private val store = ExtensionsStore(ExtensionsClient(engine), host, scope)
    private val flow = InstallFlow(store, scope)
    private val name = "@demo/phone"
    private val repo = "https://github.com/Team/Plugins"
    private val path = "packages/@demo/Phone+App"
    private val oldCommit = "a".repeat(40)
    private val commit = "b".repeat(40)
    private val spec = "git+$repo.git#$commit&path:/$path"
    private val archive = "file:/data/user/0/app/staging/phone-2.0.0-123456789abc.tgz"
    private val source = MarketVersionSource("git", url = repo, commit = commit, path = path)
    private val installed = ExtPlugin(name, version = "1.0.0", source = ExtSource("github", "file:/old.tgz",
        repo = repo, input = spec.replace(commit, oldCommit)))
    private val preview = RpcJson.parseToJsonElement("""{
        "name":"$name","version":"2.0.0","kind":"github","repo":"$repo","spec":"$archive",
        "marketSpec":"$spec","bundle":true,"compatible":true,"overrides":[]
    }""").jsonObject

    private fun entry(version: String = "2.0.0", origin: MarketVersionSource = source) = MarketEntry(name,
        repository = MarketRepository(repo, origin.path), defaultVersion = version,
        versions = listOf(MarketVersion(version, source = origin)))

    private fun inspect(reply: JsonObject = preview) = engine.on(ExtMethods.INSPECT) { reply }

    private fun assertBlocked() {
        val failed = flow.state.value as InstallFlow.State.Failed
        assertFalse(failed.canForce)
        flow.confirm()
        flow.confirm(force = true)
        assertEquals(failed, flow.state.value)
        assertEquals(0, engine.count(ExtMethods.INSTALL))
        assertEquals(0, engine.count(ExtMethods.UPDATE))
    }

    @After fun close() = scope.cancel()

    @Test fun `install requires confirmation and sends the audited temporary archive with the exact pin`() {
        inspect()
        flow.startMarket(entry())
        assertTrue(flow.state.value is InstallFlow.State.Confirm)
        assertEquals(JsonPrimitive(spec), engine.last(ExtMethods.INSPECT)["input"])
        assertEquals(0, engine.count(ExtMethods.INSTALL))
        flow.confirm(force = true)
        assertEquals(0, engine.count(ExtMethods.INSTALL))
        flow.confirm()
        flow.confirm()
        assertEquals(1, engine.count(ExtMethods.INSTALL))
        val params = engine.last(ExtMethods.INSTALL)
        assertEquals(setOf("input", "requestId", "marketSpec", "expectedName", "expectedVersion"), params.keys)
        assertEquals(JsonPrimitive(archive), params["input"])
        assertEquals(JsonPrimitive(spec), params["marketSpec"])
        assertEquals(JsonPrimitive(name), params["expectedName"])
        assertEquals(JsonPrimitive("2.0.0"), params["expectedVersion"])
        val done = flow.state.value as InstallFlow.State.Done
        assertNull(done.previousVersion)
        assertEquals("2.0.0", done.view.version)
        assertTrue(done.view.restartRequired)
        assertEquals(RestartState.WaitingForIdle, store.restart.value)
    }

    @Test fun `retry repeats inspection and preserves the original update identity`() {
        engine.on(ExtMethods.INSPECT, """{"error":{"code":"network","actions":["retry-mirror"]}}""")
        flow.startMarket(entry(), installed)
        assertBlocked()
        inspect()
        flow.retry()
        val confirm = flow.state.value as InstallFlow.State.Confirm
        assertEquals(installed.version, confirm.input.previousVersion)
        assertEquals(2, engine.count(ExtMethods.INSPECT))
        assertEquals(JsonPrimitive(spec), engine.last(ExtMethods.INSPECT)["input"])
        flow.confirm()
        val params = engine.last(ExtMethods.INSTALL)
        assertEquals(JsonPrimitive("1.0.0"), params["previousVersion"])
        assertEquals(JsonPrimitive(spec), params["marketSpec"])
        assertEquals(JsonPrimitive(archive), params["input"])
        assertEquals("1.0.0", (flow.state.value as InstallFlow.State.Done).previousVersion)
        assertEquals(0, engine.count(ExtMethods.UPDATE))
    }

    @Test fun `root package keeps the exact commit and omits the directory suffix`() {
        val root = spec.substringBefore("&path:")
        inspect(JsonObject(preview + ("marketSpec" to JsonPrimitive(root))))
        engine.on(ExtMethods.INSTALL, """{"result":{"application":"applied","name":"$name","version":"2.0.0"}}""")
        flow.startMarket(entry(origin = source.copy(url = "$repo.git", path = null)))
        assertEquals(JsonPrimitive(root), engine.last(ExtMethods.INSPECT)["input"])
        flow.confirm()
        assertEquals(JsonPrimitive(root), engine.last(ExtMethods.INSTALL)["marketSpec"])
        assertTrue(flow.state.value is InstallFlow.State.Done)
    }

    @Test fun `an incomplete or mismatched install result never reports success`() {
        inspect()
        val replies = listOf(
            "{}", """{"result":{}}""", """{"result":{"application":"applied"}}""",
            """{"result":{"name":"$name","version":"2.0.0"}}""",
            """{"result":{"application":"restart-required","restartRequired":true,"version":"2.0.0"}}""",
            """{"result":{"application":"restart-required","restartRequired":true,"name":"$name"}}""",
            """{"result":{"application":"applied","name":"other","version":"2.0.0"}}""",
            """{"result":{"application":"restart-required","restartRequired":true,"name":"$name","version":"1.0.0"}}""",
            """{"result":{"application":"pending","name":"$name","version":"2.0.0"}}""",
            """{"error":{"code":"inspection-failed"},"result":{"application":"applied","name":"$name","version":"2.0.0"}}""",
        )
        for (reply in replies) {
            engine.on(ExtMethods.INSTALL, reply)
            flow.startMarket(entry())
            flow.confirm()
            val state = flow.state.value
            assertEquals("reply=$reply, state=$state", ExtCodes.BAD_RESULT, (state as? InstallFlow.State.Failed)?.error?.code)
        }
        assertEquals(replies.size, engine.count(ExtMethods.INSTALL))
        assertEquals(0, engine.count(ExtMethods.LIST))
        assertEquals(RestartState.Idle, store.restart.value)
    }

    @Test fun `cancelled market install does not refresh or restart`() {
        inspect()
        engine.on(ExtMethods.INSTALL, """{"result":{"application":"cancelled","restartRequired":false}}""")
        flow.startMarket(entry(), installed)
        flow.confirm()
        assertEquals(InstallFlow.State.Idle, flow.state.value)
        assertEquals(1, engine.count(ExtMethods.INSTALL))
        assertEquals(0, engine.count(ExtMethods.LIST))
        assertEquals(RestartState.Idle, store.restart.value)
    }

    @Test fun `Git update needs a matching stored source and a different commit`() {
        val original = requireNotNull(installed.source)
        assertTrue(MarketInstall.isUpdate(entry(), installed))
        assertTrue(MarketInstall.isUpdate(entry(), installed.copy(source = original.copy(repo = repo.lowercase()))))
        val invalid = listOf(
            installed.copy(name = "phone"), installed.copy(source = null), installed.copy(malformed = true),
            installed.copy(source = original.copy(input = null)), installed.copy(source = original.copy(input = spec)),
            installed.copy(source = original.copy(kind = "npm")), installed.copy(source = original.copy(repo = "$repo-other")),
            installed.copy(source = original.copy(input = original.input?.replace(path, path.lowercase()))),
            installed.copy(source = original.copy(input = original.input?.substringBefore("&path:"))),
            installed.copy(source = original.copy(repo = null, input = original.input?.replace("Team/", "Other/"))),
        )
        invalid.forEach { plugin ->
            assertFalse(MarketInstall.isUpdate(entry(), plugin))
            flow.startMarket(entry(), plugin)
            assertBlocked()
        }
        assertEquals(0, engine.calls.size)
    }

    @Test fun `market never falls back to a package name when the target cannot be verified`() {
        val version = requireNotNull(entry().installVersion)
        val invalid = listOf(
            entry().copy(versions = emptyList()), entry().copy(name = "@demo/phone@latest"),
            entry().copy(versions = listOf(version.copy(source = null))),
            entry().copy(versions = listOf(version.copy(install = MarketInstallTarget("phone@2.0.0")))),
            entry().copy(repository = MarketRepository(repo, "other")),
            entry().copy(webOnly = MarketWebOnly()),
            entry().copy(versions = listOf(version.copy(compatibility = MarketCompatibility(compatible = false)))),
            entry(origin = MarketVersionSource("npm")), entry(origin = source.copy(url = "https://example.org/Team/Plugins")),
            entry(origin = source.copy(commit = "main")), entry(origin = source.copy(commit = commit.drop(1))),
            entry(origin = source.copy(path = "../plugin")), entry(origin = source.copy(path = "plugins//phone")),
        )
        invalid.forEach { target ->
            flow.startMarket(target)
            flow.retry()
            assertBlocked()
        }
        assertEquals(0, engine.calls.size)
    }

    @Test fun `semver ignores build metadata and orders numeric prerelease components`() {
        fun newer(current: String, next: String) = MarketInstall.isUpdate(entry(next), installed.copy(version = current))
        assertTrue(newer("1.9.9", "1.10.0"))
        assertTrue(newer("2.0.0-rc.2", "2.0.0-rc.10"))
        assertTrue(newer("2.0.0-beta", "2.0.0-beta.1"))
        assertTrue(newer("2.0.0-4", "2.0.0-alpha"))
        assertTrue(newer("2.0.0-rc.1+dev", "2.0.0"))
        assertFalse(newer("2.0.0", "2.0.0-rc.1"))
        assertFalse(newer("2.0.0+old", "2.0.0+new"))
        assertFalse(newer("1.2.0", "1.1.9"))
        assertFalse(newer("1.2.0", "1.2.0"))
        listOf("", "v2.0.0", "2.0", "01.0.0", "2.0.0-01", "2.0.0+", "2.0.0-rc..1", "2.0.0 ").forEach {
            assertFalse(newer("0.1.0", it))
            assertFalse(newer(it, "3.0.0"))
        }
    }

    @Test fun `compatible fallback stays on the pinned source and keeps unknown versions`() {
        val other = "c".repeat(40)
        val current = MarketVersion("3.0.0", source = source,
            compatibility = MarketCompatibility(compatible = false))
        val compatible = MarketVersion("2.1.0", source = source, engines = mapOf("dsh" to ">=0.2.0"),
            compatibility = MarketCompatibility(compatible = true))
        val foreign = MarketVersion("2.9.0", source = source.copy(commit = other, path = "other"),
            compatibility = MarketCompatibility(compatible = true))
        val raw = MarketEntry(name, repository = MarketRepository(repo, path), defaultVersion = "3.0.0",
            versions = listOf(current, foreign, compatible))
        val chosen = MarketInstall.compatibleVersion(raw)!!
        assertEquals("2.1.0", chosen.version)
        val picked = MarketInstall.forVersion(raw, chosen)!!
        assertEquals("2.1.0", picked.installVersion?.version)
        assertEquals(null, MarketInstall.blocked(picked))

        // Null compatibility (not yet annotated) remains an install candidate and outranks older compatible ones.
        val unknown = MarketVersion("2.5.0", source = source)
        assertEquals("2.5.0", MarketInstall.compatibleVersion(raw.copy(versions = listOf(current, unknown, compatible)))?.version)
        // When every version is explicitly incompatible, no compatible candidate is invented.
        val none = raw.copy(versions = listOf(current))
        assertEquals(null, MarketInstall.compatibleVersion(none))
        assertEquals(null, MarketInstall.pin(raw, foreign.copy(source = source.copy(commit = "d".repeat(40), path = "other")))
            ?.takeIf { it.sameSource(MarketInstall.pin(raw)!!) })
    }

    @Test fun `an old or incomplete inspection cannot authorize a market install or a pasted pin`() {
        for (field in listOf("marketSpec", "name", "version", "kind", "repo", "spec", "bundle", "compatible", "overrides")) {
            inspect(JsonObject(preview - field))
            flow.startMarket(entry(), installed)
            assertBlocked()
        }
        inspect(JsonObject(preview - "marketSpec"))
        flow.start(spec)
        assertBlocked()
        assertEquals("market-engine-required", (flow.state.value as InstallFlow.State.Failed).error.code)
    }

    @Test fun `mismatched inspection or a failed audit cannot be forced`() {
        for ((key, value) in listOf(
            "marketSpec" to JsonPrimitive(spec.replace(commit, oldCommit)), "name" to JsonPrimitive("other"),
            "version" to JsonPrimitive("2.0.0+other"), "kind" to JsonPrimitive("file"), "repo" to JsonPrimitive("$repo-other"),
            "spec" to JsonPrimitive("$name@2.0.0"), "spec" to JsonPrimitive("file:/tmp/../other.tgz"),
            "bundle" to JsonPrimitive(false), "compatible" to JsonPrimitive(false),
            "error" to JsonObject(mapOf("code" to JsonPrimitive("incompatible-version"))),
            "error" to JsonObject(mapOf("code" to JsonPrimitive("inspection-failed"))),
        )) {
            inspect(JsonObject(preview + (key to value)))
            flow.startMarket(entry())
            assertBlocked()
        }
    }

    @Test fun `cancelled review and failed install never submit another install without a fresh inspection`() {
        inspect()
        flow.startMarket(entry())
        flow.cancel()
        flow.confirm()
        assertEquals(InstallFlow.State.Idle, flow.state.value)
        assertEquals(0, engine.count(ExtMethods.INSTALL))
        engine.on(ExtMethods.INSTALL, """{"result":{"application":"failed","restartRequired":false,"error":{"code":"incompatible-version"}}}""")
        flow.startMarket(entry())
        flow.confirm()
        val failed = flow.state.value as InstallFlow.State.Failed
        assertEquals("incompatible-version", failed.error.code)
        assertFalse(failed.canForce)
        flow.confirm(force = true)
        assertEquals(1, engine.count(ExtMethods.INSTALL))
        flow.retry()
        assertTrue(flow.state.value is InstallFlow.State.Confirm)
        assertEquals(3, engine.count(ExtMethods.INSPECT))
    }

    @Test fun `cached original input survives serialization and unknown sources cannot invoke npm update`() = runBlocking {
        val json = RpcJson.encodeToString(ExtList.serializer(), ExtList(listOf(installed)))
        val restored = RpcJson.decodeFromString(ExtList.serializer(), json).plugins.single()
        assertTrue(MarketInstall.isUpdate(entry(), restored))
        engine.on(ExtMethods.LIST, FakeExtEngine.list("""{"name":"$name","version":"1.0.0","source":{"spec":"$name"},
            "updatable":true,"update":{"version":"2.0.0"}}"""))
        val unknown = requireNotNull(store.refresh())
        assertEquals("unknown", unknown.plugins.single().source?.kind)
        assertTrue(unknown.updates.isEmpty())
        val failed = store.change(name) { update(name, "2.0.0") }
        assertEquals("source-mismatch", failed.error?.code)
        assertEquals(0, engine.count(ExtMethods.UPDATE))
    }
}
