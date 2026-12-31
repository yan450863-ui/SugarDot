package io.github.jackwener.dsh.core.engine

import android.content.Context
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.core.update.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.PublicKey

/** The APK owns the installer and layout. Signed updates can only replace compatible inputs. */
internal data class KitSources(val revision: Int, val parts: Map<String, ReleaseAsset>) {
    val size = parts.values.sumOf { it.size }
    val displayVersion get() = if (revision == BASE) "V2" else "V2." + (revision - BASE)

    companion object {
        const val BASE = 2
        const val FILE = "android-kit-v2.json"
        const val INDEX = "https://github.com/yan450863-ui/SugarDot/releases/latest/download/$FILE"
        private val hosts = setOf("dl.google.com", "downloads.gradle.org", "services.gradle.org", "deb.debian.org",
            "mirrors.tuna.tsinghua.edu.cn", "github.com")
        private val digest = Regex("[0-9a-f]{64}")
        private val name = Regex("[a-z0-9][a-z0-9._-]{0,79}")

        fun bundled(context: Context) = parse(Json.parseToJsonElement(
            context.assets.open(FILE).bufferedReader().use { it.readText() }).jsonObject, BuildConfig.VERSION_CODE)

        fun verify(raw: String, keys: List<PublicKey>, base: KitSources, code: Int): KitSources {
            val plan = parse(verifiedUpdatePayload(raw, keys), code)
            require(plan.parts.keys == base.parts.keys && plan.revision >= base.revision)
            require(plan.revision != base.revision || plan == base)
            return plan
        }

        internal fun parse(data: JsonObject, code: Int): KitSources {
            require(data["kind"] == JsonPrimitive("sugardot-android-kit-v2") && data["abi"] == JsonPrimitive("arm64-v8a"))
            val revision = data.getValue("revision").jsonPrimitive.int
            require(revision in BASE..99999)
            if (data.getValue("minCode").jsonPrimitive.int !in 1..code) throw KitAppUpdateRequired()
            val parts = linkedMapOf<String, ReleaseAsset>()
            for (row in data.getValue("components").jsonArray) {
                val part = row.jsonObject
                val file = part.getValue("file").jsonPrimitive.content
                val size = part.getValue("size").jsonPrimitive.long
                val hash = part.getValue("sha256").jsonPrimitive.content
                val urls = part.getValue("urls").jsonArray.map { it.jsonPrimitive.content }
                require(name.matches(file) && file !in parts && digest.matches(hash) && size in 1..(256L shl 20))
                require(urls.size in 1..3 && urls.all { source ->
                    val uri = URI(source)
                    uri.scheme == "https" && uri.host in hosts && uri.userInfo == null && uri.port == -1 &&
                        uri.fragment == null && uri.query == null && uri.normalize() == uri &&
                        (uri.host != "github.com" || uri.path.startsWith("/Commit451/android-arm-build-tools/releases/download/"))
                })
                parts[file] = ReleaseAsset(size, hash, urls, "bin")
            }
            require(parts.size in 1..64 && parts.values.sumOf { it.size } <= (768L shl 20))
            return KitSources(revision, parts)
        }
    }
}

internal class KitAppUpdateRequired : IOException("请先更新 SugarDot，再更新编程工具。")

internal fun moduleIndex(url: String, previous: String, request: (String, String) -> String): String = try {
    request(url, "application/octet-stream")
} catch (e: UpdateHttpException) {
    if (e.code != 404 || url == previous) throw e
    request(previous, "application/octet-stream")
}

internal fun atomModuleIndex(file: String, request: (String, String) -> String): String {
    val release = Json.parseToJsonElement(request(ATOM_INDEX, "application/json")).jsonObject
    val tag = release.getValue("tag_name").jsonPrimitive.content
    require(tag.matches(Regex("v[0-9]+[.][0-9]+[.][0-9]+")) && release["prerelease"] == JsonPrimitive(false))
    require((release["draft"] ?: JsonPrimitive(false)) == JsonPrimitive(false))
    return moduleIndex("$ATOM_ASSETS/$tag/$file", "$ATOM_ASSETS/v4.2.0/$file", request)
}

internal object KitDownload {
    private fun directory(context: Context) = File(context.cacheDir, "android-kit-download")
    fun clear(context: Context) = LinuxFsOps.removeTree(directory(context))

    fun latest(context: Context, base: KitSources): KitSources {
        val net = HttpUpdateNet("SugarDot/" + BuildConfig.VERSION_NAME, 8_000, 15_000)
        val keys = updateSigningKeys(context)
        fun verify(raw: String) = KitSources.verify(raw, keys, base, BuildConfig.VERSION_CODE)
        try {
            val previous = KitSources.INDEX.replace("/latest/download/", "/download/v4.2.0/")
            return verify(moduleIndex(KitSources.INDEX, previous, net::text))
        } catch (e: KitAppUpdateRequired) { throw e }
        catch (_: Exception) { /* Try the second official repository with the same signature check. */ }
        try {
            return verify(atomModuleIndex(KitSources.FILE, net::text))
        } catch (e: KitAppUpdateRequired) { throw e }
        catch (e: Exception) { throw IOException("无法获取有效的编程工具更新清单，请稍后重试。", e) }
    }

    fun cached(context: Context, plan: KitSources) = present(directory(context), plan).values.sum()
    private fun present(root: File, plan: KitSources) = plan.parts.entries.associate { (name, part) ->
        val dir = File(root, name)
        name to (maxOf(File(dir, part.sha256 + ".bin").length(), File(dir, part.sha256 + ".part").length())
            .takeIf { it in 0..part.size } ?: 0L)
    }.toMutableMap()

    suspend fun fetch(context: Context, plan: KitSources, progress: (Long, Long) -> Unit): Map<String, File> {
        val root = directory(context)
        check(root.isDirectory || root.mkdirs()) { "无法创建编程工具下载目录" }
        val remaining = plan.size - cached(context, plan)
        check(root.usableSpace >= remaining + plan.size + (1400L shl 20)) {
            "安装编程工具空间不足，请预留 3 GB 空间。"
        }
        return fetch(root, plan, ReleaseDownloader(HttpUpdateNet("SugarDot/" + BuildConfig.VERSION_NAME, 12_000, 90_000), retries = 1), progress)
    }

    internal suspend fun fetch(root: File, plan: KitSources, downloader: ReleaseDownloader,
        progress: (Long, Long) -> Unit): Map<String, File> = coroutineScope {
        val counts = present(root, plan)
        val slots = Semaphore(3)
        plan.parts.map { (name, part) -> async(Dispatchers.IO) {
            slots.withPermit {
                currentCoroutineContext().ensureActive()
                try {
                    // ReleaseDownloader prunes obsolete files, hence one cache slot per component.
                    name to downloader.download(part, File(root, name)) { done, _ ->
                        synchronized(counts) {
                            counts[name] = done
                            progress(counts.values.sum(), plan.size)
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: AllSourcesFailed) {
                    val reason = if (e.failures.any { it.second is DigestMismatch }) "校验失败" else "下载失败"
                    throw IOException("$name $reason。已保留其他组件，重试可继续下载。", e)
                }
            }
        } }.awaitAll().toMap()
    }
}
