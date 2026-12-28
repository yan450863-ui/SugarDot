package io.github.jackwener.dsh.core.data

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** No provider slots, backup/export hooks, engine interface, clipboard or command execution. */
internal class KeychainStore(context: Context) {
    private val base = File(context.noBackupFilesDir, "local-keychain.enc")
    private val file = AtomicFile(base)

    internal data class Item(val id: String, val cli: Boolean, val label: String, val account: String)
    internal data class Index(val revision: String, val items: List<Item>)

    @Serializable internal class Record(val id: String, val cli: Boolean, val label: String, val account: String, val secret: String)
    @Serializable internal class Vault(val version: Int, val revision: String, val entries: List<Record>) {
        fun index() = Index(revision, entries.map { Item(it.id, it.cli, it.label, it.account) }.sortedBy { it.label.lowercase() })

        fun change(expected: String, id: String?, cli: Boolean, label: String, account: String, secret: String): Vault {
            check(expected == revision)
            val old = id?.let { key -> entries.single { it.id == key } }
            val value = if (old != null && secret.isEmpty()) old.secret else secret
            val next = Record(old?.id ?: uuid(), cli, label.trim(), account.trim(), value)
            return Vault(1, uuid(), entries.filterNot { it.id == id } + next).checked()
        }

        fun without(expected: String, id: String): Vault {
            check(expected == revision && entries.count { it.id == id } == 1)
            return Vault(1, uuid(), entries.filterNot { it.id == id }).checked()
        }

        fun checked(): Vault {
            require(version == 1 && UUID.fromString(revision).toString() == revision)
            require(entries.size <= 500 && entries.distinctBy { it.id }.size == entries.size)
            for (item in entries) {
                require(UUID.fromString(item.id).toString() == item.id)
                require(item.label.isNotBlank() && item.label.length <= 128 && item.account.length <= 256)
                require(item.secret.isNotBlank() && item.secret.length <= 8192)
                require(listOf(item.label, item.account, item.secret).none { value -> value.any { it.isISOControl() } })
            }
            return this
        }
    }

    fun list(): Index = synchronized(lock) { read().index() }
    fun reveal(revision: String, id: String): String = synchronized(lock) {
        val value = read()
        check(value.revision == revision)
        value.entries.single { it.id == id }.secret
    }
    fun save(revision: String, id: String?, cli: Boolean, label: String, account: String, secret: String): Index = synchronized(lock) {
        write(read().change(revision, id, cli, label, account, secret))
    }
    fun remove(revision: String, id: String): Index = synchronized(lock) { write(read().without(revision, id)) }

    private fun read(): Vault {
        // Never mistake a failed read, missing key, interrupted write or bad tag for an empty vault.
        val files = checkNotNull(base.parentFile?.list())
        if (files.none { it == base.name || it == base.name + ".bak" || it == base.name + ".new" }) {
            return Vault(1, EMPTY_REVISION, emptyList())
        }
        val raw = file.openRead().use { input ->
            require(input.channel.size() in 29L..LIMIT.toLong())
            input.readBytes()
        }
        require(raw.size in 29..LIMIT)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, raw, 0, 12))
        cipher.updateAAD(ALIAS.toByteArray())
        val bytes = cipher.doFinal(raw, 12, raw.size - 12)
        return try { Json.decodeFromString<Vault>(bytes.decodeToString(throwOnInvalidSequence = true)).checked() }
        finally { bytes.fill(0) }
    }

    private fun write(vault: Vault): Index {
        val bytes = Json.encodeToString(vault.checked()).toByteArray()
        val data = try {
            require(bytes.size <= LIMIT - 28)
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.ENCRYPT_MODE, key(true))
            cipher.updateAAD(ALIAS.toByteArray())
            check(cipher.iv.size == 12)
            cipher.iv + cipher.doFinal(bytes)
        } finally { bytes.fill(0) }
        val out = file.startWrite()
        try { out.write(data); file.finishWrite(out) }
        catch (e: Exception) { file.failWrite(out); throw e }
        // AtomicFile can report I/O failures only via a log. Verify the committed revision.
        return read().also { check(it.revision == vault.revision) }.index()
    }

    @Suppress("DEPRECATION")
    private fun key(create: Boolean): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create && !ks.containsAlias(ALIAS))
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= 30) spec.setUserAuthenticationParameters(120,
            KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
        else spec.setUserAuthenticationValidityDurationSeconds(120)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(spec.build())
        }.generateKey()
    }

    private companion object {
        val lock = Any()
        const val ALIAS = "sugardot.keychain.v1"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val LIMIT = 4 * 1024 * 1024
        const val EMPTY_REVISION = "00000000-0000-0000-0000-000000000000"
        fun uuid() = UUID.randomUUID().toString()
    }
}
