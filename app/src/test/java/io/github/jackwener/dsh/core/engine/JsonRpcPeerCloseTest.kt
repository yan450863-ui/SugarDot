package io.github.jackwener.dsh.core.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Test

class JsonRpcPeerCloseTest {
    private suspend fun closedCode(peer: JsonRpcPeer): Int = try {
        peer.request("ping")
        error("unexpected response")
    } catch (error: JsonRpcException) {
        error.code
    }

    @Test fun lateRequestIsRejectedEvenIfOutputStillAcceptsWrites() = runBlocking {
        val out = ByteArrayOutputStream()
        val peer = JsonRpcPeer("test", ByteArrayInputStream(byteArrayOf()), out, this, { _, _ -> JsonNull }, { _, _ -> }, {})
        peer.start()
        withTimeout(5000) {
            peer.closed.await()
            assertEquals(-32000, closedCode(peer))
            assertEquals(0, out.size())
        }
    }

    @Test fun eofFailsInFlightAndLateRequestsBeforeLastNotificationFinishes() = runBlocking {
        val input = PipedInputStream()
        val source = PipedOutputStream(input)
        val written = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val out = object : ByteArrayOutputStream() {
            override fun flush() { written.complete(Unit) }
        }
        val peer = JsonRpcPeer("test", input, out, this, { _, _ -> JsonNull }, { _, _ -> release.await() }, {})
        peer.start()
        try {
            withTimeout(5000) {
                val pending = async { closedCode(peer) }
                written.await()
                source.write("{\"method\":\"last\"}\n".toByteArray())
                source.close()
                assertEquals(-32000, pending.await())
                assertEquals(-32000, closedCode(peer))
            }
        } finally {
            release.complete(Unit)
            source.close()
        }
    }
}
