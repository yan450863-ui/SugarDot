package io.github.jackwener.dsh.core.feedback

import io.github.jackwener.dsh.core.capability.str
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody

/** No arbitrary URLs, headers, or shell commands. Only return the selected fields. */
internal class RepositoryApi(http: OkHttpClient = OkHttpClient()) {
    private val client = http.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(25, TimeUnit.SECONDS).build()

    private fun request(token: String, path: String, upload: RequestBody? = null, asset: String? = null): JsonElement {
        val host = if (upload == null) "api.github.com" else "uploads.github.com"
        val url = "https://$host/$path".toHttpUrl().newBuilder().apply {
            if (asset != null) addQueryParameter("name", asset)
        }.build()
        check(url.host == host && url.isHttps)
        val request = Request.Builder().url(url).header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28").header("Authorization", "Bearer $token")
            .apply { if (upload != null) post(upload) }.build()
        val call = client.newCall(request)
        if (upload != null) call.timeout().timeout(5, TimeUnit.MINUTES)
        return call.execute().use { response ->
            if (response.code != (if (upload == null) 200 else 201)) throw GitHubFeedbackApi.Rejected(response.code)
            val source = checkNotNull(response.body).source()
            check(!source.request(4_194_305L))
            Json.parseToJsonElement(source.readUtf8())
        }
    }
    private fun JsonObject.fields(vararg names: String) = buildJsonObject {
        for (key in names) {
            val value = this@fields[key] as? JsonPrimitive ?: continue
            if (value == JsonNull) continue
            if (value.isString) put(key, value.content.take(256).filterNot { it.isISOControl() })
            else put(key, value)
        }
    }
    private fun JsonObject.listing(action: String): JsonObject = when (action) {
        "repo", "repos" -> fields("full_name", "private", "default_branch", "archived", "pushed_at", "html_url")
        "releases" -> fields("tag_name", "draft", "prerelease", "published_at", "html_url")
        else -> fields("number", "title", "state", "draft", "html_url")
    }
    private fun JsonObject.assetInfo() = fields("id", "name", "size", "state", "digest", "browser_download_url")

    fun read(token: String, args: JsonObject): JsonObject {
        require(validQuery(args))
        val action = args.str("action")!!
        val repo = args.str("repo")
        if (action == "repo") return request(token, "repos/$repo").jsonObject.listing(action)
        if (action == "release") return release(token, repo!!, args.str("tag")!!)
        val page = args["page"]?.jsonPrimitive?.int ?: 1
        val endpoint = when (action) {
            "repos" -> "user/repos?sort=pushed"
            "prs" -> "repos/$repo/pulls?state=open"
            "issues" -> "repos/$repo/issues?state=open"
            else -> "repos/$repo/releases?"
        }
        val rows = request(token, endpoint + (if (endpoint.endsWith('?')) "" else "&") + "page=$page&per_page=20").jsonArray
        return buildJsonObject {
            put("page", page)
            if (rows.size == 20 && page < 100) put("nextPage", page + 1)
            putJsonArray(action) {
                for (entry in rows) {
                    val row = entry.jsonObject
                    if (action != "issues" || "pull_request" !in row) add(row.listing(action))
                }
            }
        }
    }

    fun release(token: String, repo: String, tag: String): JsonObject {
        require(RepositoryAccess.validRepo(repo) && validTag(tag))
        val row = request(token, "repos/$repo/releases/tags/$tag").jsonObject
        check(row.str("tag_name") == tag && row.id() > 0)
        val assets = row.getValue("assets").jsonArray
        return buildJsonObject {
            row.listing("releases").forEach { (key, value) -> put(key, value) }
            put("id", row.id())
            put("assetCount", assets.size)
            putJsonArray("assets") { assets.take(100).forEach { add(it.jsonObject.assetInfo()) } }
        }
    }
    fun upload(token: String, repo: String, releaseId: Long, file: ReleaseSnapshot,
        current: () -> Boolean = { true }): JsonObject {
        require(RepositoryAccess.validRepo(repo) && releaseId > 0)
        check(current())
        val sent = request(token, "repos/$repo/releases/$releaseId/assets", file.body(current), file.name).jsonObject
        val id = sent.id()
        check(current() && id > 0 && sent.str("name") == file.name)
        return request(token, "repos/$repo/releases/assets/$id").jsonObject.also {
            check(it.id() == id && it.str("name") == file.name && it.str("state") == "uploaded")
            check(it["size"]?.jsonPrimitive?.long == file.size && it.str("digest") == "sha256:" + file.sha256)
        }.assetInfo()
    }

    companion object {
        val actions = listOf("status", "repos", "repo", "issues", "prs", "releases", "release")
        fun validTag(value: String) = value.matches(Regex("[A-Za-z0-9_][A-Za-z0-9._+-]{0,126}")) &&
            ".." !in value && !value.endsWith(".")
        fun validQuery(args: JsonObject): Boolean {
            val action = args.str("action") ?: return false
            if (action !in actions || args.any { (k,v) -> v !is JsonPrimitive || v == JsonNull || v.isString == (k == "page") }) return false
            val allowed = mutableSetOf("action")
            if (action != "repos" && action != "status") {
                if (!RepositoryAccess.validRepo(args.str("repo").orEmpty())) return false
                allowed += "repo"
            }
            if (action == "release") {
                if (!validTag(args.str("tag").orEmpty())) return false
                allowed += "tag"
            }
            if (action in listOf("repos", "issues", "prs", "releases") && "page" in args) {
                if ((args["page"]?.jsonPrimitive?.intOrNull ?: 0) !in 1..100) return false
                allowed += "page"
            }
            return args.keys == allowed
        }
    }
}

internal fun JsonObject.id() = getValue("id").jsonPrimitive.long
