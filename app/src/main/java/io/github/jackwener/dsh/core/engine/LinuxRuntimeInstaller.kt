package io.github.jackwener.dsh.core.engine

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.StatFs
import com.github.luben.zstd.ZstdInputStream
import net.i2p.crypto.eddsa.EdDSAEngine
import net.i2p.crypto.eddsa.EdDSAPublicKey
import net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable
import net.i2p.crypto.eddsa.spec.EdDSAPublicKeySpec
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.math.BigInteger
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

internal class LinuxDependencyMissingException : IOException("请先导入此版本对应的 Linux 依赖包")

internal object LinuxRuntimeInstaller {
    private const val RELEASE = "2026.11.26-2"
    private const val PYTHON_RELEASE = "python-2026-11-29-1"
    private const val PYTHON_MANIFEST_SHA256 = "244c2119ba36c969944a7881d2a52b2b600c1070ca985a147866b85889898174"
    private const val ASSETS = "linux-runtime"
    private const val MARKER = ".dsh-base-installed"
    private const val SPACE_RESERVE = 128L * 1024 * 1024
    private const val PACKAGE_MARKER = ".package-imported"
    private const val PUBLIC_KEY = "RZAmCAbwfFeuxZ4JVxXsgYDS49uOycb4bnjt4DoW00w="
    private val ed25519Order = BigInteger.ONE.shiftLeft(252)
        .add(BigInteger("27742317777372353535851937790883648493"))

    @Synchronized
    fun install(context: Context): File {
        val layers = loadLayers(context)
        val base = layers.base
        val python = layers.python
        val installation = layers.identity
        val parent = File(context.filesDir, "linux-runtime")
        if (LinuxFsOps.lstat(parent) == FileKind.NONE && !parent.mkdirs()) {
            throw IOException("无法创建 Linux 运行环境目录")
        }
        if (LinuxFsOps.lstat(parent) != FileKind.DIRECTORY) {
            throw IOException("Linux 运行环境目录无效")
        }
        return RandomAccessFile(File(parent, ".install-lock"), "rw").use { lock ->
            lock.channel.lock().use install@{
                val rootfs = File(parent, layers.directoryName)
                if (isInstalled(rootfs, installation)) return@install rootfs
                val packages = packageDirectory(context, layers)
                if (!packageImported(packages, layers)) throw LinuxDependencyMissingException()
                val staged = File(parent, ".installing")
                LinuxFsOps.removeTree(staged)
                if (StatFs(parent.path).availableBytes < base.unpackedSize + python.unpackedSize + SPACE_RESERVE) {
                    throw IOException("Linux 运行环境安装空间不足")
                }
                verifyArchive(packages, base)
                verifyArchive(packages, python)
                if (!staged.mkdir()) throw IOException("无法创建 Linux 运行环境安装目录")
                try {
                    extract(packages, base, staged)
                    extract(packages, python, staged)
                    installPython(context, staged, python.packages)
                    if (!hasRuntime(staged)) {
                        throw IOException("Linux 运行环境解包结果不完整")
                    }
                    File(staged, MARKER).writeText(installation)
                    LinuxFsOps.removeTree(rootfs)
                    if (!staged.renameTo(rootfs)) throw IOException("无法启用 Debian 运行环境")
                } finally {
                    LinuxFsOps.removeTree(staged)
                }
                rootfs
            }
        }
    }

    fun isPackageAvailable(context: Context): Boolean = runCatching {
        val layers = loadLayers(context)
        isInstalled(File(context.filesDir, "linux-runtime/${layers.directoryName}"), layers.identity) ||
            packageImported(packageDirectory(context, layers), layers)
    }.getOrDefault(false)

    @Synchronized
    fun importPackage(context: Context, uri: Uri, onProgress: (copiedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }) {
        val layers = loadLayers(context)
        val expected = linkedMapOf<String, Layer>()
        for (name in listOf("manifest.json", "manifest.json.sig", "python-layers.json")) {
            val bytes = context.assets.open("$ASSETS/$name").use { it.readBytes() }
            expected["$ASSETS/$name"] = Layer("$ASSETS/$name", sha256(bytes), bytes.size.toLong(), 0, 0)
        }
        expected[layers.base.asset] = layers.base
        expected[layers.python.asset] = layers.python
        val totalBytes = expected.values.sumOf { it.size }
        val runtimeParent = File(context.filesDir, "linux-runtime").apply { mkdirs() }
        val packagesParent = File(context.filesDir, "linux-packages").apply { mkdirs() }
        check(LinuxFsOps.lstat(runtimeParent) == FileKind.DIRECTORY &&
            LinuxFsOps.lstat(packagesParent) == FileKind.DIRECTORY) { "Linux 运行环境目录无效" }
        RandomAccessFile(File(runtimeParent, ".install-lock"), "rw").use { lock ->
            lock.channel.lock().use {
                if (StatFs(packagesParent.path).availableBytes < totalBytes + SPACE_RESERVE) {
                    throw IOException("Linux 依赖包导入空间不足")
                }
                val staged = File(packagesParent, ".importing")
                LinuxFsOps.removeTree(staged)
                check(staged.mkdir()) { "无法创建 Linux 依赖包临时目录" }
                try {
                    val source = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取选择的依赖包")
                    var copiedBytes = 0L
                    val seen = HashSet<String>()
                    var entries = 0
                    source.buffered().use { stream ->
                        ZipInputStream(stream).use { zip ->
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                if (++entries > expected.size + 1 || !seen.add(entry.name)) {
                                    throw IOException("Linux 依赖包含重复或过多条目")
                                }
                                if (entry.isDirectory) {
                                    if (entry.name != "$ASSETS/" || zip.read() != -1) {
                                        throw IOException("Linux 依赖包目录无效")
                                    }
                                } else {
                                    val layer = expected[entry.name] ?: throw IOException("Linux 依赖包包含不适用的文件")
                                    val target = File(staged, entry.name.removePrefix("$ASSETS/"))
                                    val digest = MessageDigest.getInstance("SHA-256")
                                    var size = 0L
                                    val buffer = ByteArray(64 * 1024)
                                    target.outputStream().use { output ->
                                        while (true) {
                                            val count = zip.read(buffer)
                                            if (count < 0) break
                                            size += count
                                            if (size > layer.size) throw IOException("Linux 依赖包文件超出预期大小")
                                            digest.update(buffer, 0, count)
                                            output.write(buffer, 0, count)
                                            copiedBytes += count
                                            onProgress(copiedBytes, totalBytes)
                                        }
                                    }
                                    if (size != layer.size || hex(digest.digest()) != layer.sha256) {
                                        throw IOException("Linux 依赖包与当前应用不匹配或已损坏")
                                    }
                                }
                                zip.closeEntry()
                            }
                        }
                    }
                    if (!seen.containsAll(expected.keys)) throw IOException("Linux 依赖包缺少必要文件")
                    File(staged, PACKAGE_MARKER).writeText(layers.identity)
                    val destination = packageDirectory(context, layers)
                    LinuxFsOps.removeTree(destination)
                    check(staged.renameTo(destination)) { "无法保存 Linux 依赖包" }
                } finally {
                    LinuxFsOps.removeTree(staged)
                }
            }
        }
    }

    private fun packageDirectory(context: Context, layers: Layers) = File(context.filesDir, "linux-packages/${layers.directoryName}")

    private fun packageImported(directory: File, layers: Layers): Boolean {
        val marker = File(directory, PACKAGE_MARKER)
        return LinuxFsOps.lstat(directory) == FileKind.DIRECTORY &&
            LinuxFsOps.lstat(marker) == FileKind.FILE && marker.length() == layers.identity.length.toLong() &&
            marker.readText() == layers.identity && listOf(layers.base, layers.python).all { layer ->
                val file = File(directory, layer.asset.substringAfterLast('/'))
                LinuxFsOps.lstat(file) == FileKind.FILE && file.length() == layer.size
            }
    }

    private fun loadLayers(context: Context): Layers {
        val abi = runtimeAbi(context)
        return Layers(loadBase(context, abi), loadPython(context, abi))
    }

    private fun isInstalled(rootfs: File, installation: String): Boolean {
        if (LinuxFsOps.lstat(rootfs) != FileKind.DIRECTORY || !hasRuntime(rootfs)) return false
        val marker = File(rootfs, MARKER)
        return LinuxFsOps.lstat(marker) == FileKind.FILE && marker.length() == installation.length.toLong() &&
            marker.readText() == installation
    }

    private fun hasRuntime(rootfs: File): Boolean =
        File(rootfs, "opt/node/bin/node").isFile && File(rootfs, "usr/bin/python3.13").isFile

    private fun runtimeAbi(context: Context): String {
        val nativeArch = File(context.applicationInfo.nativeLibraryDir).name
        return when (nativeArch) {
            "arm64" -> "arm64-v8a"
            "x86_64" -> "x86_64"
            else -> Build.SUPPORTED_ABIS.firstOrNull()
                ?: throw IOException("手机没有可用的 ABI")
        }
    }

    private fun loadBase(context: Context, abi: String): Layer {
        val manifest = context.assets.open("$ASSETS/manifest.json").use { it.readBytes() }
        val signature = context.assets.open("$ASSETS/manifest.json.sig").bufferedReader().use { it.readText().trim() }
        if (!signatureIsValid(manifest, signature)) throw IOException("Linux 运行环境签名校验失败")
        val document = JSONObject(manifest.toString(Charsets.UTF_8))
        if (document.getInt("schemaVersion") != 1 || document.getString("releaseId") != RELEASE) {
            throw IOException("Linux 运行环境清单版本不匹配")
        }
        val layers = document.getJSONObject("archs").optJSONObject(abi)?.getJSONArray("layers")
            ?: throw IOException("Linux 运行环境不支持此手机的 ABI $abi")
        val layer = (0 until layers.length()).map(layers::getJSONObject).singleOrNull {
            it.getString("name") == "base" && it.getString("compression") == "zstd"
        } ?: throw IOException("Linux 运行环境清单缺少 Debian 镜像")
        return parseLayer(layer, "$ASSETS/base-$abi.tar.zst")
    }

    private fun loadPython(context: Context, abi: String): Layer {
        val manifest = context.assets.open("$ASSETS/python-layers.json").use { it.readBytes() }
        val hash = sha256(manifest)
        if (hash != PYTHON_MANIFEST_SHA256) throw IOException("Python 运行环境清单校验失败")
        val document = JSONObject(manifest.toString(Charsets.UTF_8))
        if (document.getInt("schemaVersion") != 1 || document.getString("releaseId") != PYTHON_RELEASE) {
            throw IOException("Python 运行环境清单版本不匹配")
        }
        val layer = document.getJSONObject("archs").optJSONObject(abi)
            ?: throw IOException("Python 运行环境不支持此手机的 ABI $abi")
        if (layer.getString("file") != "python-$abi.tar.zst") throw IOException("Python 镜像名称无效")
        val packages = layer.getJSONArray("packages")
        val ordered = (0 until packages.length()).map { index ->
            val item = packages.getJSONObject(index)
            val file = item.getString("file")
            if (!file.matches(Regex("[A-Za-z0-9.+_~-]+\\.deb"))) throw IOException("Python 软件包名称无效")
            val sha = item.getString("sha256")
            val size = item.getLong("size")
            if (!sha.matches(Regex("[0-9a-f]{64}")) || size <= 0) throw IOException("Python 软件包校验信息无效")
            DebianPackage(file, sha, size)
        }
        if (ordered.isEmpty() || ordered.size > 100 || ordered.distinctBy { it.file }.size != ordered.size) {
            throw IOException("Python 软件包列表无效")
        }
        return parseLayer(layer, "$ASSETS/python-$abi.tar.zst").copy(packages = ordered)
    }

    private fun parseLayer(layer: JSONObject, asset: String): Layer {
        val sha = layer.getString("sha256")
        val size = layer.getLong("size")
        val unpackedSize = layer.getLong("unpackedSize")
        val entries = layer.getInt("entries")
        if (!sha.matches(Regex("[0-9a-f]{64}")) || size <= 0 || unpackedSize <= 0 || entries <= 0) {
            throw IOException("Linux 运行环境清单内容无效")
        }
        return Layer(asset, sha, size, unpackedSize, entries)
    }

    private fun extract(packages: File, layer: Layer, target: File) {
        val stats = File(packages, layer.asset.substringAfterLast('/')).inputStream().buffered().use { archive ->
            ZstdInputStream(archive).buffered().use { tar ->
                TarExtractor(LinuxFsOps).extract(tar, target)
            }
        }
        if (stats.bytes != layer.unpackedSize || stats.entries != layer.entries) {
            throw IOException("Linux 运行环境解包结果与清单不一致")
        }
    }

    private fun installPython(context: Context, rootfs: File, packages: List<DebianPackage>) {
        val directory = File(rootfs, "opt/dsh-python/packages")
        if (directory.listFiles()?.map { it.name }?.toSet() != packages.map { it.file }.toSet()) {
            throw IOException("Python 依赖包的软件列表不完整")
        }
        for (item in packages) {
            verifyArchive(directory, Layer(item.file, item.sha256, item.size, 0, 0))
            installDebianPackage(context, rootfs, item.file)
        }
    }

    private fun installDebianPackage(context: Context, rootfs: File, file: String) {
        val command = listOf("/usr/bin/env", "DEBIAN_FRONTEND=noninteractive", "/usr/bin/dpkg", "--install",
            "/opt/dsh-python/packages/$file")
        val home = File(context.filesDir, "home").apply { mkdirs() }
        val started = LinuxEngineLauncher.startCommand(context, rootfs, command, home)
        val process = started.process
        val log = StringBuilder()
        fun record(line: String) = synchronized(log) {
            log.append(line).append('\n')
            if (log.length > 8_000) log.delete(0, log.length - 8_000)
        }
        val output = thread(name = "linux-python-output", isDaemon = true) {
            runCatching { process.inputStream.bufferedReader().useLines { lines -> lines.forEach(::record) } }
        }
        val error = thread(name = "linux-python-error", isDaemon = true) {
            runCatching { process.errorStream.bufferedReader().useLines { lines -> lines.forEach(::record) } }
        }
        try {
            process.outputStream.close()
            if (!process.waitFor(5, TimeUnit.MINUTES)) throw IOException("Python 离线安装超时")
            output.join(2_000)
            error.join(2_000)
            if (process.exitValue() != 0) {
                val detail = synchronized(log) { log.toString() }
                throw IOException("Python 离线安装失败\n$detail")
            }
        } finally {
            if (process.isAlive) {
                started.stop()
                if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly()
            }
        }
    }

    private fun signatureIsValid(manifest: ByteArray, signature: String): Boolean = runCatching {
        val rawSignature = Base64.getDecoder().decode(signature)
        if (rawSignature.size != 64 ||
            BigInteger(1, rawSignature.copyOfRange(32, 64).reversedArray()) >= ed25519Order
        ) return@runCatching false
        val curve = EdDSANamedCurveTable.getByName(EdDSANamedCurveTable.ED_25519)
        val key = EdDSAPublicKey(EdDSAPublicKeySpec(Base64.getDecoder().decode(PUBLIC_KEY), curve))
        EdDSAEngine(MessageDigest.getInstance(curve.hashAlgorithm)).run {
            initVerify(key)
            verifyOneShot(manifest, rawSignature)
        }
    }.getOrDefault(false)

    private fun verifyArchive(packages: File, base: Layer) {
        val hash = MessageDigest.getInstance("SHA-256")
        var size = 0L
        File(packages, base.asset.substringAfterLast('/')).inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                size += count
                if (size > base.size) throw IOException("Debian 镜像大小不匹配")
                hash.update(buffer, 0, count)
            }
        }
        if (size != base.size || hex(hash.digest()) != base.sha256) {
            throw IOException("Debian 镜像完整性校验失败")
        }
    }

    private fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private data class DebianPackage(val file: String, val sha256: String, val size: Long)

    private data class Layer(
        val asset: String,
        val sha256: String,
        val size: Long,
        val unpackedSize: Long,
        val entries: Int,
        val packages: List<DebianPackage> = emptyList(),
    )

    private data class Layers(val base: Layer, val python: Layer) {
        val identity: String get() = "${base.sha256}\n${python.sha256}"
        val directoryName: String get() = "base-${base.sha256}-python-${python.sha256}"
    }
}
