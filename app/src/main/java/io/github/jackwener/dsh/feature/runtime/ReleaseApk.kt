package io.github.jackwener.dsh.feature.runtime

import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import com.android.apksig.KeyConfig
import com.android.apksig.apk.ApkSigningBlockNotFoundException
import com.android.apksig.apk.ApkUtils
import com.android.apksig.util.DataSources
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.zip.ZipFile
import javax.crypto.EncryptedPrivateKeyInfo

internal class SigningProblem(val hint: String) : Exception(hint)
internal class SelectSigningAlias(val choices: List<String>) : Exception()
internal class ReleaseInfo(val packageName: String, val versionCode: Long)

internal object ReleaseApk {
    fun inspect(apk: File): ReleaseInfo {
        ZipFile(apk).use { zip ->
            val entries = zip.entries().asSequence()
            var manifests = 0
            for (entry in entries) {
                val name = entry.name.uppercase()
                if (name == "ANDROIDMANIFEST.XML") {
                    manifests++
                    if (entry.size !in 1L..(8L * 1024 * 1024)) throw SigningProblem("APK 清单大小异常。")
                }
                if (name.startsWith("META-INF/") && name.substringAfterLast('.') in setOf("SF", "RSA", "DSA", "EC"))
                    throw SigningProblem("APK 已含签名文件，请选择未签名的 release APK。")
            }
            if (manifests != 1) throw SigningProblem("未找到唯一的 AndroidManifest.xml，请检查 APK。")
        }
        return RandomAccessFile(apk, "r").use { file ->
            val source = DataSources.asDataSource(file)
            try {
                ApkUtils.findApkSigningBlock(source)
                throw SigningProblem("APK 已含签名块，请选择未签名的 release APK。")
            } catch (_: ApkSigningBlockNotFoundException) { /* unsigned */ }
            val manifest = ApkUtils.getAndroidManifest(source)
            if (ApkUtils.getDebuggableFromBinaryAndroidManifest(manifest.duplicate()))
                throw SigningProblem("检测到可调试应用，请先构建 release APK。")
            ReleaseInfo(ApkUtils.getPackageNameFromBinaryAndroidManifest(manifest.duplicate()),
                ApkUtils.getLongVersionCodeFromBinaryAndroidManifest(manifest.duplicate()))
        }
    }

    // No paths, URIs or passwords are passed to an external process. The only output is a new APK.
    fun sign(input: File, output: File, store: InputStream, storePass: CharArray, keyPass: CharArray, alias: String?): String {
        require(input.canonicalFile != output.canonicalFile && output.length() == 0L)
        val identity = try {
            readIdentity(store, storePass, if (keyPass.isEmpty()) storePass else keyPass, alias)
        } finally {
            storePass.fill(Char.MIN_VALUE)
            keyPass.fill(Char.MIN_VALUE)
        }
        val signer = ApkSigner.SignerConfig.Builder("RELEASE", KeyConfig.Jca(identity.key), identity.chain).build()
        ApkSigner.Builder(listOf(signer)).setInputApk(input).setOutputApk(output)
            .setDebuggableApkPermitted(false).setV1SigningEnabled(true).setV2SigningEnabled(true)
            .setV3SigningEnabled(true).setV4SigningEnabled(false).setLibraryPageAlignmentBytes(16384)
            .build().sign()
        val result = ApkVerifier.Builder(output).build().verify()
        val cert = identity.chain.first()
        if (!result.isVerified || !result.isVerifiedUsingV3Scheme || result.signerCertificates.singleOrNull() != cert)
            throw SigningProblem("未通过 APK 签名或证书校验，文件未导出。")
        return MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }
    }

    private class Identity(val key: PrivateKey, val chain: List<X509Certificate>)

    private fun choose(aliases: List<String>, alias: String?): String = when {
        aliases.isEmpty() -> throw SigningProblem("密钥库中没有可用于签名的私钥。")
        alias in aliases -> requireNotNull(alias)
        aliases.size == 1 && alias == null -> aliases.single()
        else -> throw SelectSigningAlias(aliases)
    }

    private fun readIdentity(input: InputStream, password: CharArray, keyPass: CharArray, alias: String?): Identity {
        if (password.isEmpty()) throw SigningProblem("请输入密钥库口令。")
        val bytes = ByteArray(4 * 1024 * 1024)
        try {
            var size = 0
            while (size < bytes.size) {
                val n = input.read(bytes, size, bytes.size - size)
                if (n < 0) break
                if (n == 0) throw SigningProblem("密钥库读取失败。")
                size += n
            }
            if (size == bytes.size) throw SigningProblem("请选择小于 4 MB 的个人密钥库。")
            if (size > 24 && DataInputStream(ByteArrayInputStream(bytes)).readInt() == 0xfeedfeed.toInt())
                return readJks(bytes, size, password, keyPass, alias)
            // Recent keytool versions may write PKCS#12 even when the file is named .jks.
            val store = KeyStore.getInstance("PKCS12")
            store.load(ByteArrayInputStream(bytes, 0, size), password)
            val selected = choose(store.aliases().asSequence().filter { store.isKeyEntry(it) && store.getCertificate(it) is X509Certificate }.toList(), alias)
            val key = store.getKey(selected, keyPass) as? PrivateKey ?: throw SigningProblem("所选条目没有私钥。")
            return Identity(key, store.getCertificateChain(selected).map { it as X509Certificate })
        } catch (e: SelectSigningAlias) { throw e }
        catch (e: SigningProblem) { throw e }
        catch (_: Exception) { throw SigningProblem("密钥库或私钥解锁失败，请检查两项口令、文件格式和系统支持的加密算法。") }
        finally { bytes.fill(0) }
    }

    // Android does not ship the desktop JKS provider. Read only standard keytool JKS v1/v2,
    // checking both the store integrity and the selected key's password before using JCA.
    private fun readJks(bytes: ByteArray, size: Int, password: CharArray, keyPass: CharArray, alias: String?): Identity {
        val digest = MessageDigest.getInstance("SHA-1") // fixed by the legacy JKS format
        fun passwordBytes(chars: CharArray) {
            for (ch in chars) {
                digest.update((ch.code ushr 8).toByte())
                digest.update(ch.code.toByte())
            }
        }
        passwordBytes(password)
        digest.update("Mighty Aphrodite".toByteArray(Charsets.US_ASCII))
        digest.update(bytes, 0, size - 20)
        require(MessageDigest.isEqual(digest.digest(), bytes.copyOfRange(size - 20, size)))
        val data = DataInputStream(ByteArrayInputStream(bytes, 4, size - 24))
        val version = data.readInt().also { require(it in 1..2) }
        fun blob(): ByteArray = ByteArray(data.readInt().also { require(it in 1..data.available()) }).also { data.readFully(it) }
        val factory = CertificateFactory.getInstance("X.509")
        fun certificate(): X509Certificate {
            if (version == 2) require(data.readUTF().equals("X.509", true))
            return factory.generateCertificate(ByteArrayInputStream(blob())) as X509Certificate
        }
        val entries = linkedMapOf<String, Pair<ByteArray, List<X509Certificate>>>()
        repeat(data.readInt().also { require(it in 0..4096) }) {
            val tag = data.readInt()
            val name = data.readUTF()
            data.readLong()
            when (tag) {
                1 -> {
                    val encrypted = blob()
                    val chain = List(data.readInt().also { require(it in 0..64) }) { certificate() }
                    if (chain.isNotEmpty()) entries[name] = encrypted to chain
                }
                2 -> certificate()
                else -> throw SigningProblem("不支持此 JKS 条目类型。")
            }
        }
        require(data.available() == 0)
        val (encrypted, chain) = entries.getValue(choose(entries.keys.toList(), alias))
        val info = EncryptedPrivateKeyInfo(encrypted)
        require(info.algName == "1.3.6.1.4.1.42.2.17.1.1" || info.algName.equals("JAVASOFT_JDKKeyProtector", true))
        val payload = info.encryptedData
        require(payload.size > 40)
        val pkcs8 = ByteArray(payload.size - 40)
        var block = payload.copyOfRange(0, 20)
        try {
            for (offset in pkcs8.indices step 20) {
                passwordBytes(keyPass)
                val previous = block
                block = digest.digest(previous)
                previous.fill(0)
                for (i in 0 until minOf(20, pkcs8.size - offset))
                    pkcs8[offset + i] = (payload[20 + offset + i].toInt() xor block[i].toInt()).toByte()
            }
            passwordBytes(keyPass)
            require(MessageDigest.isEqual(digest.digest(pkcs8), payload.copyOfRange(payload.size - 20, payload.size)))
            val key = KeyFactory.getInstance(chain.first().publicKey.algorithm).generatePrivate(PKCS8EncodedKeySpec(pkcs8))
            return Identity(key, chain)
        } finally {
            pkcs8.fill(0)
            block.fill(0)
        }
    }
}
