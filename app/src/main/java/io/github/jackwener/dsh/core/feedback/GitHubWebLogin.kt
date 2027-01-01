package io.github.jackwener.dsh.core.feedback

import io.github.jackwener.dsh.core.extensions.AgentsAnywhereOAuth
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class GitHubWebLogin(val revision: Long, private val started: Long) {
    private val state = AgentsAnywhereOAuth.randomValue()
    val verifier = AgentsAnywhereOAuth.randomValue()

    fun url(client: String) = "https://github.com/login/oauth/authorize".toHttpUrl().newBuilder()
        .addQueryParameter("client_id", client)
        .addQueryParameter("redirect_uri", CALLBACK)
        .addQueryParameter("state", state)
        .addQueryParameter("code_challenge", AgentsAnywhereOAuth.challenge(verifier))
        .addQueryParameter("code_challenge_method", "S256")
        .addQueryParameter("prompt", "select_account")
        .build().toString()

    // null ignores unrelated intents. Empty result means a denial for this attempt.
    private var consumed = false
    @Synchronized fun result(raw: String, now: Long): String? {
        if (consumed) return null
        if (now - started !in 0L..600_000L || raw.length > 4096 || !raw.startsWith("$CALLBACK?")) return null
        val url = raw.toHttpUrlOrNull() ?: return null
        if (url.fragment != null || url.queryParameterValues("state").singleOrNull() != state) return null
        val code = if ("error" in url.queryParameterNames) {
            if ("code" in url.queryParameterNames) return null
            ""
        } else url.queryParameterValues("code").singleOrNull()?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{8,256}")) } ?: return null
        consumed = true
        return code
    }

    companion object {
        const val CALLBACK = "https://jian.sugardot.top/auth/github"
        const val TOKEN = "$CALLBACK/token"
    }
}
