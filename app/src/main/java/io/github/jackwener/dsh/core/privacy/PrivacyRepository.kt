package io.github.jackwener.dsh.core.privacy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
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

data class PrivacyConfig(
    val enabled: Boolean = true,
    val personal: Boolean = false,
    val imageEnabled: Boolean = false,
    val imageModel: String = "astrlink-guard",
    val imageMaskCellSize: Int = 4,
    val protectionLevel: Int = 2,
)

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
    val filterInstalled get() = File(context.noBackupFilesDir,
        "magpie/.cache/magpie/privacy-filter/privacy-filter-q8-80efc1803eda.gguf").length() == 1637572192L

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

    suspend fun setImageEnabled(enabled: Boolean) = update { it.copy(imageEnabled = enabled) }

    suspend fun setImageModel(model: String) {
        require(model in IMAGE_MODELS)
        update { it.copy(imageModel = model) }
    }

    suspend fun setImageMaskCellSize(size: Int) {
        require(size in IMAGE_MASK_CELL_SIZES)
        update { it.copy(imageMaskCellSize = size) }
    }

    suspend fun setProtectionLevel(level: Int) {
        require(level in PROTECTION_LEVELS)
        update { it.copy(protectionLevel = level) }
    }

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
        val IMAGE_MODELS = setOf("astrlink-guard", "privacy-filter")
        val IMAGE_MASK_CELL_SIZES = listOf(4, 8, 12, 16)
        val PROTECTION_LEVELS = listOf(1, 2, 3)
        private val processLock = Any()

        internal fun prepareConfig(context: Context): File = locked(context) {
            readConfig(context)
            configFile(context)
        }

        fun screenMaskingEnabled(context: Context): Boolean = locked(context) {
            val config = readConfig(context)
            config.enabled && config.imageEnabled
        }

        internal fun imageConfig(context: Context): PrivacyConfig? = locked(context) {
            readConfig(context).takeIf { it.enabled && it.imageEnabled }
        }

        suspend fun maskScreen(context: Context, bitmap: Bitmap, lines: List<io.github.jackwener.dsh.core.capability.OcrLine>,
                               snapshot: PrivacyConfig? = imageConfig(context)): Bitmap {
            val config = snapshot ?: return bitmap
            val model = config.imageModel
            if (lines.isEmpty()) return bitmap
            val scan = io.github.jackwener.dsh.core.magpie.MagpieGateway.from(context).scanPrivateImageText(model, lines.map { it.text })
            if (scan.size != lines.size) throw IOException("Incomplete local privacy scan")
            val sensitive = lines.filterIndexed { index, line -> scan[index] || io.github.jackwener.dsh.core.capability.ScreenOcr.sensitive(listOf(line)).isNotEmpty() }
            if (sensitive.isEmpty()) return bitmap
            return PrivacyMaskRenderer.render(bitmap, sensitive.map { it.bounds }, config.imageMaskCellSize)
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
            val trimmed = text.trim()
            if (!trimmed.startsWith('{') || !trimmed.endsWith('}')) throw IOException("Invalid privacy settings")
            val json = JSONObject(text)
            val versionValue = json.opt("version")
            if (versionValue !is Number) throw IOException("Unsupported privacy settings")
            val version = versionValue.toInt()
            if (version !in 1..3 || json.opt("enabled") !is Boolean || json.opt("personal") !is Boolean) {
                throw IOException("Unsupported privacy settings")
            }
            if (json.opt("imageEnabled") != null && json.opt("imageEnabled") !is Boolean) throw IOException("Invalid image privacy setting")
            val imageModel = json.optString("imageModel", "astrlink-guard")
            if (imageModel !in IMAGE_MODELS) throw IOException("Unsupported image privacy model")
            val imageMaskCellSize = json.optInt("imageMaskCellSize", 4)
            if (imageMaskCellSize !in IMAGE_MASK_CELL_SIZES) throw IOException("Invalid image mask brush size")
            val levelValue = json.opt("protectionLevel")
            if (levelValue != null && (levelValue !is Number || levelValue.toDouble() % 1.0 != 0.0)) {
                throw IOException("Invalid privacy protection level")
            }
            val protectionLevel = if (levelValue is Number) levelValue.toInt() else 2
            if (protectionLevel !in PROTECTION_LEVELS) throw IOException("Invalid privacy protection level")
            return PrivacyConfig(json.getBoolean("enabled"), json.getBoolean("personal"), json.optBoolean("imageEnabled", false), imageModel, imageMaskCellSize, protectionLevel)
        }

        private fun writeConfig(context: Context, config: PrivacyConfig) {
            val file = configFile(context)
            val directory = file.parentFile ?: throw IOException("Privacy storage is unavailable")
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Privacy storage is unavailable")
            val pending = File(directory, "privacy.json.pending")
            val text = JSONObject().put("version", 3).put("enabled", config.enabled).put("personal", config.personal)
                .put("imageEnabled", config.imageEnabled).put("imageModel", config.imageModel)
                .put("imageMaskCellSize", config.imageMaskCellSize).put("protectionLevel", config.protectionLevel).toString()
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

internal object PrivacyMaskRenderer {
    fun render(source: Bitmap, areas: List<Rect>, cellSize: Int): Bitmap {
        require(cellSize in PrivacyRepository.IMAGE_MASK_CELL_SIZES)
        val output = source.copy(Bitmap.Config.ARGB_8888, true)
            ?: throw IOException("Could not prepare image for privacy masking")
        val canvas = Canvas(output)
        val paint = Paint().apply { style = Paint.Style.FILL }
        areas.forEach { original ->
            val bounds = Rect(original)
            val paddingX = maxOf(6, bounds.height() / 4)
            val paddingY = maxOf(4, bounds.height() / 5)
            bounds.inset(-paddingX, -paddingY)
            if (!bounds.intersect(0, 0, source.width, source.height)) return@forEach
            val columns = (bounds.width() + cellSize - 1) / cellSize
            val rows = (bounds.height() + cellSize - 1) / cellSize
            for (row in 0 until rows) {
                for (column in 0 until columns) {
                    paint.color = if ((row + column) % 2 == 0) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                    val left = bounds.left + column * cellSize
                    val top = bounds.top + row * cellSize
                    canvas.drawRect(
                        left.toFloat(), top.toFloat(),
                        minOf(bounds.right, left + cellSize).toFloat(),
                        minOf(bounds.bottom, top + cellSize).toFloat(), paint,
                    )
                }
            }
        }
        return output
    }
}
