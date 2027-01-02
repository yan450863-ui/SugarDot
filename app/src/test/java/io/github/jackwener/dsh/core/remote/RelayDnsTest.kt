package io.github.jackwener.dsh.core.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch

class RelayDnsTest {
    @Test fun keepsSystemAddressesWhenAvailable() {
        val addresses = listOf(InetAddress.getByName("::1"), InetAddress.getByName("127.0.0.1"))
        val dns = RelayDns { addresses }
        assertSame(addresses, dns.lookup(RelayDns.HOST))
        assertEquals(RelayAddress.Default, dns.address)
    }

    @Test fun onlyTheRelayGetsAFallback() {
        val dns = RelayDns { throw UnknownHostException(it) }
        assertEquals("38.60.227.232", dns.lookup(RelayDns.HOST).single().hostAddress)
        assertEquals(RelayAddress.Fallback, dns.address)
        assertEquals(RelayAddress.Default, RelayDns().address)
        assertThrows(UnknownHostException::class.java) { dns.lookup("proxy.example") }
    }

    @Test(timeout = 2_000) fun stalledLookupLeavesTimeForHandshake() {
        val release = CountDownLatch(1)
        val dns = RelayDns(timeoutMs = 30) {
            release.await()
            listOf(InetAddress.getLoopbackAddress())
        }
        try {
            assertEquals("38.60.227.232", dns.lookup(RelayDns.HOST).single().hostAddress)
            assertEquals(RelayAddress.Fallback, dns.address)
        } finally {
            release.countDown()
        }
    }
}
