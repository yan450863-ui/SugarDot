package io.github.jackwener.dsh.core.data

import android.content.Context
import android.graphics.Typeface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

internal fun Context.themeFontFile(face: String): File {
    require(installedFace.matches(face))
    return File(filesDir, "theme-fonts/$face")
}

internal suspend fun Context.installThemeFont(name: String, open: () -> InputStream): String = withContext(Dispatchers.IO) {
    val label = name.substringBeforeLast('.').trim().take(64)
    require(label.isNotBlank() && name.substringAfterLast('.').lowercase() in setOf("ttf", "otf"))
    val dir = File(filesDir, "theme-fonts").apply { mkdirs() }
    val tmp = File.createTempFile("import-", ".tmp", dir)
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        open().use { input ->
            tmp.outputStream().use { out ->
                val buffer = ByteArray(32768)
                var length = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    length += n
                    require(length <= 64L * 1024 * 1024)
                    digest.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                }
            }
        }
        require(tmp.length() >= 12)
        val signature = java.io.DataInputStream(tmp.inputStream()).use { it.readInt() }
        require(signature == 0x00010000 || signature == 0x4f54544f)
        val key = "font-" + digest.digest().take(16).joinToString("") { "%02x".format(it) }
        val file = themeFontFile(key)
        // Typeface may keep the file mapped. Open it only at its permanent location.
        if (!file.exists()) check(tmp.renameTo(file) || file.exists())
        if (Typeface.Builder(file).build() == null) {
            file.delete()
            throw IllegalArgumentException("Unreadable font")
        }
        updateSkinBook { book ->
            if (key in book.fonts) book else book.copy(fonts = book.fonts + (key to label))
        }
        key
    } finally {
        tmp.delete()
    }
}
