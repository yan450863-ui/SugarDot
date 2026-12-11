package io.github.jackwener.dsh.core.engine

import android.content.Context
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.core.update.AllSourcesFailed
import io.github.jackwener.dsh.core.update.DigestMismatch
import io.github.jackwener.dsh.core.update.HttpUpdateNet
import io.github.jackwener.dsh.core.update.ReleaseAsset
import io.github.jackwener.dsh.core.update.ReleaseDownloader
import io.github.jackwener.dsh.core.update.Sha256
import java.io.File
import java.io.IOException

/** Public ARM64 v1 bundle from the publisher's stable release. Keep pinned to a compatible release,
 * not "latest": APK/runtime update schedules and dependency versions can be different. */
internal object LinuxDependencyDownload {
    private const val NAME = "DSH-Linux-Dependencies-v1-arm64-v8a.zip"
    private const val URL = "https://github.com/yan450863-ui/SugarDot/releases/download/v3.1.8/$NAME"
    private const val SHA = "df48db6d5dc5702a72d6e84e43580d86f4fa259cc4aca9dbe4803ce4588911da"
    private const val SIZE = 101_201_179L
    private const val RESERVE = 128L * 1024 * 1024
    private val manifests = mapOf(
        "manifest.json" to "41444c9881b6d9deee935db40999da0d05d7c2adb3410b7a92e895cf3515a345",
        "manifest.json.sig" to "3c2611595f764fe978c67763d31ec9fc9bab5321d612839d8c292ba6e6671a7f",
        "python-layers.json" to "244c2119ba36c969944a7881d2a52b2b600c1070ca985a147866b85889898174",
    )

    internal fun artifactFor(abi: String): ReleaseAsset? =
        if (abi == "arm64-v8a") ReleaseAsset(SIZE, SHA, listOf(URL), "zip") else null

    /** Hide the download option in debug/custom/future builds with different embedded layers. */
    private fun compatibleAsset(context: Context): ReleaseAsset? = runCatching {
        val asset = artifactFor(LinuxRuntimeInstaller.runtimeAbi(context)) ?: return null
        asset.takeIf {
            manifests.all { (name, expected) ->
                context.assets.open("linux-runtime/$name").use(Sha256::of) == expected
            }
        }
    }.getOrNull()

    fun isAvailable(context: Context): Boolean = compatibleAsset(context) != null

    /** Call on an IO dispatcher. The returned cache file still has to go through the importer's
     * embedded, architecture-specific manifest and layer validation before it can be installed. */
    suspend fun download(context: Context, onProgress: (Long, Long) -> Unit): File {
        val asset = compatibleAsset(context)
            ?: throw IOException("没有与当前应用和设备匹配的在线依赖包，请从本地导入")
        val dir = File(context.cacheDir, "linux-dependency-download")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("无法创建 Linux 依赖下载目录")
        val downloader = ReleaseDownloader(HttpUpdateNet("SugarDot/${BuildConfig.VERSION_NAME}"))
        val existing = maxOf(downloader.partFile(dir, asset).length(), downloader.finalFile(dir, asset).length())
        if (dir.usableSpace < (asset.size - existing.coerceIn(0, asset.size)).coerceAtLeast(0) + RESERVE) {
            throw IOException("下载 Linux 依赖所需的存储空间不足")
        }
        return try {
            downloader.download(asset, dir, onProgress)
        } catch (e: AllSourcesFailed) {
            if (e.failures.any { it.second is DigestMismatch }) {
                throw IOException("下载的 Linux 依赖包校验失败，请重试或从本地导入")
            }
            throw IOException("无法从 GitHub 下载 Linux 依赖包，请检查网络后重试或从本地导入")
        }
    }
}
