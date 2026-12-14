package io.github.jackwener.dsh.core.backup

import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Versioned PBKDF2-HMAC-SHA256 / AES-256-GCM archive envelope. */
object BackupArchive {
    private val magic = "SDOTBK01".toByteArray(Charsets.US_ASCII)
    private const val ITERATIONS = 210_000
    const val MAX_BYTES = 2L * 1024 * 1024 * 1024

    /** Both directions count backup.json as well as all expanded project files. */
    internal fun expandedSize(previous: Long, bytes: Long): Long {
        require(previous in 0..MAX_BYTES && bytes in 0..(MAX_BYTES - previous)) { "备份展开后超过 2 GiB" }
        return previous + bytes
    }

    fun encrypt(input: InputStream, output: OutputStream, phrase: kotlin.CharArray) {
        require(phrase.size >= 8) { "备份密码至少需要 8 个字符" }
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val header = magic + salt + iv
        val cipher = cipher(Cipher.ENCRYPT_MODE, phrase, salt, iv, header)
        output.write(header)
        CipherOutputStream(output, cipher).use { copyLimited(input, it) }
    }

    fun decrypt(input: InputStream, output: OutputStream, phrase: kotlin.CharArray) {
        val header = ByteArray(36)
        var offset = 0
        while (offset < header.size) {
            val count = input.read(header, offset, header.size - offset)
            require(count > 0) { "备份文件不完整" }
            offset += count
        }
        require(header.copyOfRange(0, 8).contentEquals(magic)) { "请选择 SugarDot 加密备份" }
        val cipher = cipher(Cipher.DECRYPT_MODE, phrase, header.copyOfRange(8, 24), header.copyOfRange(24, 36), header)
        try { CipherInputStream(input, cipher).use { copyLimited(it, output) } }
        catch (failure: Exception) { throw IllegalArgumentException("密码不正确，或备份已损坏", failure) }
    }

    private fun cipher(mode: Int, phrase: kotlin.CharArray, salt: ByteArray, iv: ByteArray, header: ByteArray): Cipher {
        val spec = PBEKeySpec(phrase, salt, ITERATIONS, 256)
        val bytes = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(bytes, "AES"), GCMParameterSpec(128, iv))
                updateAAD(header)
            }
        } finally { bytes.fill(0) }
    }

    internal fun copyLimited(input: InputStream, output: OutputStream, limit: Long = MAX_BYTES): Long {
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return total
            total += count
            require(total <= limit) { "备份超过大小限制" }
            output.write(buffer, 0, count)
        }
    }
}
