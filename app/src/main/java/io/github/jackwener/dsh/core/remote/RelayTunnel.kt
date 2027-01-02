package io.github.jackwener.dsh.core.remote

import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// MINA owns its TCP socket. This one-use loopback adapter carries only SSH bytes.
internal class RelayTunnel(grant: String, endpoint: String = "wss://${RelayDns.HOST}/v1/phone") : WebSocketListener(), Closeable {
    private val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val port = listener.localPort
    private val banner = CountDownLatch(1)
    private val connected = CountDownLatch(1)
    private val dns = RelayDns()
    val address get() = dns.address
    @Volatile private var socket: Socket? = null
    @Volatile private var closed = false
    @Volatile private var reachedRelay = false
    private val request = Request.Builder().url(endpoint).header("Authorization", "Bearer $grant").build()
    @Volatile private var web: WebSocket? = null

    fun awaitHost() {
        val web = client.newBuilder().dns(dns).build().newWebSocket(request, this)
        this.web = web
        // Wait for the SSH server banner before connecting MINA.
        if (!banner.await(15, TimeUnit.SECONDS) || closed) {
            if (!reachedRelay) throw RemoteException(RemoteException.Kind.RelayNetwork, "Relay connection failed", relayAddress = address)
            throw RemoteException(RemoteException.Kind.Unreachable, "Relay offline", relayAddress = address)
        }
        thread(name = "relay-ssh", isDaemon = true) {
            try {
                val peer = listener.use { it.accept() }
                socket = peer
                connected.countDown()
                val input = peer.getInputStream()
                val buffer = ByteArray(32768)
                while (!closed) {
                    val n = input.read(buffer)
                    if (n < 0 || !web.send(buffer.toByteString(0, n))) break
                    while (!closed && web.queueSize() > 524288) Thread.sleep(10)
                }
            } catch (_: java.io.IOException) {
                // Closing either transport also closes the other.
            } finally { close() }
        }
    }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        reachedRelay = true
    }
    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        banner.countDown()
        if (!connected.await(10, TimeUnit.SECONDS)) return close()
        try { socket?.getOutputStream()?.write(bytes.toByteArray()) } catch (_: java.io.IOException) { close() }
    }
    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        if (response != null) reachedRelay = true
        close()
    }
    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = close()
    override fun close() {
        closed = true
        banner.countDown()
        connected.countDown()
        runCatching { listener.close() }
        runCatching { socket?.close() }
        web?.cancel()
    }
    companion object {
        private val client = OkHttpClient.Builder()
            .pingInterval(20, TimeUnit.SECONDS).followRedirects(false).build()
    }
}
