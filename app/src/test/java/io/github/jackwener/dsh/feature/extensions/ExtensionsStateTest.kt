package io.github.jackwener.dsh.feature.extensions

import com.sun.net.httpserver.HttpServer
import io.github.jackwener.dsh.core.extensions.ExtMethods
import io.github.jackwener.dsh.core.extensions.ExtensionsClient
import io.github.jackwener.dsh.core.extensions.FakeExtEngine
import io.github.jackwener.dsh.core.extensions.FormField
import io.github.jackwener.dsh.core.extensions.MarketCatalog
import io.github.jackwener.dsh.core.extensions.eventually
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ExtensionsStateTest {
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val engine = FakeExtEngine()
    private val client = ExtensionsClient(engine)

    @After fun tearDown() = scope.cancel()

    // ---- settings form ----

    private val configGet = """{"entryId":"e1","rowId":"web-search-bing","schema":{"type":"object","properties":{
        "engine":{"anyOf":[{"anyOf":[{"const":"bing"},{"const":"anysearch"}]},{"${'$'}ref":"#/${'$'}defs/loaderExpression"}]},
        "limit":{"type":"integer","minimum":1},"proxy":{"type":"object","properties":{"host":{"type":"string"}}}}},
        "value":{"engine":"bing"},"overridden":[]}"""

    @Test fun `the form loads from the projected schema and saves each change once, after a pause`() = runBlocking {
        engine.on(ExtMethods.CONFIG_GET, configGet)
        engine.on(ExtMethods.CONFIG_SET, """{"ok":true}""")
        val ed = ConfigEditor(client, scope, "e1", "zh-CN", debounceMs = 40)
        ed.load()
        eventually { !ed.state.value.loading }
        assertEquals(listOf("engine", "limit", "proxy"), ed.state.value.fields.map { it.title })
        assertEquals(listOf("bing", "anysearch"), (ed.state.value.fields[0] as FormField.Text).options)
        ed.set(listOf("limit"), JsonPrimitive(5))
        ed.set(listOf("proxy", "host"), JsonPrimitive("h"))
        eventually { ed.state.value.saved }
        assertEquals(1, engine.count(ExtMethods.CONFIG_SET))
        assertEquals("""{"engine":"bing","limit":5,"proxy":{"host":"h"}}""", engine.last(ExtMethods.CONFIG_SET)["value"].toString())
        assertEquals(JsonPrimitive("e1"), engine.last(ExtMethods.CONFIG_SET)["entryId"])
    }

    @Test fun `a row without Config (dsh-engramory, #88) gets a form from its patch config`() = runBlocking {
        engine.on(ExtMethods.CONFIG_GET, """{"entryId":"e3","rowId":"engramory","schema":null,"value":{"indexName":"MEMORY.md","maxLines":200,"maxBytes":25600}}""")
        engine.on(ExtMethods.CONFIG_SET, """{"ok":true}""")
        val ed = ConfigEditor(client, scope, "e3", "zh-CN", debounceMs = 0)
        ed.load()
        eventually { !ed.state.value.loading }
        val f = ed.state.value.fields
        assertTrue(ed.state.value.inferred)
        assertEquals(listOf("indexName", "maxLines", "maxBytes", ""), f.map { it.title })
        assertTrue(f[1] is FormField.Number && (f[1] as FormField.Number).integer)
        assertTrue(f.last() is FormField.Raw)
        // Adding a key the patch does not set (README: companion) through the JSON editor: the form follows it.
        ed.set(emptyList(), kotlinx.serialization.json.Json.parseToJsonElement("""{"indexName":"MEMORY.md","maxLines":300,"maxBytes":25600,"companion":true}"""))
        eventually { ed.state.value.saved }
        assertTrue(ed.state.value.fields.any { it is FormField.Toggle && it.title == "companion" })
        assertEquals(1, ed.state.value.revision)
        assertEquals("""{"indexName":"MEMORY.md","maxLines":300,"maxBytes":25600,"companion":true}""", engine.last(ExtMethods.CONFIG_SET)["value"].toString())
    }

    @Test fun `validation errors land under their field`() = runBlocking {
        engine.on(ExtMethods.CONFIG_GET, configGet)
        engine.on(ExtMethods.CONFIG_SET, """{"ok":false,"errors":[{"path":"limit","message":"expected a number >= 1"},{"path":"","message":"bad"}]}""")
        val ed = ConfigEditor(client, scope, "e1", "en", debounceMs = 0)
        ed.load()
        eventually { !ed.state.value.loading }
        ed.set(listOf("limit"), JsonPrimitive(0))
        eventually { ed.state.value.errors.isNotEmpty() }
        assertEquals("expected a number >= 1", ed.state.value.errors["limit"])
        assertEquals("bad", ed.state.value.errors[""])
        assertFalse(ed.state.value.saved)
        // Editing the field clears its error until the next save answers.
        ed.invalid(listOf("limit"), "x")
        assertEquals("x", ed.state.value.errors["limit"])
    }

    @Test fun `a row the app manages is shown locked, a row without Config only offers its JSON`() = runBlocking {
        engine.on(ExtMethods.CONFIG_GET, configGet.replace("\"overridden\":[]", "\"overridden\":[\"*\"],\"managedByApp\":true"))
        val ed = ConfigEditor(client, scope, "e1", "en")
        ed.load()
        eventually { !ed.state.value.loading }
        assertTrue(ed.state.value.fields.all { it.locked })
        engine.on(ExtMethods.CONFIG_GET, """{"entryId":"e2","schema":null,"value":{}}""")
        val ed2 = ConfigEditor(client, scope, "e2", "en")
        ed2.load()
        eventually { !ed2.state.value.loading }
        assertEquals(listOf<List<String>>(emptyList()), ed2.state.value.fields.map { it.path })
        assertTrue(ed2.state.value.inferred)
        assertEquals(null, ed2.state.value.loadError)
        assertEquals("a.b", ConfigEditor.normalizePath("/a/b"))
        assertEquals("a.b", ConfigEditor.normalizePath("$.a.b"))
    }

    // ---- skills ----

    @Test fun `skill import ticks valid ones and asks overwrite or skip for existing names`() = runBlocking {
        engine.on(ExtMethods.SKILLS_PREVIEW, """{"previewId":"p1","skills":[
            {"name":"pdf","description":"PDF","path":"pdf/SKILL.md","files":3,"scripts":["py"],"valid":true,"exists":false},
            {"name":"git","description":"Git","path":"git/SKILL.md","files":1,"scripts":[],"valid":true,"exists":true},
            {"name":"broken","path":"b/SKILL.md","valid":false,"problem":"description","exists":false}]}""")
        engine.on(ExtMethods.SKILLS_IMPORT, """{"imported":["pdf","git"],"skipped":[]}""")
        engine.on(ExtMethods.SKILLS_LIST, """{"skills":[{"name":"pdf","description":"PDF","source":"imported","enabled":true,"removable":true},
            {"name":"badge","source":"builtin","enabled":true,"removable":false},{"name":"old","source":"imported","enabled":false,"removable":true}]}""")
        val s = SkillsState(client, scope)
        s.preview("https://github.com/anthropics/skills")
        eventually { s.import.value?.preview != null }
        var i = s.import.value!!
        assertEquals(setOf("pdf", "git"), i.selected)
        assertEquals(listOf("pdf"), s.chosen(i))
        s.setOverwrite("git", true)
        i = s.import.value!!
        assertEquals(listOf("pdf", "git"), s.chosen(i))
        s.confirm()
        eventually { s.import.value?.done != null }
        val p = engine.last(ExtMethods.SKILLS_IMPORT)
        assertEquals("""["pdf","git"]""", p["names"].toString())
        assertEquals("""["git"]""", p["overwrite"].toString())
        eventually { s.skills.value != null }
        val list = s.skills.value!!
        assertEquals(listOf(true, false, true), list.map { it.editable })
        assertEquals("imported", list[0].origin)
    }

    @Test fun `a preview that fails explains why`() = runBlocking {
        engine.on(ExtMethods.SKILLS_PREVIEW, """{"error":{"code":"bad-archive","message":"文件里找不到 SKILL.md"}}""")
        val s = SkillsState(client, scope)
        s.preview("/x.zip")
        eventually { s.import.value?.error != null }
        assertEquals("bad-archive", s.import.value!!.error!!.code)
    }

    @Test fun `skill catalog failure ends loading and retry shows the installed skills`() = runBlocking {
        engine.on(ExtMethods.SKILLS_LIST, """{"error":{"code":"error","message":"The catalog is unavailable"}}""")
        val s = SkillsState(client, scope)
        s.load()
        eventually { !s.loading.value && s.error.value != null }
        assertEquals(null, s.skills.value)
        assertEquals("The catalog is unavailable", s.error.value!!.message)

        engine.on(ExtMethods.SKILLS_LIST, """{"skills":[{"name":"pdf","source":"imported"}]}""")
        s.load()
        eventually { !s.loading.value && s.skills.value != null }
        assertEquals("pdf", s.skills.value!!.single().name)
        assertEquals(null, s.error.value)
    }

    // ---- market ----

    @Test fun `discover can search cached results before refresh and preserves them on failure`() = runBlocking {
        val releaseRefresh = CountDownLatch(1)
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/index.json") { exchange ->
            exchange.use {
                if (requests.incrementAndGet() == 1) {
                    val bytes = index("dsh-example", "dsh-utilities").toByteArray()
                    it.sendResponseHeaders(200, bytes.size.toLong())
                    it.responseBody.write(bytes)
                } else {
                    releaseRefresh.await(5, TimeUnit.SECONDS)
                    it.sendResponseHeaders(503, -1)
                }
            }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/index.json"
            marketSettings.writeText("""{"marketIndexes":["$url"]}""")
            catalog(1_000_000).refresh(url)
            val m = MarketState(catalog(2_000_000), client, scope)
            m.open()
            eventually { m.state.value.loading && m.state.value.entries.size == 2 && requests.get() == 2 }
            assertEquals(listOf(url to "dsh-example", url to "dsh-utilities"), m.state.value.entries.map { it.first to it.second.name })
            m.query("utilities")
            eventually { m.state.value.entries.map { it.second.name } == listOf("dsh-utilities") }
            assertTrue(m.state.value.loading)

            releaseRefresh.countDown()
            eventually { !m.state.value.loading && m.state.value.errors.containsKey(url) }
            assertEquals("index-unreachable", m.state.value.errors[url]?.code)
            assertEquals(listOf("dsh-utilities"), m.state.value.entries.map { it.second.name })
            assertTrue(engine.calls.isEmpty())
        } finally {
            releaseRefresh.countDown()
            server.stop(0)
        }
    }

    @Test fun `editing indexes writes the whole list`() = runBlocking {
        marketSettings.writeText("""{"marketIndexes":[]}""")
        engine.on(ExtMethods.MARKET_SET_INDEXES, """{"indexes":[]}""")
        val m = MarketState(catalog(1_000_000), client, scope)
        assertEquals(null, m.setIndexes(listOf(" https://a/index.json ", "https://a/index.json", "")))
        assertEquals("""["https://a/index.json"]""", engine.last(ExtMethods.MARKET_SET_INDEXES)["urls"].toString())
        eventually { m.state.value.initialized && !m.state.value.loading }
        assertTrue(m.state.value.indexes.isEmpty())
        assertEquals(1, engine.calls.size)
    }

    private val marketSettings get() = File(tmp.root, "extensions-state.json")

    private fun catalog(now: Long) = MarketCatalog(marketSettings, File(tmp.root, "market-indexes"), { index().byteInputStream() }, { now })

    private fun index(vararg names: String): String {
        val entries = names.joinToString(",") { name ->
            """{"name":"$name","versions":[{"version":"1.0.0","publishTimestamp":1,"source":{"type":"npm"}}]}"""
        }
        return """{"format":1,"title":"Catalog","plugins":[$entries]}"""
    }
}
