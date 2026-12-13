package io.github.jackwener.dsh.core.update

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import java.io.IOException
import java.net.SocketTimeoutException

private const val API = "https://api.github.com/repos/yan450863-ui/SugarDot/releases"
private const val JSON = "application/json"
private const val MANIFEST = "sugardot-update-arm64.json"
internal const val WEBSITE_INDEX = "https://jian.sugardot.top/updates/sugardot.json"
internal const val WEBSITE_APK = "https://jian.sugardot.top/download/sugardot"

/** A slow release redirect can finish while the API is being tried. Both paths share one deadline. */
internal suspend fun fetchAppManifest(
    minimumCode: Long,
    staggerMs: Long = 2_000,
    deadlineMs: Long = 25_000,
    indexUrl: String = "",
    verifyIndex: suspend (String) -> SignedUpdateIndex = { error("No signed index configured") },
    acceptWebsite: (UpdateManifest) -> Boolean = { true },
    request: suspend (url: String, accept: String) -> String,
): UpdateManifest = withTimeoutOrNull(deadlineMs) {
    val sources = listOf(UpdateManifest.GITHUB_SOURCE, indexUrl, WEBSITE_INDEX, "$API/latest").filter { it.isNotBlank() }.distinct()
    firstSuccess(sources, staggerMs) { url ->
        val text = request(url, JSON)
        val manifest = when (url) {
            UpdateManifest.GITHUB_SOURCE -> UpdateManifest.parseGitHub(text)
            WEBSITE_INDEX -> UpdateManifest.parseGitHub(text).also { require(acceptWebsite(it)) }
            "$API/latest" -> readReleaseAsset(text, request)
            else -> verifyIndex(text).app
        }
        manifest.requireAtLeast(minimumCode)
    }.second
} ?: throw SocketTimeoutException("检查更新超时")

private const val STALE_MESSAGE = "更新源返回了旧版本，请稍后重试"
internal class StaleRelease : IOException(STALE_MESSAGE)

internal fun UpdateManifest.requireAtLeast(code: Long): UpdateManifest {
    if (versionCode < code) throw StaleRelease()
    return this
}

/** Use only asset IDs from the official stable release. Never fetch a URL supplied by the response. */
private suspend fun readReleaseAsset(
    text: String,
    request: suspend (String, String) -> String,
): UpdateManifest {
    val release = Json.parseToJsonElement(text).jsonObject
    require(release["draft"] == JsonPrimitive(false) && release["prerelease"] == JsonPrimitive(false))
    val tag = release.getValue("tag_name").jsonPrimitive.content
    require(Regex("v[0-9]+(?:\\.[0-9]+){1,3}").matches(tag))
    val assets = release.getValue("assets").jsonArray.map { it.jsonObject }
    fun asset(name: String) = assets.single { it["name"] == JsonPrimitive(name) }.also {
        require(it["state"] == JsonPrimitive("uploaded"))
    }
    val index = asset(MANIFEST)
    val id = index.getValue("id").jsonPrimitive.long
    val size = index.getValue("size").jsonPrimitive.long
    require(id > 0 && size in 1L..HttpUpdateNet.MAX_MANIFEST.toLong())
    val raw = request("$API/assets/$id", "application/octet-stream")
    val bytes = raw.toByteArray()
    require(bytes.size.toLong() == size && index["digest"] == JsonPrimitive("sha256:${Sha256.of(bytes.inputStream())}"))
    val manifest = UpdateManifest.parseGitHub(raw)
    require(tag == "v${manifest.versionName}")
    val apk = asset(manifest.apk.name)
    require(apk["size"] == JsonPrimitive(manifest.apk.size) && apk["digest"] == JsonPrimitive("sha256:${manifest.apk.sha256}"))
    return manifest
}

internal fun appCheckError(error: Throwable): String {
    val causes = if (error is AllSourcesFailed) error.failures.map { it.second } else listOf(error)
    return when {
        causes.any { it is StaleRelease } -> STALE_MESSAGE
        causes.any { it is OversizedManifest || it is UpdateManifest.Invalid || it is IllegalArgumentException || it is NoSuchElementException } -> "更新清单校验失败，请稍后重试"
        causes.any { it is SocketTimeoutException } -> "检查更新超时，请稍后重试"
        causes.any { it is java.net.UnknownHostException } -> "无法解析更新服务器域名，请检查网络"
        causes.any { it is javax.net.ssl.SSLException } -> "无法与更新服务器建立安全连接"
        causes.any { it is UpdateHttpException } -> "更新服务器返回 HTTP ${causes.filterIsInstance<UpdateHttpException>().first().code}"
        else -> "无法连接更新服务器，请检查网络"
    }
}
