package io.github.jackwener.dsh.core.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

internal enum class PeerProduct(val id: String, val packageName: String) {
    Browser("browser", "cn.jianbrowser.smartcookielab"),
    App("app", "cn.jianapp.offline");

    val manifestUrl get() = "https://jian.sugardot.top/updates/$id.json"

    fun parse(text: String): PeerRelease {
        val root = Json.parseToJsonElement(text).jsonObject
        require(root["schema"] == JsonPrimitive(1))
        val code = root.getValue("versionCode").jsonPrimitive.long
        val version = root.getValue("versionName").jsonPrimitive
        require(code > 0 && version.isString && version.content.matches(Regex("[0-9]+(?:[.][0-9]+){1,3}")))
        val name = version.content
        val apk = when (this) {
            Browser -> root.getValue("assets").jsonObject.getValue(UpdateManifest.ARM64)
            App -> root.getValue("apk")
        }.jsonObject
        val size = apk.getValue("size").jsonPrimitive.long
        val digest = apk.getValue("sha256").jsonPrimitive.content.lowercase()
        require(size in 1L until (2L shl 30) && digest.matches(Regex("[a-f0-9]{64}")))

        // Only the version enters the two known release paths. Ignore URLs supplied in JSON.
        val suffix = if (this == Browser) "-arm64" else ""
        val path = "releases/download/$id-v$name/jian-$id-$name$suffix.apk"
        val urls = listOf(
            "https://atomgit.com/yan450863-ui/jian-$id-releases/$path",
            "https://github.com/yan450863-ui/jian-$id/$path",
        )
        return PeerRelease(this, code, name, ReleaseAsset(size, digest, urls, "apk"))
    }
}

// Both official Jian APKs use this public signing certificate, independent of the remote manifest.
private val peerCertificate = "77:33:D5:DC:51:94:9B:A5:6F:B4:98:1B:C4:93:DA:BF:FB:E2:04:34:50:11:3B:34:D1:9C:2B:A9:4A:93:39:10"
    .replace(":", "").lowercase()

internal data class PeerRelease(val product: PeerProduct, val code: Long, val name: String, val asset: ReleaseAsset) {
    fun verdict(pkg: String?, versionCode: Long?, signers: Signers?, installedCode: Long) =
        ApkCheck.verdict(pkg, versionCode, signers, product.packageName, installedCode, code,
            Signers(setOf(peerCertificate), listOf(peerCertificate)))
}
