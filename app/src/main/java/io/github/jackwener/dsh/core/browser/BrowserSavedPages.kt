package io.github.jackwener.dsh.core.browser

import android.content.SharedPreferences
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class BrowserBookmark(val url: String, val title: String)

private fun webUri(raw: String): URI? = runCatching { URI(raw.trim()) }.getOrNull()?.takeIf {
    (it.scheme.equals("http", true) || it.scheme.equals("https", true)) &&
        !it.host.isNullOrBlank() && it.rawUserInfo == null && it.port in -1..65535
}

// A bookmark is explicitly saved by the user. Avoid retaining query strings and fragments from
// login callbacks, one-time links and searches in a second persistent store.
internal fun bookmarkAddress(raw: String): String? = webUri(raw)?.let {
    val scheme = it.scheme.lowercase(Locale.ROOT)
    val authority = it.host.lowercase(Locale.ROOT)
    val port = when {
        it.port == -1 || scheme == "https" && it.port == 443 || scheme == "http" && it.port == 80 -> ""
        else -> ":${it.port}"
    }
    "$scheme://$authority$port${it.rawPath.orEmpty().ifEmpty { "/" }}".takeIf { url -> url.length <= 2048 }
}

internal fun browserSiteHost(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val absolute = if ("://" in trimmed) trimmed else "https://$trimmed"
    return webUri(absolute)?.host?.lowercase(Locale.ROOT)?.trimEnd('.')?.takeIf { it.isNotEmpty() }
}

internal fun belongsToBrowserSite(url: String, site: String): Boolean {
    val host = webUri(url)?.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
    return host == site || host.endsWith(".$site")
}

internal class BrowserBookmarks(private val preferences: SharedPreferences) {
    private val lock = Mutex()
    private val saved = MutableStateFlow(read())
    val entries = saved.asStateFlow()

    suspend fun add(rawUrl: String, title: String) {
        val url = bookmarkAddress(rawUrl) ?: throw IllegalArgumentException("Invalid bookmark address")
        modify { existing ->
            (listOf(BrowserBookmark(url, title.trim().take(200).ifBlank { browserSiteHost(url).orEmpty() })) +
                existing.filterNot { it.url == url }).take(MAX_ENTRIES)
        }
    }

    suspend fun remove(url: String) = modify { existing -> existing.filterNot { it.url == url } }

    private suspend fun modify(update: (List<BrowserBookmark>) -> List<BrowserBookmark>) = withContext(Dispatchers.IO) {
        lock.withLock {
            val next = update(saved.value)
            if (next == saved.value) return@withLock
            val encoded = JSONArray()
            next.forEach { encoded.put(JSONObject().put("url", it.url).put("title", it.title)) }
            check(preferences.edit().putString(KEY, encoded.toString()).commit()) { "Unable to save bookmarks" }
            saved.value = next
        }
    }

    private fun read(): List<BrowserBookmark> {
        val json = runCatching { JSONArray(preferences.getString(KEY, "[]") ?: "[]") }.getOrNull() ?: return emptyList()
        return (0 until minOf(json.length(), MAX_ENTRIES)).mapNotNull { i ->
            val row = json.optJSONObject(i) ?: return@mapNotNull null
            val url = bookmarkAddress(row.optString("url")) ?: return@mapNotNull null
            BrowserBookmark(url, row.optString("title").take(200).ifBlank { browserSiteHost(url).orEmpty() })
        }.distinctBy { it.url }
    }

    private companion object {
        const val KEY = "bookmarks_v1"
        const val MAX_ENTRIES = 100
    }
}
