package io.github.jackwener.dsh.core.extensions

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI

internal object MagpieMcpEndpoint {
    private const val Hub = "/mcp/magpie/hub"
    private val Agent = Regex("[A-Za-z0-9_.@:#-]{1,100}")

    fun resolve(value: String): HttpUrl? {
        val raw = value.trim()
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.rawAuthority.isNullOrBlank() || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        val url = raw.toHttpUrlOrNull() ?: return null
        val path = uri.rawPath.trimEnd('/')
        return when {
            path.isEmpty() || path == "/v1" || path == Hub -> url.newBuilder().encodedPath(Hub).build()
            path.startsWith("$Hub/") && '/' !in path.removePrefix("$Hub/") &&
                Agent.matches(url.pathSegments.last { it.isNotEmpty() }) && url.encodedPath.trimEnd('/') == path ->
                url.newBuilder().encodedPath(path).build()
            else -> null
        }
    }
}
