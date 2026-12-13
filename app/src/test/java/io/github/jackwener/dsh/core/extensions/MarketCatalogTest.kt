package io.github.jackwener.dsh.core.extensions

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference

class MarketCatalogTest {
    @get:Rule val tmp = TemporaryFolder()

    private val settings get() = File(tmp.root, "extensions-state.json")
    private val directory get() = File(tmp.root, "market-indexes")
    private var time = 1_000_000L

    private val desk = MarketIndex.DEFAULT_URL

    private fun market(server: CatalogServer? = null) = MarketCatalog(settings, directory, { index("dsh-seed").byteInputStream() }, { time }) { target ->
        assertEquals(desk, target.toString())
        URL(checkNotNull(server).url).openConnection() as HttpURLConnection
    }

    @Test fun `former defaults and custom settings stay archived and never supply a request`() = runBlocking {
        val market = market()
        val custom = "https://host.test/index.json"
        val former = "https://cdn.jsdelivr.net/gh/jackwener/DSH-Android@main/plugins/index.json"
        assertEquals(listOf(desk), market.sources())
        for (raw in listOf("""{"marketIndexes":["$custom","$former","$desk"]}""", """{"marketIndexes":[]}""", "{")) {
            settings.writeText(raw)
            assertEquals(listOf(desk), market().sources())
            assertEquals(raw, settings.readText())
        }
        for (url in listOf(custom, former, "$desk?other=1")) {
            assertNull(market.local(url))
            assertTrue(runCatching { market.refresh(url, force = true) }.exceptionOrNull() is IOException)
        }
    }

    @Test fun `a fresh install can browse the default seed before network access`() = runBlocking {
        val market = market()
        assertEquals("dsh-seed", market.local(MarketIndex.DEFAULT_URL)?.plugins?.single()?.name)
        assertNull(market.local("https://unvisited.test/index.json"))
    }

    @Test fun `manual refresh revalidates a persisted catalog with ETag and retains body on 304`() = runBlocking {
        CatalogServer().use { server ->
            val first = market(server)
            assertEquals("dsh-seed", first.local(desk)?.plugins?.single()?.name)
            assertEquals("dsh-first", first.refresh(desk).plugins.single().name)
            assertEquals(listOf<String?>(null), server.ifNoneMatches)

            val reopened = market(server)
            assertEquals("dsh-first", reopened.local(desk)?.plugins?.single()?.name)
            assertEquals("dsh-first", reopened.refresh(desk).plugins.single().name)
            assertEquals(listOf<String?>(null), server.ifNoneMatches)

            time += 1_000
            assertEquals("dsh-first", reopened.refresh(desk, force = true).plugins.single().name)
            assertEquals(listOf(null, "\"first\""), server.ifNoneMatches)
            assertEquals("dsh-first", market().local(desk)?.plugins?.single()?.name)

            time += 11 * 60 * 1_000L
            server.reply.set(Reply(index("dsh-latest"), "\"latest\""))
            assertEquals("dsh-latest", market(server).refresh(desk).plugins.single().name)
            assertEquals(listOf(null, "\"first\"", "\"first\""), server.ifNoneMatches)
            assertEquals("dsh-latest", market().local(desk)?.plugins?.single()?.name)
        }
    }

    @Test fun `failed or malformed refresh preserves the last successful catalog on disk`() = runBlocking {
        CatalogServer().use { server ->
            val market = market(server)
            market.refresh(desk)
            server.reply.set(Reply("{}", "\"bad\""))
            assertTrue(runCatching { market.refresh(desk, force = true) }.exceptionOrNull() is MarketIndex.InvalidIndex)
            assertEquals("dsh-first", market.local(desk)?.plugins?.single()?.name)

            server.reply.set(Reply("", null, status = 503))
            assertTrue(runCatching { market.refresh(desk, force = true) }.exceptionOrNull() is IOException)
            assertEquals("dsh-first", market().local(desk)?.plugins?.single()?.name)
            assertEquals(listOf(null, "\"first\"", "\"first\""), server.ifNoneMatches)
        }
    }

    private data class Reply(val body: String, val etag: String?, val status: Int = 200)

    private inner class CatalogServer : AutoCloseable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${server.address.port}/index.json"
        val reply = AtomicReference(Reply(index("dsh-first"), "\"first\""))
        val ifNoneMatches = Collections.synchronizedList(mutableListOf<String?>())

        init {
            server.createContext("/index.json") { exchange ->
                exchange.use {
                    val condition = it.requestHeaders.getFirst("If-None-Match")
                    ifNoneMatches += condition
                    val current = reply.get()
                    current.etag?.let { tag -> it.responseHeaders.add("ETag", tag) }
                    if (current.status == 200 && condition != null && condition == current.etag) {
                        it.sendResponseHeaders(304, -1)
                    } else {
                        val body = current.body.toByteArray()
                        it.sendResponseHeaders(current.status, body.size.toLong())
                        it.responseBody.use { output -> output.write(body) }
                    }
                }
            }
            server.start()
        }

        override fun close() = server.stop(0)
    }

    private fun index(name: String) = """
        {"format":1,"title":"Test catalog","plugins":[{"name":"$name","versions":[
          {"version":"1.0.0","publishTimestamp":1,"source":{"type":"npm"},"engines":{"dsh":"*"}}]}]}
    """.trimIndent()
}
