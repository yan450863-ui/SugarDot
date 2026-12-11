package io.github.jackwener.dsh.core.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingSystemPermissionsTest {
    @Test fun simultaneousRequestsShareOnlyTheCurrentCard() = runBlocking {
        val requests = PendingSystemPermissions()
        val response = CompletableDeferred<Boolean>()
        var shown = 0
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            requests.request("chat", "camera") { shown++; response.await() }
        }
        val duplicate = async(start = CoroutineStart.UNDISPATCHED) {
            requests.request("chat", "camera") { shown++; false }
        }
        assertTrue(requests.request("chat", "location") { shown++; true })
        assertTrue(requests.request("other", "camera") { shown++; true })
        assertEquals(3, shown)
        response.complete(true)
        assertTrue(first.await())
        assertTrue(duplicate.await())
        assertFalse(requests.request("chat", "camera") { shown++; false })
        assertEquals(4, shown)
    }

    @Test fun cancelledLeaderDoesNotReopenCardForWaiters() = runBlocking {
        val requests = PendingSystemPermissions()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            requests.request("chat", "camera") { CompletableDeferred<Boolean>().await() }
        }
        val duplicate = async(start = CoroutineStart.UNDISPATCHED) {
            requests.request("chat", "camera") { error("must share the first card") }
        }
        first.cancel()
        assertFalse(duplicate.await())
    }
}
