package io.github.jackwener.dsh.core.feedback

import io.github.jackwener.dsh.core.extensions.AgentsAnywhereOAuth
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class GitHubWebLoginTest {
    @Test fun browserBoundToOneAttempt() {
        val login = GitHubWebLogin(0, 100)
        val url = login.url("app").toHttpUrl()
        assertEquals("github.com", url.host)
        assertEquals(GitHubWebLogin.CALLBACK, url.queryParameter("redirect_uri"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals(AgentsAnywhereOAuth.challenge(login.verifier), url.queryParameter("code_challenge"))
        assertFalse(url.toString().contains(login.verifier))
        val state = url.queryParameter("state")!!
        val valid = GitHubWebLogin.CALLBACK + "?state=$state&code=abcdefgh"
        for (bad in listOf(valid.replace("https:", "http:"), valid.replace(".top", ".top.example"),
            valid.replace("github?", "github/else?"), valid.replace(state, "wrong"), valid + "&state=$state",
            valid + "&code=12345678", valid + "#fragment", valid + "&error=access_denied")) {
            assertNull(login.result(bad, 101))
        }
        assertNull(GitHubWebLogin(0, 100).result(valid, 101))
        assertNull(login.result(valid, 600_101))
        assertEquals("abcdefgh", login.result(valid, 101))
        assertNull(login.result(valid, 102))
    }

    @Test fun cancellationConsumesOnlyMatchingAttempt() {
        val login = GitHubWebLogin(0, 0)
        val state = login.url("app").toHttpUrl().queryParameter("state")
        val base = GitHubWebLogin.CALLBACK + "?state=$state&"
        assertEquals("", login.result(base + "error=access_denied", 2))
        assertNull(login.result(base + "code=abcdefgh", 3))
    }
}
