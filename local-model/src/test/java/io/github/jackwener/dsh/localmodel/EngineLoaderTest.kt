package io.github.jackwener.dsh.localmodel

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class EngineLoaderTest {
    @Test fun validatesTheReportedContextAfterHealthBecomesReady() = runBlocking {
        var checkingContext = false
        TestServer { exchange ->
            assertEquals("Bearer local-test", exchange.requestHeaders.getFirst("Authorization"))
            exchange.respond(200, if (exchange.requestURI.path == "/props") "262144" else "{}")
        }.use { server ->
            server.loader.awaitReady(server.origin, "local-test", { true }, String::toInt, { checkingContext = true }, 3000)
        }
        assertTrue(checkingContext)
    }

    @Test fun rejectsAWindowThatWasReducedByTheEngine() = runBlocking {
        TestServer { exchange -> exchange.respond(200, "32768") }.use { server ->
            val failure = runCatching {
                server.loader.awaitReady(server.origin, "local-test", { true }, String::toInt, {}, 3000)
            }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertTrue(failure?.message.orEmpty().contains("32768"))
        }
    }

    @Test fun deadlineCoversANeverReadyHealthEndpoint() = runBlocking {
        TestServer { exchange -> exchange.respond(503, "{}") }.use { server ->
            val failure = runCatching {
                withTimeout(5000) {
                    server.loader.awaitReady(server.origin, "local-test", { true }, String::toInt, {}, 700)
                }
            }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertTrue(failure?.message.orEmpty().contains("超时"))
        }
    }

    @Test fun deadlineAlsoCoversAnUnfinishedPropsResponseBody() = runBlocking {
        val release = CountDownLatch(1)
        TestServer { exchange ->
            if (exchange.requestURI.path == "/health") exchange.respond(200, "{}")
            else {
                exchange.sendResponseHeaders(200, 100)
                exchange.responseBody.write("2".toByteArray())
                exchange.responseBody.flush()
                release.await(5, TimeUnit.SECONDS)
            }
        }.use { server ->
            try {
                val failure = runCatching {
                    withTimeout(5000) {
                        server.loader.awaitReady(server.origin, "local-test", { true }, String::toInt, {}, 700)
                    }
                }.exceptionOrNull()
                assertTrue(failure is IllegalStateException)
                assertTrue(failure?.message.orEmpty().contains("超时"))
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun userCancellationInterruptsAStalledRequest() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        TestServer {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
        }.use { server ->
            try {
                val loading = launch {
                    server.loader.awaitReady(server.origin, "local-test", { true }, String::toInt, {})
                }
                assertTrue(withContext(Dispatchers.IO) { entered.await(3, TimeUnit.SECONDS) })
                withTimeout(1000) { loading.cancelAndJoin() }
                assertTrue(loading.isCancelled)
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun detectsAnExitedEngineWithoutWaitingForTheDeadline() = runBlocking {
        TestServer { exchange -> exchange.respond(503, "{}") }.use { server ->
            val failure = runCatching {
                server.loader.awaitReady(server.origin, "local-test", { false }, String::toInt, {})
            }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertTrue(failure?.message.orEmpty().contains("退出"))
        }
    }

    private class TestServer(respond: (HttpExchange) -> Unit) : AutoCloseable {
        private val executor = Executors.newFixedThreadPool(2)
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            this.executor = this@TestServer.executor
            createContext("/") { exchange -> exchange.use(respond) }
            start()
        }
        private val client = OkHttpClient()
        val loader = EngineLoader(client)
        val origin = "http://127.0.0.1:${server.address.port}"

        override fun close() {
            server.stop(0)
            executor.shutdownNow()
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
        }
    }

    private fun HttpExchange.respond(code: Int, text: String) {
        val bytes = text.toByteArray()
        sendResponseHeaders(code, bytes.size.toLong())
        responseBody.write(bytes)
    }
}
