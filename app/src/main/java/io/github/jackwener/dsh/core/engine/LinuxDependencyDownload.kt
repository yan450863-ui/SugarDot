package io.github.jackwener.dsh.core.engine

import android.content.Context
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.core.update.ATOM_ASSETS
import io.github.jackwener.dsh.core.update.AllSourcesFailed
import io.github.jackwener.dsh.core.update.DigestMismatch
import io.github.jackwener.dsh.core.update.HttpUpdateNet
import io.github.jackwener.dsh.core.update.ReleaseAsset
import io.github.jackwener.dsh.core.update.ReleaseDownloader
import io.github.jackwener.dsh.core.update.updateSigningKeys
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException

/** The independent Linux channel takes precedence over the signed snapshot in an app release. */
internal object LinuxDependencyDownload {
    private const val RESERVE = 128L * 1024 * 1024

    internal fun artifactFor(abi: String): ReleaseAsset? =
        if (abi == LinuxV2Manifest.ABI) ReleaseAsset(
            102_925_797L, "5718e2d02e44e62a7d61187dbc23d114ba83e27b8ce9ab7bc158fac6e3ffffe0",
            listOf(LinuxV2Manifest.URL), "zip",
        ) else null

    // The official v4.1.11 mirror carries this exact ZIP. A new Linux release needs its own verified mirror.
    internal fun withMirror(asset: ReleaseAsset): ReleaseAsset {
        if (asset != artifactFor(LinuxV2Manifest.ABI)) return asset
        val mirror = "$ATOM_ASSETS/v4.1.11/" + LinuxV2Manifest.URL.substringAfterLast('/')
        return asset.copy(urls = asset.urls + mirror)
    }

    private fun compatibleAsset(context: Context): ReleaseAsset? = runCatching {
        if (LinuxRuntimeInstaller.runtimeAbi(context) != LinuxV2Manifest.ABI) return null
        LinuxV2Manifest.forMaintenance(context).download
    }.getOrNull()

    internal fun fetchIndex(request: (String, String) -> String): String = try {
        request(LinuxV2Manifest.INDEX_URL, "application/json")
    } catch (_: IOException) {
        try {
            request("$ATOM_ASSETS/v4.2.0/linux-v2.json", "application/octet-stream")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw LinuxV2Exception("无法获取 Linux v2 更新清单，请检查网络后重试。当前环境未更改。", error)
        }
    }

    fun checkUpdate(context: Context): LinuxV2Manifest? {
        val current = LinuxV2Manifest.active(context)
        val net = HttpUpdateNet("SugarDot/${BuildConfig.VERSION_NAME}", 8_000, 12_000)
        val raw = fetchIndex(net::text)
        val candidate = try {
            LinuxV2Manifest.parseIndex(raw, updateSigningKeys(context))
        } catch (error: Exception) {
            throw LinuxV2Exception("Linux v2 更新清单校验失败，已停止更新。", error)
        }
        return candidate.takeIf { LinuxV2Manifest.revision(it.release) > LinuxV2Manifest.revision(current.release) }
    }

    fun isAvailable(context: Context): Boolean = compatibleAsset(context) != null

    /** Call on an IO dispatcher. The returned cache file still has to go through the importer's
     * embedded, architecture-specific manifest and layer validation before it can be installed. */
    suspend fun download(context: Context, onProgress: (Long, Long) -> Unit, target: LinuxV2Manifest? = null): File {
        val asset = target?.download ?: compatibleAsset(context)
            ?: throw IOException("没有与当前应用和设备匹配的在线依赖包，请从本地导入")
        val dir = File(context.cacheDir, "linux-v2-download")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("无法创建 Linux 依赖下载目录")
        val downloader = ReleaseDownloader(HttpUpdateNet("SugarDot/${BuildConfig.VERSION_NAME}"))
        val existing = maxOf(downloader.partFile(dir, asset).length(), downloader.finalFile(dir, asset).length())
        if (dir.usableSpace < (asset.size - existing.coerceIn(0, asset.size)).coerceAtLeast(0) + RESERVE) {
            throw IOException("下载 Linux 依赖所需的存储空间不足")
        }
        return try {
            downloader.download(withMirror(asset), dir, onProgress)
        } catch (e: AllSourcesFailed) {
            if (e.failures.any { it.second is DigestMismatch }) {
                throw IOException("下载的 Linux 依赖包校验失败，请重试或从本地导入")
            }
            throw IOException("无法下载 Linux v2 依赖包，请检查网络后重试或从本地导入")
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw IOException("无法保存 Linux v2 依赖包，请检查存储空间后重试", e)
        }
    }
}
