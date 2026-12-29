package io.github.jackwener.dsh.core.remote

import com.sun.net.httpserver.HttpServer
import io.github.jackwener.dsh.feature.settings.primaryAction
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DshWebTest {
    private val ticket = "a".repeat(43)
    private val empty = buildJsonObject {}
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun inviteStripsAllLoginMaterialAndAcceptsIpv6() {
        val root = "http://[2001:db8::8]:4321/dsh/"
        val link = checkNotNull(WebInvite.parse(root + "?token=" + ticket))
        assertEquals(root, link.root.toString())
        assertFalse(link.toString().contains(ticket))
        assertFalse(link.qr)
        assertTrue(checkNotNull(WebInvite.parse("https://example.test/?login=qr#" + ticket)).qr)
        for (bad in listOf("ssh://example.test/", "https://user@example.test/", "https://example.test/bad%2fpath/",
            "https://example.test/no-slash", "https://example.test/%00/")) assertNull(WebInvite.parse(bad + "?token=" + ticket))
        for (bad in listOf("token=short", "login=qr", "token=$ticket&token=$ticket", "login=qr#$ticket#x", "token=$ticket#x"))
            assertNull(WebInvite.parse(root + "?" + bad))
    }

    @Test fun hostIsNotAnSshOrPeerTargetAndToggleFollowsSelection() {
        val host = RemoteHost("w", "label", "example.test", 443, "", shareApiKey = false,
            kind = RemoteKind.DshWeb, webRoot = "https://example.test/")
        assertTrue(host.workspaceHost)
        assertFalse(host.desktopBridge || host.canRestoreDsh())
        assertNull(host.primaryAction(RemoteState.Idle, host.id))
        val connected = RemoteState.Connected("", desktop = true, web = true)
        assertNull(host.primaryAction(connected, "other"))
        assertNotNull(host.primaryAction(connected, host.id))
        assertNotNull(host.primaryAction(RemoteState.Connecting, host.id))
    }

    @Test fun readOnlyHistoryProtectsPagingEvenWithoutText() {
        val page = webHistory(obj("""{"hasMore":true,"records":[
          {"event":{"seq":15,"type":"assistant/message","surfaceOp":{},"data":{"message":{"content":[{"type":"text","text":"skip"}]}}}},
          {"event":{"seq":16,"type":"user/message","data":{"source":{"kind":"plugin"},"content":[{"type":"text","text":"hidden"}]}}}]}"""), false, 16)
        assertTrue(page.messages.isEmpty() && page.more)
        assertEquals(15L, page.webBefore)
        val older = webHistory(obj("""{"hasMore":false,"records":[
          {"event":{"seq":0,"type":"user/message","data":{"source":{"kind":"user"},"content":[{"type":"text","text":"hello"}]}}},
          {"event":{"seq":1,"type":"assistant/message","data":{"message":{"content":[{"type":"text","text":"world"}]}}}}]}"""), false, 16)
        val merged = page.mergePage(older, true)
        assertEquals(listOf("hello", "world"), merged.messages.map { it.text })
        assertFalse(merged.more)
    }

    private inner class Fixture : AutoCloseable {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val origin = "http://127.0.0.1:" + server.address.port
        val root = "$origin/prefix/"
        val logins = AtomicInteger()
        val prompts = AtomicInteger()
        val stops = AtomicInteger()
        @Volatile var running = false
        @Volatile var loginFailure = 0
        @Volatile var expired = false
        @Volatile var mismatch = false
        @Volatile var failPrompt = false
        @Volatile var invalid = false
        fun invite(qr: Boolean = false) = checkNotNull(WebInvite.parse(root + (if (qr) "?login=qr#" else "?token=") + ticket))
        override fun close() { server.stop(0) }
        init {
            server.createContext("/") { exchange ->
                val path = exchange.requestURI.path
                val body = exchange.requestBody.bufferedReader().readText()
                val headers = exchange.requestHeaders
                fun reply(status: Int, text: String = "") {
                    val bytes = text.toByteArray()
                    exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1L else bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                    exchange.close()
                }
                try {
                    check(headers.getFirst("Origin") == origin)
                    if (path == "/prefix/") {
                        logins.incrementAndGet()
                        val qr = exchange.requestURI.query == "login=qr"
                        if (qr) check(exchange.requestMethod == "POST" && body == ticket && headers.getFirst("Content-Type").startsWith("text/plain"))
                        else check(exchange.requestMethod == "GET" && exchange.requestURI.query == "token=$ticket")
                        if (loginFailure != 0) {
                            exchange.responseHeaders.add("Retry-After", "0")
                            reply(loginFailure)
                        } else {
                            exchange.responseHeaders.add("Set-Cookie", "sid=local; HttpOnly; Path=/prefix/")
                            exchange.responseHeaders.add("Location", "/not-followed")
                            reply(if (qr) 204 else 303)
                        }
                    } else if (expired) reply(401)
                    else {
                        check(exchange.requestMethod == "POST" && headers.getFirst("Cookie") == "sid=local")
                        check(headers.getFirst("Content-Type").startsWith("application/" + "json"))
                        val envelope = obj(body)
                        val method = path.substringAfter("/prefix/api/session/")
                        check(envelope["method"] == JsonPrimitive("session/$method") && envelope["type"] == JsonPrimitive("client-request"))
                        val args = envelope.getValue("payload").jsonObject.getValue("args").jsonObject
                        val input = args.getValue(if (method == "list") "_request" else "request").jsonObject
                        val value = when (method) {
                            "list" -> """{"items":[{"sessionId":"s","running":$running,"projections":{"values":{"title":"my chat"}}},{"sessionId":"x","origin":"subagent"},{"sessionId":"y","archived":true}]}"""
                            "prompt" -> {
                                prompts.incrementAndGet()
                                check(input == obj("""{"sessionId":"s","requestId":"test-id","mode":"queue","content":[{"type":"text","text":"/demo"}]}"""))
                                """{"accepted":true}"""
                            }
                            "cancel" -> { check(input == obj("""{"sessionId":"s"}""")); stops.incrementAndGet(); """{"accepted":true}""" }
                            else -> error("unexpected method")
                        }
                        if (method == "prompt" && failPrompt) {
                            exchange.responseHeaders.add("Retry-After", "0")
                            reply(503)
                        } else {
                            val id = if (mismatch) JsonPrimitive("bad") else envelope["rpcId"]
                            reply(200, """{"type":"server-response","rpcId":$id,"result":{"ok":true,"value":$value}}""")
                        }
                    }
                } catch (_: Exception) { invalid = true; runCatching { reply(500) } }
            }
            server.start()
        }
    }

    @Test fun tokenCookieScopeRestoreAndExpiry() = runBlocking {
        Fixture().use { f ->
            val client = DshWeb.pair(f.invite())
            val saved = client.storedLogin()
            client.close()
            assertFalse(saved.contains(ticket))
            assertEquals("offline", (runCatching { client.list() }.exceptionOrNull() as DesktopFailure).reason)
            assertTrue(runCatching { DshWeb.restore(f.root + "other/", saved) }.isFailure)
            val restored = DshWeb.restore(f.root, saved)
            try {
                assertEquals("my chat", restored.list().single().title)
                f.mismatch = true
                assertTrue(runCatching { restored.list() }.exceptionOrNull() is java.io.IOException)
                f.expired = true
                assertEquals("locked", (runCatching { restored.list() }.exceptionOrNull() as DesktopFailure).reason)
                assertFalse(f.invalid)
            } finally { restored.close() }
        }
    }

    @Test fun qrExchangeAndNoRetryOnExpiryOrServiceFailure() = runBlocking {
        Fixture().use { f ->
            DshWeb.pair(f.invite(true)).close()
            f.loginFailure = 410
            assertEquals("locked", (runCatching { DshWeb.pair(f.invite(true)) }.exceptionOrNull() as DesktopFailure).reason)
            f.loginFailure = 503
            assertTrue(runCatching { DshWeb.pair(f.invite(true)) }.isFailure)
            assertEquals(3, f.logins.get())
            assertFalse(f.invalid)
        }
    }

    @Test fun sendAndCancelAreExplicitAndNeverRetried() = runBlocking {
        Fixture().use { f ->
            val client = DshWeb.pair(f.invite())
            val input = obj("""{"text":"/demo","requestId":"test-id"}""")
            try {
                assertTrue(client.dispatch("send", "s", input).accepted)
                f.running = true
                assertEquals("busy", (runCatching { client.dispatch("send", "s", input) }.exceptionOrNull() as DesktopFailure).reason)
                assertTrue(client.dispatch("interrupt", "s", empty).accepted)
                f.running = false
                assertFalse(client.dispatch("interrupt", "s", empty).accepted)
                assertEquals(1, f.stops.get())
                f.failPrompt = true
                assertTrue(runCatching { client.dispatch("send", "s", input) }.isFailure)
                assertEquals(2, f.prompts.get())
                assertFalse(f.invalid)
            } finally { client.close() }
        }
    }
}
