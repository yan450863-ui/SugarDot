package io.github.jackwener.dsh.core.designsystem

import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.Skin
import io.github.jackwener.dsh.core.data.changeSkin
import io.github.jackwener.dsh.core.data.themePresets
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

private fun Context.themeFile(key: String, extension: String): File {
    require(UUID.fromString(key).toString() == key)
    val target = File(filesDir.canonicalFile, "theme-v3/$key.$extension")
    require(target.canonicalFile == target)
    return target
}

internal fun Context.wallFile(key: String) = themeFile(key, "jpg")
internal fun Context.iconFile(key: String) = themeFile(key, "png")

internal suspend fun Context.saveSkin(skin: Skin, expected: Skin?, image: Bitmap? = null,
    feedback: FeedbackState? = null, icons: Map<String, Bitmap> = emptyMap()): Boolean = try {
    withContext(Dispatchers.IO) {
        val staged = mutableListOf<File>()
        fun store(bitmap: Bitmap?, old: String?, owned: String?, format: Bitmap.CompressFormat): String {
            if (bitmap == null && old != null && old == owned) return old
            val ext = if (format == Bitmap.CompressFormat.PNG) "png" else "jpg"
            val key = UUID.randomUUID().toString()
            val file = themeFile(key, ext)
            file.parentFile?.mkdirs()
            check(file.createNewFile())
            staged += file
            file.outputStream().use { out ->
                if (bitmap != null) check(bitmap.compress(format, 93, out))
                else themeFile(checkNotNull(old), ext).inputStream().use { it.copyTo(out) }
            }
            return key
        }
        try {
            val photo = if (skin.wall == "photo") store(image, skin.photo.ifEmpty { null }, expected?.photo, Bitmap.CompressFormat.JPEG) else ""
            val images = (skin.iconImages.keys + icons.keys).associateWith { slot ->
                store(icons[slot], skin.iconImages[slot], expected?.iconImages?.get(slot), Bitmap.CompressFormat.PNG)
            }
            val record = skin.copy(photo = photo, iconImages = images)
            withContext(NonCancellable) {
                changeSkin { book ->
                    val saved = if (record.id in themePresets) book.get(record.id) else book.personal[record.id]
                    check(saved == expected)
                    record
                }
                staged.clear()
            }
            expected?.iconImages?.forEach { (slot, old) ->
                if (images[slot] != old) iconFile(old).delete()
            }
            expected?.photo?.takeIf { it.isNotEmpty() && it != photo }?.let { wallFile(it).delete() }
        } finally { staged.forEach { it.delete() } }
    }
    true
} catch (e: CancellationException) { throw e } catch (_: Exception) {
    if (feedback != null) feedback.show(getString(R.string.skin_error), error = true)
    else Toast.makeText(this, R.string.skin_error, Toast.LENGTH_LONG).show()
    false
}
