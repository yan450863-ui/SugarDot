package io.github.jackwener.dsh.core.feedback

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.core.data.SecretStore
import java.io.File
import java.io.FileNotFoundException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Singleton
internal class GitHubFeedback @Inject constructor(
    @ApplicationContext context: Context,
    private val secrets: SecretStore,
) {
    private val api = GitHubFeedbackApi()
    private val journalFile = AtomicFile(File(context.noBackupFilesDir, "github-feedback-receipt.json"))
    private val journalLock = Mutex()
    private val clientId = BuildConfig.GITHUB_FEEDBACK_CLIENT_ID
    val configured: Boolean get() = clientId.isNotBlank()

    internal data class Snapshot(
        val login: String?,
        val attemptUnconfirmed: Boolean,
        val receipt: GitHubIssueReceipt?,
        val directlySubmitted: Boolean,
    )

    internal enum class Rejection { EXPIRED, DENIED }

    class LoginRejected(val reason: Rejection) : Exception("GitHub sign-in did not complete")

    private class Session(val login: String, val token: String)
    private data class Journal(
        val pending: Boolean = false,
        val receipt: GitHubIssueReceipt? = null,
        val directlySubmitted: Boolean = false,
    )

    suspend fun status(): Snapshot = withContext(Dispatchers.IO) {
        journalLock.withLock {
            val journal = readJournal()
            Snapshot(session()?.login, journal.pending, journal.receipt, journal.directlySubmitted)
        }
    }

    suspend fun authorize(onCode: suspend (String) -> Unit) = withContext(Dispatchers.IO) {
        check(configured)
        val challenge = api.begin(clientId)
        val deadline = SystemClock.elapsedRealtime() + challenge.expiresIn * 1000L
        onCode(challenge.userCode)
        var interval = challenge.interval
        while (true) {
            if (SystemClock.elapsedRealtime() + interval * 1000L >= deadline) {
                throw LoginRejected(Rejection.EXPIRED)
            }
            delay(interval * 1000L)
            if (SystemClock.elapsedRealtime() >= deadline) throw LoginRejected(Rejection.EXPIRED)
            when (val result = api.poll(clientId, challenge)) {
                GitHubFeedbackApi.Poll.Waiting -> Unit
                GitHubFeedbackApi.Poll.Slow -> interval += 5
                GitHubFeedbackApi.Poll.Expired -> throw LoginRejected(Rejection.EXPIRED)
                GitHubFeedbackApi.Poll.Denied -> throw LoginRejected(Rejection.DENIED)
                is GitHubFeedbackApi.Poll.Authorized -> {
                    val login = api.account(result.token)
                    val expiresAt = System.currentTimeMillis() + result.expiresIn * 1000L
                    coroutineContext.ensureActive()
                    secrets.writeGitHubFeedback(JSONObject().put("clientId", clientId).put("login", login)
                        .put("accessToken", result.token).put("expiresAt", expiresAt).toString())
                    return@withContext
                }
            }
        }
    }

    suspend fun signOut() = withContext(Dispatchers.IO) { secrets.clearGitHubFeedback() }

    suspend fun submit(draft: OptimizationDraft): GitHubIssueReceipt = withContext(Dispatchers.IO) {
        journalLock.withLock {
            val old = readJournal()
            check(!old.pending)
            val credentials = checkNotNull(session())
            // Persist before the only POST: process death or connection loss must not trigger an automatic replay.
            writeJournal(old.copy(pending = true))
            val receipt = try {
                api.submit(credentials.token, draft)
            } catch (error: GitHubFeedbackApi.Rejected) {
                if (error.status in setOf(400, 401, 403, 404, 410, 422, 429)) writeJournal(old)
                if (error.status == 401) secrets.clearGitHubFeedback()
                throw error
            }
            writeJournal(Journal(receipt = receipt, directlySubmitted = true))
            receipt
        }
    }

    suspend fun refreshReceipt(): Unit = withContext(Dispatchers.IO) {
        journalLock.withLock {
            val old = readJournal()
            val receipt = old.receipt ?: return@withLock
            writeJournal(old.copy(receipt = api.issue(receipt.number)))
        }
    }

    suspend fun trackIssue(input: String): Unit = withContext(Dispatchers.IO) {
        val number = parseIssue(input) ?: throw IllegalArgumentException("Invalid SugarDot issue URL")
        journalLock.withLock {
            val old = readJournal()
            val receipt = api.issue(number)
            writeJournal(old.copy(receipt = receipt, directlySubmitted = old.directlySubmitted && old.receipt?.number == number))
        }
    }

    suspend fun clearUnconfirmedAttempt(): Unit = withContext(Dispatchers.IO) {
        journalLock.withLock { writeJournal(readJournal().copy(pending = false)) }
    }

    private fun session(): Session? {
        if (!configured) return null
        val encoded = secrets.readGitHubFeedback() ?: return null
        val data = JSONObject(encoded)
        val expiry = data.getLong("expiresAt")
        val login = data.getString("login")
        val token = data.getString("accessToken")
        if (expiry <= System.currentTimeMillis() || data.getString("clientId") != clientId ||
            !GitHubFeedbackApi.tokenPattern.matches(token) || !GitHubFeedbackApi.loginPattern.matches(login)) {
            secrets.clearGitHubFeedback()
            return null
        }
        return Session(login, token)
    }

    private fun readJournal(): Journal {
        val bytes = try { journalFile.readFully() } catch (_: FileNotFoundException) { return Journal() }
        val json = JSONObject(String(bytes, Charsets.UTF_8))
        val number = json.optInt("number")
        val receipt = if (number > 0) GitHubIssueReceipt(number, GitHubIssueReceipt.State.valueOf(json.getString("state"))) else null
        return Journal(json.getBoolean("pending"), receipt, json.optBoolean("directlySubmitted"))
    }

    private fun writeJournal(journal: Journal) {
        val encoded = JSONObject().put("pending", journal.pending).put("directlySubmitted", journal.directlySubmitted)
        journal.receipt?.let { encoded.put("number", it.number).put("state", it.state.name) }
        val output = journalFile.startWrite()
        try {
            output.write(encoded.toString().toByteArray(Charsets.UTF_8))
            journalFile.finishWrite(output)
        } catch (error: Exception) {
            journalFile.failWrite(output)
            throw error
        }
    }

    companion object {
        private val issuePattern = Regex("https://github\\.com/yan450863-ui/SugarDot/issues/([1-9][0-9]{0,9})/?")
        internal fun parseIssue(input: String): Int? {
            val value = input.trim()
            return issuePattern.matchEntire(value)?.groupValues?.get(1)?.toIntOrNull()
                ?: value.takeIf { it.matches(Regex("[1-9][0-9]{0,9}")) }?.toIntOrNull()
        }
    }
}
