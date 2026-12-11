package io.github.jackwener.dsh.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.feedback.GitHubFeedback
import io.github.jackwener.dsh.core.feedback.GitHubFeedbackApi
import io.github.jackwener.dsh.core.feedback.OptimizationDraft
import io.github.jackwener.dsh.core.feedback.OptimizationDraftStore
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
internal class OptimizationFeedbackViewModel @Inject constructor(
    val drafts: OptimizationDraftStore,
    private val github: GitHubFeedback,
) : ViewModel() {
    val githubConfigured = github.configured
    var snapshot by mutableStateOf<GitHubFeedback.Snapshot?>(null)
        private set
    var githubBusy by mutableStateOf(false)
        private set
    var deviceCode by mutableStateOf<String?>(null)
        private set
    var errorText by mutableStateOf<Int?>(null)
        private set
    var sentDraft by mutableStateOf<OptimizationDraft?>(null)
        private set
    private var action: Job? = null
    private var authorizing = false
    private var devicePageOpened = false

    fun reload() = runGitHub {}
    fun signIn() {
        if (githubBusy || !githubConfigured) return
        authorizing = true
        devicePageOpened = false
        runGitHub {
            github.authorize { code -> withContext(Dispatchers.Main.immediate) { deviceCode = code } }
        }
    }

    fun takeAutomaticDevicePage(): Boolean {
        if (deviceCode == null || devicePageOpened) return false
        devicePageOpened = true
        return true
    }

    fun cancelSignIn() {
        if (authorizing) action?.cancel()
    }

    fun signOut() = runGitHub { github.signOut() }

    fun publish(draft: OptimizationDraft) = runGitHub {
        github.submit(draft)
        sentDraft = draft
    }

    fun acknowledgeSentDraft() { sentDraft = null }
    fun refreshReceipt() = runGitHub { github.refreshReceipt() }
    fun trackIssue(input: String) = runGitHub { github.trackIssue(input) }
    fun unlockAfterCheckingGitHub() = runGitHub { github.clearUnconfirmedAttempt() }

    private fun runGitHub(block: suspend () -> Unit) {
        if (githubBusy) return
        githubBusy = true
        errorText = null
        action = viewModelScope.launch {
            try {
                block()
                snapshot = github.status()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                errorText = when (error) {
                    is GitHubFeedback.LoginRejected -> when (error.reason) {
                        GitHubFeedback.Rejection.EXPIRED -> R.string.optimization_github_code_expired
                        GitHubFeedback.Rejection.DENIED -> R.string.optimization_github_denied
                    }
                    is GitHubFeedbackApi.Rejected -> when (error.status) {
                        401 -> R.string.optimization_github_session_expired
                        403, 404 -> R.string.optimization_github_access_error
                        422 -> R.string.optimization_github_validation_error
                        429 -> R.string.optimization_github_rate_error
                        else -> R.string.optimization_github_error
                    }
                    else -> R.string.optimization_github_error
                }
                try {
                    snapshot = github.status()
                } catch (failure: CancellationException) {
                    throw failure
                } catch (_: Exception) {
                    snapshot = null
                }
            } finally {
                deviceCode = null
                githubBusy = false
                authorizing = false
            }
        }
    }
}
