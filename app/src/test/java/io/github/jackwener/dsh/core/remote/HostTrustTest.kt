package io.github.jackwener.dsh.core.remote

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class HostTrustTest {
    private val host = Json.decodeFromString<RemoteHost>("""{"id":"a","name":"desktop","host":"localhost","user":"test"}""")

    @Test fun oldHostsDefaultToTrustedAndStaySeparate() {
        val other = host.copy(id = "b")
        assertTrue(host.coopTrusted)
        assertNotEquals(host.peerScope("one"), other.peerScope("one"))
        assertTrue(listOf(host, other).withCoopTrust("a", false).last().coopTrusted)
    }

    @Test fun rescanKeepsTrustAndIdentityWhenAddressAndGroupChange() {
        val first = RemotePairing("192.168.1.2", 2222, "sugardot", "first", "temporary")
        val old = first.pairedHost("a", "phone", "key", null).copy(deviceGroup = "old", coopTrusted = false)
        val again = RemotePairing("192.168.1.3", 2222, "sugardot", "first", "other")
            .pairedHost("a", "phone", "key", old).copy(deviceGroup = "new")
        assertFalse(again.coopTrusted)
        assertEquals(old.peerIdentity, again.peerIdentity)
        assertTrue(old.matchesSelection("a", listOf(old.copy(coopTrusted = true))))
    }

    @Test fun onlyMessageBodiesAreRestored() = runBlocking {
        for (key in listOf("rows", "messages")) {
            val response = Json.parseToJsonElement("""{"$key":[{"text":"test_id","task":"test_id","state":"in_progress"}],"cursor":4}""").jsonObject
            val original = "quote \"\nline"
            val result = response.restorePeerText { assertEquals("test_id", it); original }
            val row = Json.parseToJsonElement(result.toString()).jsonObject.getValue(key).jsonArray.single().jsonObject
            assertEquals(JsonPrimitive(original), row["text"])
            assertEquals(JsonPrimitive("test_id"), row["task"])
            assertEquals(JsonPrimitive("in_progress"), row["state"])
            assertEquals(response["cursor"], result["cursor"])
        }
    }

    @Test fun oneSwitchForEveryServiceAndANewScopePerUntrustedLink() {
        val a = host.copy(deviceGroup = "desktop")
        val b = a.copy(id = "b", hostKeyFingerprint = "second")
        val c = a.copy(id = "c", deviceGroup = "other")
        assertEquals(a.peerScope("one"), b.peerScope("two"))
        val off = listOf(a, b, c).withCoopTrust("b", false)
        assertEquals(listOf(false, false, true), off.map { it.coopTrusted })
        assertNotEquals(off[0].peerScope("one"), off[0].peerScope("two"))
        assertNotEquals(a.peerScope("one"), off[0].peerScope("one"))
        assertEquals(listOf(a, b, c), off.withCoopTrust("a", true))
    }
}
