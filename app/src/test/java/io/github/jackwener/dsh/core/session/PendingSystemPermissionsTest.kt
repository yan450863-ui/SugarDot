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

    @Test fun presetChangeRejectsOnlyThisChatsWaitersAndAllowsAFreshRequest() = runBlocking {
        val requests = PendingSystemPermissions()
        lateinit var oldCard: CompletableDeferred<Boolean>
        lateinit var otherCard: CompletableDeferred<Boolean>
        fun ask(chat: String, permission: String, shown: (CompletableDeferred<Boolean>) -> Unit) =
            async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { requests.request(chat, permission) { card -> shown(card); card.await() } }
            }
        val first = ask("chat", "camera") { oldCard = it }
        val duplicate = ask("chat", "camera") { error("must share the first card") }
        val location = ask("chat", "location") {}
        val other = ask("other", "camera") { otherCard = it }

        requests.revoke("chat")
        assertFalse(oldCard.complete(true))
        assertTrue(requests.request("chat", "camera") { true })
        assertTrue(otherCard.complete(true))
        for (request in listOf(first, duplicate, location)) {
            assertTrue(request.await().exceptionOrNull() is PermissionPresetChanged)
        }
        assertTrue(other.await().getOrThrow())
    }

    @Test fun lateGrantCannotOverrideRevocationOrRemoveTheNewCard() = runBlocking {
        val requests = PendingSystemPermissions()
        val late = CompletableDeferred<Boolean>()
        val old = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { requests.request("chat", "camera") { late.await() } }
        }
        requests.revoke("chat")
        val fresh = async(start = CoroutineStart.UNDISPATCHED) {
            requests.request("chat", "camera") { it.await() }
        }
        late.complete(true)
        assertTrue(old.await().exceptionOrNull() is PermissionPresetChanged)
        val duplicate = async(start = CoroutineStart.UNDISPATCHED) {
            requests.request("chat", "camera") { error("new card must still be registered") }
        }
        fresh.cancel()
        assertFalse(duplicate.await())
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
