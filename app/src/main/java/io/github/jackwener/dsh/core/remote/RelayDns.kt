package io.github.jackwener.dsh.core.remote

import okhttp3.Dns
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

enum class RelayAddress { Default, Fallback }

internal class RelayDns(
    private val timeoutMs: Long = 3_000,
    private val resolve: (String) -> List<InetAddress> = Dns.SYSTEM::lookup,
) : Dns {
    @Volatile var address = RelayAddress.Default
        private set

    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname != HOST) return resolve(hostname)

        // Leave time for the WebSocket handshake within the tunnel's 15 s deadline.
        val query = CompletableFuture.supplyAsync { resolve(hostname) }
        try {
            val addresses = query.get(timeoutMs, TimeUnit.MILLISECONDS)
            if (addresses.isNotEmpty()) return addresses
        } catch (e: ExecutionException) {
            if (e.cause !is UnknownHostException) throw IOException("Relay DNS failed", e.cause)
        } catch (_: TimeoutException) {
            query.cancel(false)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Relay lookup interrupted")
        }
        // Only the address changes. OkHttp keeps the original host for TLS and HTTP.
        address = RelayAddress.Fallback
        return listOf(InetAddress.getByName("38.60.227.232"))
    }

    companion object {
        const val HOST = "connect.sugardot.top"
    }
}
