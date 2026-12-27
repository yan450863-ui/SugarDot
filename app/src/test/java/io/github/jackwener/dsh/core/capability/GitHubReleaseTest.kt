package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.core.capability.tools.releaseQuery
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class GitHubReleaseTest {
    private fun query(repo: String = "owner/repo", tag: String? = null, channel: String? = null,
                      asset: String? = null, page: Int? = null) = releaseQuery(buildJsonObject {
        put("repo", repo)
        tag?.let { put("tag", it) }
        channel?.let { put("channel", it) }
        asset?.let { put("asset", it) }
        page?.let { put("page", it) }
    })
    private fun release(count: Int = 1, preview: Boolean = false, draft: Boolean = false,
                        host: String = "github.com") = buildJsonObject {
        put("draft", draft); put("prerelease", preview); put("tag_name", "v4")
        put("body", "must not be forwarded")
        putJsonArray("assets") {
            repeat(count) { i -> addJsonObject {
                put("name", "pkg-arm64-$i.apk"); put("size", 123); put("state", "uploaded")
                put("digest", "sha256:" + "b".repeat(64))
                put("browser_download_url", "https://$host/owner/repo/releases/download/v4/pkg-arm64-$i.apk")
            } }
        }
    }
    @Test fun publicRoutesNeverAcceptUrlsOrCredentials() {
        for (r in listOf("a/..", "a/.", "a/b/c", "a@b/c", "a/b?token=x", "https://github.com/a/b")) assertNull(query(repo = r))
        assertNull(query(tag = "../x"))
        assertNull(query(tag = "."))
        assertNull(releaseQuery(buildJsonObject { put("repo", "a/b"); put("token", "unwanted") }))
        assertNull(query(tag = "v4", channel = "recent"))
        assertNull(query(channel = "recent", asset = "apk"))
        assertNull(query(page = 0))
        assertEquals("https://api.github.com/repos/owner/repo/releases/latest", query()!!.url.toString())
        assertEquals("/repos/owner/repo/releases/tags/rel%2F4", query(tag = "rel/4")!!.url.encodedPath)
    }
    @Test fun stableNeverReturnsDraftOrPreview() {
        assertNull(query()!!.summary(release(preview = true)))
        assertNull(query(tag = "v4")!!.summary(release(draft = true)))
        assertNull(query(tag = "v5")!!.summary(release()))
        val result = query(channel = "recent")!!.summary(JsonArray(listOf(release(draft = true), release(preview = true))))!!
        assertEquals(1, result["recent"]!!.jsonArray.size)
        assertTrue(result["recent"]!!.jsonArray[0].jsonObject["prerelease"]!!.jsonPrimitive.boolean)
    }
    @Test fun onlyReturnOriginalAssetsWithDigestAndBoundedPages() {
        val item = release(13, preview = true)
        val first = query(tag = "v4", asset = "ARM64")!!.summary(item)!!
        assertEquals(12, first["assets"]!!.jsonArray.size)
        assertEquals(2, first.int("nextPage"))
        val second = query(tag = "v4", page = 2)!!.summary(item)!!
        assertFalse(second.toString().contains("must not be forwarded"))
        assertEquals("b".repeat(64), second["assets"]!!.jsonArray.single().jsonObject.str("sha256"))
        assertNull(second["nextPage"])
        assertEquals(0, query(asset = "x86")!!.summary(release())!!.int("matches"))
        assertEquals(0, query()!!.summary(release(host = "github.com.example.org"))!!.int("matches"))
    }
}
