package io.github.jackwener.dsh.core.feedback

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** One phone account. No per-chat credentials, token-bearing data classes, or background polling. */
@Serializable
internal class RepositoryGrant(
    val app: String, val login: String, val access: String, val until: Long,
    val renewal: String? = null, val renewUntil: Long = 0, val web: Boolean = false,
) {
    companion object {
        fun authorized(app: String, login: String, result: GitHubFeedbackApi.Poll.Authorized, now: Long, web: Boolean) =
            RepositoryGrant(app, login, result.token, now + result.expiresIn * 1000L,
                result.renewal, now + result.renewalSeconds * 1000L, web)
    }
}

internal class RepositorySessions(
    private val client: String, private val read: () -> String?, private val save: (String) -> Unit,
    private val remove: () -> Unit, private val renew: (String, String) -> GitHubFeedbackApi.Poll.Authorized,
    private val webRenew: (String, String) -> GitHubFeedbackApi.Poll.Authorized = renew,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val rotation = Mutex()
    private val changed = MutableStateFlow(0L)
    val revision = changed.asStateFlow()
    private var temporary: RepositoryGrant? = null
    private var pendingAfter = 0L
    class Changed : IllegalStateException()
    class LoginRequired : IllegalStateException()

    private fun current(): RepositoryGrant? {
        temporary?.let { return it }
        val raw = read() ?: return null
        val grant = Json.decodeFromString<RepositoryGrant>(raw)
        check(client.isNotEmpty() && grant.app == client && GitHubFeedbackApi.loginPattern.matches(grant.login) &&
            (GitHubFeedbackApi.tokenPattern.matches(grant.access) || grant.access.isEmpty() && grant.until == 0L && grant.renewal == null))
        return grant
    }

    private fun checkRevision(rev: Long) { if (rev != changed.value) throw Changed() }
    private fun replaced() {
        pendingAfter = 0
        changed.value++
    }
    private fun persist(grant: RepositoryGrant) {
        val encoded = Json.encodeToString(grant)
        save(encoded)
        check(read() == encoded)
    }

    fun connect(rev: Long, login: String, result: GitHubFeedbackApi.Poll.Authorized, web: Boolean = false) = synchronized(lock) {
        checkRevision(rev)
        check(client.isNotEmpty() && GitHubFeedbackApi.loginPattern.matches(login) && result.expiresIn > 30)
        persist(RepositoryGrant.authorized(client, login, result, clock(), web))
        temporary = null
        replaced()
    }

    // A deliberate unlock and selection grants a temporary connection. Never move vault data to disk.
    fun useForSession(rev: Long, login: String, value: String) = synchronized(lock) {
        checkRevision(rev)
        check(GitHubFeedbackApi.loginPattern.matches(login) && fineGrained(value))
        temporary = RepositoryGrant("", login, value, clock() + 8 * 60 * 60_000L)
        replaced()
    }
    fun dropTemporary(expectedRevision: Long? = null) = synchronized(lock) {
        if (temporary != null && (expectedRevision == null || changed.value == expectedRevision)) {
            temporary = null
            replaced()
        }
    }
    fun disconnect() = synchronized(lock) {
        remove()
        temporary = null
        replaced()
    }
    fun status(): Pair<RepositoryAccess.State, String?> = synchronized(lock) {
        val g = current() ?: return if (client.isBlank()) RepositoryAccess.State.Unconfigured to null
            else RepositoryAccess.State.Missing to null
        val time = clock() + 30_000
        val state = when {
            g.until <= time && (g.renewal == null || g.renewUntil <= time) -> RepositoryAccess.State.Expired
            g === temporary -> RepositoryAccess.State.Temporary
            else -> RepositoryAccess.State.Saved
        }
        state to g.login
    }

    fun rejected(rev: Long, grant: RepositoryGrant) = synchronized(lock) {
        if (rev == changed.value && current()?.access == grant.access) {
            if (temporary != null) dropTemporary() else {
                // Retain the login for the reconnect prompt, never the rejected credentials.
                persist(RepositoryGrant(client, grant.login, "", 0))
                replaced()
            }
        }
    }

    suspend fun acquire(rev: Long): RepositoryGrant = rotation.withLock {
        val previous = synchronized(lock) {
            checkRevision(rev)
            current() ?: throw LoginRequired()
        }
        val now = clock()
        if (previous.until > now + 60_000L) return@withLock previous
        val renewal = previous.renewal
        if (renewal == null || previous.renewUntil <= now + 30_000L) {
            if (previous.until > now + 30_000L) return@withLock previous
            throw LoginRequired()
        }
        currentCoroutineContext().ensureActive()
        synchronized(lock) {
            checkRevision(rev)
            check(now >= pendingAfter)
            pendingAfter = now + 30_000L
        }
        // The old renewal becomes invalid at rotation. Commit the response even if the caller
        // cancelled in flight, but never restore an account that was disconnected or switched.
        val result = try { (if (previous.web) webRenew else renew)(client, renewal) } catch (e: GitHubFeedbackApi.Rejected) {
            if (e.status == 401) { rejected(rev, previous); throw LoginRequired() }
            throw e
        }
        synchronized(lock) {
            checkRevision(rev)
            check(result.expiresIn > 60 && GitHubFeedbackApi.tokenPattern.matches(result.token))
            val next = RepositoryGrant.authorized(client, previous.login, result, now, previous.web)
            persist(next)
            pendingAfter = 0L
            next
        }
    }

    companion object {
        fun fineGrained(value: String) = Regex("github_pat_[A-Za-z0-9_]{20,240}").matches(value)
    }
}
