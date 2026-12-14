package io.github.jackwener.dsh.core.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class BackupArchiveTest {
    @Test fun `metadata and files share one expanded size budget in either order`() {
        val limit = BackupArchive.MAX_BYTES
        val metadata = 32L * 1024 * 1024
        assertEquals(limit, BackupArchive.expandedSize(metadata, limit - metadata))
        assertEquals(limit, BackupArchive.expandedSize(limit - metadata, metadata))
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.expandedSize(metadata, limit - metadata + 1) }
        assertThrows(IllegalArgumentException::class.java) { BackupArchive.expandedSize(limit, Long.MAX_VALUE) }
    }

    private val phrase = "synthetic-backup-phrase".toCharArray()
    private fun encrypt(text: String) = ByteArrayOutputStream().also {
        BackupArchive.encrypt(ByteArrayInputStream(text.toByteArray()), it, phrase)
    }.toByteArray()
    private fun decrypt(bytes: ByteArray, pass: kotlin.CharArray = phrase) = ByteArrayOutputStream().also {
        BackupArchive.decrypt(ByteArrayInputStream(bytes), it, pass)
    }.toString("UTF-8")

    @Test fun `encrypted backups round trip with fresh nonces`() {
        val text = "合成对话与项目数据\n".repeat(500)
        val first = encrypt(text)
        val second = encrypt(text)
        assertFalse(first.contentEquals(second))
        assertFalse(String(first, Charsets.ISO_8859_1).contains(text))
        assertEquals(text, decrypt(first))
        assertEquals(text, decrypt(second))
    }

    @Test fun `wrong passwords truncated data and modifications are rejected`() {
        val archive = encrypt("a private synthetic record")
        assertThrows(IllegalArgumentException::class.java) { decrypt(archive, "wrong-phrase".toCharArray()) }
        assertThrows(IllegalArgumentException::class.java) { decrypt(archive.copyOf(archive.size - 5)) }
        archive[40] = (archive[40].toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) { decrypt(archive) }
    }

    @Test fun `unrecognized envelopes and short passwords fail`() {
        assertThrows(IllegalArgumentException::class.java) { decrypt(ByteArray(36)) }
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchive.encrypt(ByteArrayInputStream(byteArrayOf(1)), ByteArrayOutputStream(), "short".toCharArray())
        }
    }
}
