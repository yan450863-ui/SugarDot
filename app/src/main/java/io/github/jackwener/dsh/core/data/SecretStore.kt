package io.github.jackwener.dsh.core.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Secret storage: AES-GCM with a non-exportable Android Keystore key, files in noBackupFilesDir
 * (excluded from backups). The unnamed slot is the DeepSeek API key; named slots hold third-party
 * provider keys (`provider-<routeId>`), passed to the engine only as environment variables.
 */
@Singleton
class SecretStore @Inject constructor(@ApplicationContext context: Context) {
    private val dir = context.noBackupFilesDir
    private val file = File(dir, "deepseek.key")
    // Named provider slots are offered in explicit key backups. The GitHub OAuth grant must
    // stay local and must never be bundled with provider credentials or exported to the engine.
    private val githubFeedback = File(dir, "github-feedback-session.enc")
    internal fun readGitHubFeedback(): String? = read(githubFeedback)
    internal fun writeGitHubFeedback(value: String) = write(githubFeedback, value)
    @Synchronized internal fun clearGitHubFeedback() = AtomicFile(githubFeedback).delete()
    private fun named(name: String) = File(dir, "secret-" + name.filter { it.isLetterOrDigit() || it == '-' || it == '_' } + ".key")

    fun read(): String? = read(file)
    fun write(value: String) = write(file, value)
    @Synchronized fun clear() { AtomicFile(file).delete() }

    fun read(name: String): String? = read(named(name))
    fun write(name: String, value: String) = write(named(name), value)
    @Synchronized internal fun exportSlots(): Map<String, String> = dir.listFiles().orEmpty()
        .filter { it.name == "deepseek.key" || it.name.startsWith("secret-") && it.name.endsWith(".key") }
        .associate { file ->
            val name = if (file.name == "deepseek.key") "__deepseek" else file.name.removePrefix("secret-").removeSuffix(".key")
            name to requireNotNull(read(file)) { "部分密钥无法读取，未生成不完整的密钥备份" }
        }

    @Synchronized internal fun importMissingSlots(slots: Map<String, String>) {
        require(slots.size <= 500 && slots.keys.all { it.matches(Regex("[A-Za-z0-9_-]{1,200}")) }) { "密钥备份格式无效" }
        slots.forEach { (name, value) ->
            if (name == "__deepseek") { if (read() == null) write(value) }
            else if (read(name) == null) write(name, value)
        }
    }
    @Synchronized fun clear(name: String) { AtomicFile(named(name)).delete() }

    @Synchronized private fun read(file: File): String? = runCatching {
        val (iv, data) = AtomicFile(file).openRead().bufferedReader().use { it.readText() }.split(':').map { Base64.decode(it, Base64.NO_WRAP) }
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        String(c.doFinal(data))
    }.getOrNull()

    @Synchronized private fun write(file: File, value: String) {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key())
        val enc = c.doFinal(value.toByteArray())
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            output.write((Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP)).toByteArray())
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
    }

    @Synchronized private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    private companion object {
        const val ALIAS = "dsh.apikey"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
