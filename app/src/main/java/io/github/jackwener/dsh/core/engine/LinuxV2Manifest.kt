package io.github.jackwener.dsh.core.engine

import android.content.Context
import io.github.jackwener.dsh.core.update.ReleaseAsset
import io.github.jackwener.dsh.core.update.Sha256
import io.github.jackwener.dsh.core.update.updateSigningKeys
import io.github.jackwener.dsh.core.update.verifiedUpdatePayload
import kotlinx.serialization.json.*
import net.i2p.crypto.eddsa.EdDSAEngine
import net.i2p.crypto.eddsa.EdDSAPublicKey
import net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable
import net.i2p.crypto.eddsa.spec.EdDSAPublicKeySpec
import java.math.BigInteger
import java.io.File
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Base64

internal data class LinuxV2File(
    val name: String, val size: Long, val sha256: String,
    val unpackedSize: Long = 0, val entries: Int = 0,
)

internal class LinuxV2Manifest(
    val identity: String,
    val layers: List<LinuxV2File>,
    metadata: List<LinuxV2File>,
    val download: ReleaseAsset,
    val release: String = RELEASE,
    val index: String? = null,
) {
    val files = (metadata + layers).associateBy { "$ROOT/${it.name}" }

    companion object {
        const val ROOT = "linux-v2"
        const val ABI = "arm64-v8a"
        const val RELEASE = "4.0.0"
        const val INDEX_FILE = ".linux-v2-index.json"
        const val INDEX_LIMIT = 96 * 1024
        private const val PROJECT = "yan450863-ui/SugarDot"
        private val versionPattern = Regex("""(?:0|[1-9]\d{0,5})(?:\.(?:0|[1-9]\d{0,5})){2}""")

        fun revision(version: String): Long {
            require(versionPattern.matches(version))
            return version.split('.').fold(0L) { value, part -> value * 1_000_000L + part.toLong() }
        }

        const val INDEX_URL = "https://github.com/$PROJECT/releases/download/linux-v2/linux-v2.json"

        fun parseIndex(raw: String, keys: List<PublicKey>): LinuxV2Manifest {
            require(raw.toByteArray().size <= INDEX_LIMIT)
            val entries = Json.parseToJsonElement(raw).jsonObject
            require(entries.keys == setOf("manifest.json", "manifest.json.sig", "layers.json", "download.json"))
            return verify(ABI, keys, raw) { name ->
                val field = entries.getValue(name).jsonPrimitive
                require(field.isString)
                Base64.getDecoder().decode(field.content)
            }
        }

        fun active(context: Context): LinuxV2Manifest {
            val root = File(context.filesDir, ROOT)
            val runtime = File(root, "runtime")
            val file = File(runtime, INDEX_FILE)
            if (LinuxFsOps.lstat(root) != FileKind.DIRECTORY || LinuxFsOps.lstat(runtime) != FileKind.DIRECTORY ||
                LinuxFsOps.lstat(file) == FileKind.NONE) return load(context)
            if (LinuxFsOps.lstat(file) != FileKind.FILE || file.length() !in 1L..INDEX_LIMIT.toLong()) {
                throw LinuxV2Exception("Linux v2 更新清单已损坏，请运行修复后重试")
            }
            return try { parseIndex(file.readText(), updateSigningKeys(context)) }
            catch (error: Exception) { throw LinuxV2Exception("Linux v2 更新清单签名无效，请运行修复后重试", error) }
        }

        // Only explicit repair/import may rebuild from the signed APK assets. Runtime and
        // update checks must reject a damaged installed index instead of assuming a version.
        fun forMaintenance(context: Context): LinuxV2Manifest = try {
            active(context)
        } catch (_: LinuxV2Exception) {
            load(context)
        }

        private const val ARCHIVE = "DSH-Linux-Dependencies-v2-$ABI.zip"
        const val URL = "https://github.com/$PROJECT/releases/download/v$RELEASE/$ARCHIVE"
        private const val UPSTREAM = "2026.11.26-2"
        private const val MAX_SIZE = 256L * 1024 * 1024
        private val hex = Regex("[0-9a-f]{64}")
        private const val PUBLIC_KEY = "RZAmCAbwfFeuxZ4JVxXsgYDS49uOycb4bnjt4DoW00w="
        private val ed25519Order = BigInteger.ONE.shiftLeft(252)
            .add(BigInteger("27742317777372353535851937790883648493"))

        fun load(context: Context): LinuxV2Manifest {
            val abi = LinuxRuntimeInstaller.runtimeAbi(context)
            if (abi != ABI) throw LinuxV2Exception("Linux v2 仅支持 ARM64，当前设备 ABI 为 $abi")
            return try {
                verify(abi, updateSigningKeys(context)) { name ->
                    context.assets.open("$ROOT/$name").use { it.readBytes() }
                }
            } catch (e: Exception) {
                throw LinuxV2Exception("Linux v2 清单或签名校验失败，请检查应用版本", e)
            }
        }

        /** The detached ZIP digest is bound to the exact signed layer manifest inside the ZIP. */
        internal fun verify(abi: String, keys: List<PublicKey>, index: String? = null, read: (String) -> ByteArray): LinuxV2Manifest {
            require(abi == ABI)
            val assets = listOf("manifest.json", "manifest.json.sig", "layers.json").associateWith(read)
            val metadata = assets.map { (name, bytes) -> LinuxV2File(name, bytes.size.toLong(), Sha256.of(bytes.inputStream())) }
            val identity = metadata.single { it.name == "layers.json" }.sha256
            fun signed(kind: String, bytes: ByteArray): JsonObject {
                val value = verifiedUpdatePayload(bytes.decodeToString(), keys)
                require(value["kind"] == JsonPrimitive("sugardot-linux-$kind"))
                require(value["version"] == JsonPrimitive("v2"))
                require(value["abi"] == JsonPrimitive(abi))
                return value
            }
            val layers = signed("layers", assets.getValue("layers.json"))
            val download = signed("download", read("download.json"))
            val release = layers.getValue("release").jsonPrimitive.also { require(it.isString) }.content
            require(download["release"] == JsonPrimitive(release))
            require(if (index == null) release == RELEASE else revision(release) >= revision(RELEASE))
            val url = "https://github.com/$PROJECT/releases/download/v$release/$ARCHIVE"
            require(download["layersSha256"] == JsonPrimitive(identity))
            require(download["file"] == JsonPrimitive(ARCHIVE) && download["url"] == JsonPrimitive(url))
            val asset = ReleaseAsset(download.number("size", MAX_SIZE), download.digest(), listOf(url), "zip")
            val base = layers.getValue("base").jsonObject.layer("base-$abi.tar.zst")
            val python = layers.getValue("python").jsonObject.layer("python-$abi.tar.zst")
            val overhead = asset.size - base.size - python.size - metadata.sumOf { it.size }
            require(overhead in 1..65536L)

            val upstream = assets.getValue("manifest.json")
            require(signatureIsValid(upstream, assets.getValue("manifest.json.sig").decodeToString().trim()))
            val document = Json.parseToJsonElement(upstream.decodeToString()).jsonObject
            require(document["schemaVersion"] == JsonPrimitive(1) && document["releaseId"] == JsonPrimitive(UPSTREAM))
            val original = document.getValue("archs").jsonObject.getValue(abi).jsonObject.getValue("layers")
                .jsonArray.map { it.jsonObject }.single { it["name"] == JsonPrimitive("base") }
            require(original["compression"] == JsonPrimitive("zstd"))
            require(original.layer("dsh-runtime-${base.name}").copy(name = base.name) == base)
            return LinuxV2Manifest(identity, listOf(base, python), metadata, asset, release, index)
        }

        private fun JsonObject.digest() = getValue("sha256").jsonPrimitive.let {
            require(it.isString && hex.matches(it.content))
            it.content
        }

        private fun JsonObject.number(name: String, max: Long) = getValue(name).jsonPrimitive.let {
            require(!it.isString && it.long in 1..max)
            it.long
        }

        private fun JsonObject.layer(name: String): LinuxV2File {
            require(get("file") == JsonPrimitive(name))
            return LinuxV2File(name, number("size", MAX_SIZE), digest(),
                number("unpackedSize", 2L * 1024 * 1024 * 1024), number("entries", 250_000).toInt())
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
    }
}
