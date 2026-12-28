package io.github.jackwener.dsh.core.extensions

import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AgentsAnywhereConnection @Inject constructor(private val extensions: ExtensionsRepository) {
    enum class Status { Idle, Preparing, Waiting, Saving, Connected, InvalidAddress, DiscoveryFailed, Denied, Expired, GrantFailed, McpFailed, NoBrowser }

    private val oauth = AgentsAnywhereOAuth()
    private val _status = MutableStateFlow(Status.Idle)
    val status = _status.asStateFlow()
    private var pending: Pending? = null
    // Only this process holds the one-time state and verifier. A process restart requires a new grant.
    private class Pending(val flow: AgentsAnywhereOAuth.Flow, val existingId: String?, val deadline: Long)

    /** Called on the main thread by the MCP settings dialog. */
    suspend fun begin(address: String, allowTasks: Boolean, existingId: String?): String? {
        if (_status.value in setOf(Status.Preparing, Status.Waiting, Status.Saving)) return null
        val resource = AgentsAnywhereOAuth.resource(address) ?: run {
            _status.value = Status.InvalidAddress
            return null
        }
        _status.value = Status.Preparing
        return try {
            val flow = withContext(Dispatchers.IO) { oauth.begin(resource, REDIRECT, allowTasks) }
            pending = Pending(flow, existingId, SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(10))
            _status.value = Status.Waiting
            flow.authorizationUrl.toString()
        } catch (e: CancellationException) {
            _status.value = Status.Idle
            throw e
        } catch (_: Exception) {
            _status.value = Status.DiscoveryFailed
            null
        }
    }

    suspend fun expirePending() {
        val current = pending ?: return
        kotlinx.coroutines.delay((current.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        if (pending === current) cancel(Status.Expired)
    }

    fun cancel(status: Status = Status.Idle) {
        if (_status.value == Status.Saving || _status.value == Status.Preparing) return
        pending = null
        _status.value = status
    }

    fun receive(uri: Uri): (suspend () -> Unit)? {
        if (uri.scheme != "dsh-android" || uri.encodedAuthority != "agents-anywhere" || uri.encodedPath != "/oauth" || uri.fragment != null) return null
        if (_status.value != Status.Waiting) return null
        val attempt = pending ?: return null
        if (uri.getQueryParameters("state").singleOrNull() != attempt.flow.state) return null
        pending = null
        if (SystemClock.elapsedRealtime() >= attempt.deadline) {
            _status.value = Status.Expired
            return {}
        }
        if (uri.getQueryParameters("error").isNotEmpty()) {
            _status.value = Status.Denied
            return {}
        }
        val code = uri.getQueryParameters("code").singleOrNull()?.takeIf { it.isNotBlank() && it.length <= 4096 }
        if (code == null) {
            _status.value = Status.GrantFailed
            return {}
        }
        _status.value = Status.Saving
        return { complete(attempt, code) }
    }

    private suspend fun complete(attempt: Pending, code: String) {
        val grant = try {
            withContext(Dispatchers.IO) { oauth.exchange(attempt.flow, code) }
        } catch (e: CancellationException) {
            _status.value = Status.GrantFailed
            throw e
        } catch (_: Exception) {
            _status.value = Status.GrantFailed
            return
        }
        try {
            val servers = extensions.servers()
            val existing = attempt.existingId?.let { id ->
                checkNotNull(servers.firstOrNull { it.id == id && it.agentsAnywhereExpiresAt != null && it.url == attempt.flow.resource.toString() })
            }
            if (existing == null) check(servers.none { it.url == attempt.flow.resource.toString() })
            val server = McpServer(
                id = existing?.id ?: McpServer.newId("agents_anywhere", servers.map { it.id }),
                name = "Agents Anywhere",
                url = attempt.flow.resource.toString(),
                headerNames = listOf("Authorization"),
                enabled = existing?.enabled ?: true,
                askBeforeCall = true,
                agentsAnywhereExpiresAt = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(grant.expiresIn),
            )
            val headers = mapOf("Authorization" to "Bearer ${grant.token}")
            val test = extensions.testMcp(server, headers)
            check(test.ok && test.tools.isNotEmpty() && test.tools.all { it.name in grant.tools })
            check(extensions.servers().firstOrNull { it.id == server.id } == existing)
            extensions.client.askBeforeCall("mcp:${server.id}", true)
            extensions.saveMcp(server, headers)
            _status.value = Status.Connected
        } catch (e: CancellationException) {
            _status.value = Status.McpFailed
            throw e
        } catch (_: Exception) {
            _status.value = Status.McpFailed
        }
    }

    private companion object {
        const val REDIRECT = "dsh-android://agents-anywhere/oauth"
    }
}
