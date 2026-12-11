package io.github.jackwener.dsh.core.browser

import java.security.MessageDigest

internal object BrowserDataPolicy {
    const val DEFAULT_SHARED = true
    const val SHARED_PROFILE = "dsh-browser-shared"
    const val SHARED_PAGE_PREFIX = "url/page/shared/"

    fun profileName(sessionId: String, shared: Boolean): String {
        if (shared) return SHARED_PROFILE
        require(sessionId.isNotBlank()) { "Independent browser data requires a session id" }
        val digest = MessageDigest.getInstance("SHA-256").digest(sessionId.toByteArray(Charsets.UTF_8))
        return "dsh-browser-session-" + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun pageKey(sessionId: String, shared: Boolean): String {
        val privateProfile = profileName(sessionId, false)
        return if (shared) SHARED_PAGE_PREFIX + privateProfile else "url/$privateProfile"
    }
}
