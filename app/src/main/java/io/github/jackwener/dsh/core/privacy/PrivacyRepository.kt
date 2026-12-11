package io.github.jackwener.dsh.core.privacy

import android.content.Context
import android.system.Os
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.SecretStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class PrivacyConfig(val enabled: Boolean = true, val personal: Boolean = false)

enum class PrivacyFailure { Read, Write }

data class PrivacyState(
    val config: PrivacyConfig? = null,
    val busy: Boolean = true,
    val failure: PrivacyFailure? = null,
)

@Singleton
class PrivacyRepository @Inject constructor(@ApplicationContext private val context: Context) {
    private val mutableState = MutableStateFlow(PrivacyState())
    private val operation = Mutex()
    val state = mutableState.asStateFlow()

    suspend fun refresh() = operation.withLock {
        withContext(Dispatchers.IO) {
            mutableState.value = mutableState.value.copy(busy = true, failure = null)
            val result = runCatching { locked(context) { readConfig(context) } }
            mutableState.value = result.fold(
                onSuccess = { PrivacyState(config = it, busy = false) },
                onFailure = { mutableState.value.copy(busy = false, failure = PrivacyFailure.Read) },
            )
        }
    }

    suspend fun setEnabled(enabled: Boolean) = update { it.copy(enabled = enabled) }

    suspend fun setPersonal(personal: Boolean) = update { it.copy(personal = personal) }

    private suspend fun update(change: (PrivacyConfig) -> PrivacyConfig) = operation.withLock {
        withContext(Dispatchers.IO) {
            mutableState.value = mutableState.value.copy(busy = true, failure = null)
            val result = runCatching {
                locked(context) {
                    val next = change(readConfig(context))
                    if (next.enabled) seed(context)
                    writeConfig(context, next)
                    next
                }
            }
            mutableState.value = result.fold(
                onSuccess = { PrivacyState(config = it, busy = false) },
                onFailure = { mutableState.value.copy(busy = false, failure = PrivacyFailure.Write) },
            )
        }
    }

    companion object {
        private const val SEED_NAME = "privacy-seed"
        private const val PENDING_SEED_NAME = "privacy-seed-pending"
        private val processLock = Any()

        internal fun prepareConfig(context: Context): File = locked(context) {
            readConfig(context)
            configFile(context)
        }

        fun environment(context: Context): Map<String, String> = locked(context) {
            readConfig(context)
            mapOf(
                "DSH_PRIVACY_CONFIG" to configFile(context).path,
                "DSH_PRIVACY_SEED" to seed(context),
            ) + runCatching { PrivacyStatistics.environment(context) }.getOrDefault(emptyMap())
        }

        private fun configFile(context: Context) = File(context.filesDir, "dsh-home/android/privacy.json")

        private fun <Result> locked(context: Context, action: () -> Result): Result = synchronized(processLock) {
            val directory = context.noBackupFilesDir
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Privacy storage is unavailable")
            RandomAccessFile(File(directory, "privacy.lock"), "rw").use { file ->
                file.channel.lock().use { action() }
            }
        }

        private fun readConfig(context: Context): PrivacyConfig {
            val file = configFile(context)
            if (!file.exists()) {
                if (File(context.noBackupFilesDir, "secret-$SEED_NAME.key").exists()) {
                    throw IOException("Privacy settings are missing")
                }
                return PrivacyConfig().also { writeConfig(context, it) }
            }
            if (!file.isFile || file.length() > 4096) throw IOException("Invalid privacy settings")
            return decodeConfig(file.readText())
        }

        internal fun decodeConfig(text: String): PrivacyConfig {
            val json = JSONObject(text)
            if (json.opt("version") != 1 || json.opt("enabled") !is Boolean || json.opt("personal") !is Boolean) {
                throw IOException("Unsupported privacy settings")
            }
            return PrivacyConfig(json.getBoolean("enabled"), json.getBoolean("personal"))
        }

        private fun writeConfig(context: Context, config: PrivacyConfig) {
            val file = configFile(context)
            val directory = file.parentFile ?: throw IOException("Privacy storage is unavailable")
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Privacy storage is unavailable")
            val pending = File(directory, "privacy.json.pending")
            val text = JSONObject().put("version", 1).put("enabled", config.enabled).put("personal", config.personal).toString()
            try {
                FileOutputStream(pending).use { output ->
                    output.write(text.toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
                Os.chmod(pending.path, 0b110_000_000)
                Os.rename(pending.path, file.path)
            } finally {
                pending.delete()
            }
        }

        private fun seed(context: Context): String {
            val secrets = SecretStore(context)
            val file = File(context.noBackupFilesDir, "secret-$SEED_NAME.key")
            if (file.exists()) {
                val saved = secrets.read(SEED_NAME) ?: throw IOException("Privacy seed is unavailable")
                if (runCatching { Base64.decode(saved, Base64.NO_WRAP).size }.getOrDefault(0) != 32) {
                    throw IOException("Privacy seed is invalid")
                }
                return saved
            }
            val value = Base64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }, Base64.NO_WRAP)
            val pending = File(context.noBackupFilesDir, "secret-$PENDING_SEED_NAME.key")
            try {
                secrets.write(PENDING_SEED_NAME, value)
                if (secrets.read(PENDING_SEED_NAME) != value) throw IOException("Could not store privacy seed")
                RandomAccessFile(pending, "rw").use { it.fd.sync() }
                Os.chmod(pending.path, 0b110_000_000)
                Os.rename(pending.path, file.path)
            } finally {
                pending.delete()
            }
            return value
        }
    }
}
