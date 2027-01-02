package io.github.jackwener.dsh.core.designsystem

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import io.github.jackwener.dsh.core.data.*
import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import io.github.jackwener.dsh.feature.conversation.decodePreview
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val FORMAT = "sugardot-theme/1"

@Serializable
private data class SkinManifest(val format: String, val name: String, val style: JsonObject, val images: Set<String>)

internal fun Context.writeSkinPackage(draft: SkinDraft, name: String, output: OutputStream) {
    val skin = draft.skin
    val slots = skin.images.keys + draft.images.keys
    val manifest = SkinManifest(FORMAT, name, skin.promptStyle(), slots)
    ZipOutputStream(output.buffered()).use { zip ->
        fun entry(path: String, write: () -> Unit) {
            zip.putNextEntry(ZipEntry(path))
            write()
            zip.closeEntry()
        }
        entry("theme.json") {
            zip.write(Json.encodeToString(SkinManifest.serializer(), manifest).encodeToByteArray())
        }
        if (skin.wall == "photo") entry("wall.jpg") {
            if (draft.image != null) check(draft.image.compress(Bitmap.CompressFormat.JPEG, 93, zip))
            else wallFile(skin.photo).inputStream().use { it.copyTo(zip) }
        }
        for (slot in slots) entry("$slot.png") {
            val image = draft.images[slot]
            if (image != null) check(image.compress(Bitmap.CompressFormat.PNG, 100, zip))
            else skinImageFile(skin.images.getValue(slot)).inputStream().use { it.copyTo(zip) }
        }
    }
}

internal fun readSkinPackage(input: InputStream): SkinDraft = ZipInputStream(input.buffered()).use { zip ->
    fun read(limit: Int) = WorkspaceFiles.readLimited(zip, limit + 1).also { require(it.size <= limit) }
    require(zip.nextEntry?.name == "theme.json")
    val manifest = Json.decodeFromString(SkinManifest.serializer(), read(16 * 1024).decodeToString())
    require(manifest.format == FORMAT && manifest.images.all { it in iconSlots || it in fillSlots })
    val skin = Skin(id = UUID.randomUUID().toString(), name = manifest.name).mergeStyle(manifest.style, -1)
    require(skin.face in themeFaces)
    val remaining = manifest.images.associateBy { "$it.png" }.toMutableMap()
    if (skin.wall == "photo") remaining["wall.jpg"] = "wall"
    val images = mutableMapOf<String, Bitmap>()
    while (true) {
        val entry = zip.nextEntry ?: break
        val slot = requireNotNull(remaining.remove(entry.name))
        val edge = if (slot == "wall") 1800 else imageEdge(slot)
        val bytes = read(edge * edge * 4 + 65536)
        images[slot] = decodePreview(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), edge)
    }
    require(remaining.isEmpty())
    SkinDraft(skin, image = images.remove("wall"), images = images)
}
