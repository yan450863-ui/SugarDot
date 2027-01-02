package io.github.jackwener.dsh.core.feedback

import io.github.jackwener.dsh.core.capability.str
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.decodeBase64

/** No arbitrary URLs, headers, or shell commands. Only return the selected fields. */
internal class RepositoryApi(http: OkHttpClient = OkHttpClient()) {
    private val client = http.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(25, TimeUnit.SECONDS).build()

    private fun request(token: String, path: String, upload: RequestBody? = null, asset: String? = null,
        method: String = if (upload == null) "GET" else "POST"): JsonElement {
        val host = if (asset == null) "api.github.com" else "uploads.github.com"
        val url = "https://$host/$path".toHttpUrl().newBuilder().apply {
            if (asset != null) addQueryParameter("name", asset)
        }.build()
        check(url.host == host && url.isHttps)
        val request = Request.Builder().url(url).header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28").header("Authorization", "Bearer $token")
            .method(method, upload).build()
        val call = client.newCall(request)
        if (asset != null) call.timeout().timeout(5, TimeUnit.MINUTES)
        return call.execute().use { response ->
            val expected = if (method == "GET" || method == "PATCH") 200 else 201
            if (response.code != expected) throw GitHubFeedbackApi.Rejected(response.code)
            val source = checkNotNull(response.body).source()
            check(!source.request(4_194_305L))
            Json.parseToJsonElement(source.readUtf8())
        }
    }
    fun development(token: String, repo: String, allowed: suspend () -> Boolean): RepositoryWork {
        require(RepositoryAccess.validRepo(repo))
        return RepositoryWork(repo) { route, data ->
            check(allowed())
            val method = when {
                data == null -> "GET"
                route.startsWith("contents/") -> "PUT"
                route.startsWith("git/refs/heads/") -> "PATCH"
                else -> "POST"
            }
            request(token, "repos/$repo/$route", data?.toString()?.toRequestBody("application/json".toMediaType()), method = method)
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

    suspend fun read(token: String, args: JsonObject): JsonObject {
        require(validQuery(args))
        val action = args.str("action")!!
        val repo = args.str("repo")
        if (action == "repo") return request(token, "repos/$repo").jsonObject.listing(action)
        if (action == "release") return release(token, repo!!, args.str("tag")!!)
        val branch = args.str("branch")
        val number = args.str("number")
        if (action == "branch") return development(token, repo!!) { true }.branchInfo(branch!!)
        if (action == "tag") return development(token, repo!!) { true }.tagInfo(args.str("tag")!!)
        if (action == "contents") {
            val path = contentsPath(args.str("path").orEmpty())
            val row = request(token, "repos/$repo/contents$path" + (branch?.let { "?ref=$it" } ?: ""))
            return buildJsonObject {
                if (row is JsonArray) {
                    putJsonArray("entries") { row.take(150).forEach { add(it.jsonObject.fields("name", "type", "sha", "size")) } }
                    put("truncated", row.size > 150)
                } else {
                    val file = row.jsonObject
                    put("sha", file.str("sha")); put("size", file["size"]!!)
                    val bytes = file.str("content")?.decodeBase64()
                    if (file.str("encoding") == "base64" && bytes != null && 0.toByte() !in bytes.toByteArray()) {
                        put("text", bytes.utf8().take(48000)); put("truncated", bytes.utf8().length > 48000)
                    }
                }
            }
        }
        if (action == "pr") return development(token, repo!!) { true }.pull(number!!.toInt())
        if (action == "issue") {
            val issue = request(token, "repos/$repo/issues/$number").jsonObject
            return JsonObject(issue.listing(action) + ("body" to JsonPrimitive(issue.str("body").orEmpty().take(12000))))
        }
        val page = args["page"]?.jsonPrimitive?.int ?: 1
        val name = args.str("name")?.let(::normalizedRepoName)
        val endpoint = when (action) {
            "repos" -> "user/repos?sort=pushed"
            "prs" -> "repos/$repo/pulls?state=open" + (branch?.let { "&head=" + repo!!.substringBefore('/') + ":$it" } ?: "")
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
                    if (name != null && normalizedRepoName(row.str("full_name").orEmpty().substringAfterLast('/')) != name) continue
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
        val actions = listOf("status", "repos", "repo", "issues", "prs", "releases", "release", "tag", "branch", "contents", "pr", "issue")
        fun contentsPath(path: String) = "https://api.github.com".toHttpUrl().newBuilder().addPathSegments(path).build().encodedPath
        fun validTag(value: String) = value.matches(Regex("[A-Za-z0-9_][A-Za-z0-9._+-]{0,126}")) &&
            ".." !in value && !value.endsWith(".")
        internal fun normalizedRepoName(value: String) = value.lowercase().filterNot { it in "-_ " }
        fun validQuery(args: JsonObject): Boolean {
            val action = args.str("action") ?: return false
            if (action !in actions || args.any { (k,v) -> v !is JsonPrimitive || v == JsonNull || v.isString == (k in setOf("page", "number")) }) return false
            val allowed = mutableSetOf("action")
            if (action == "repos" && "name" in args) {
                if (normalizedRepoName(args.str("name").orEmpty()).isBlank()) return false
                allowed += "name"
            }
            if (action != "repos" && action != "status") {
                if (!RepositoryAccess.validRepo(args.str("repo").orEmpty())) return false
                allowed += "repo"
            }
            if (action == "release" || action == "tag") {
                if (!validTag(args.str("tag").orEmpty())) return false
                allowed += "tag"
            }
            if (action == "branch" || action in setOf("contents", "prs") && "branch" in args) {
                if (!RepositoryWork.branch(args.str("branch").orEmpty())) return false
                allowed += "branch"
            }
            if (action == "contents" && "path" in args) {
                if (!RepositoryWork.path(args.str("path").orEmpty())) return false
                allowed += "path"
            }
            if (action in setOf("pr", "issue")) {
                if ((args["number"]?.jsonPrimitive?.intOrNull ?: 0) <= 0) return false
                allowed += "number"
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
