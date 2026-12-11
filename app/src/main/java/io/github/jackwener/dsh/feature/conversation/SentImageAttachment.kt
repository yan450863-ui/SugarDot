package io.github.jackwener.dsh.feature.conversation

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest

private val StoredImageId = Regex("sha256:([a-f0-9]{64})")
private val ProotStagedImage = Regex("\\.l2s\\.[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}[0-9]{4}")
private const val MaxImageBytes = 24 * 1024 * 1024
private const val AttachmentStore = "dsh-home/attachments/v1"

internal sealed interface StoredSentImage {
    data class RegularFile(val file: File) : StoredSentImage
    class VerifiedBytes(val bytes: ByteArray) : StoredSentImage
}

private fun JsonObject.stringField(name: String): String? =
    (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun inlineSentImageData(block: JsonObject): String? =
    block.stringField("data")?.takeIf { it.length in 1..(MaxImageBytes / 3 * 4) }

internal fun resolveStoredSentImage(filesDir: File, block: JsonObject): StoredSentImage? {
    val ref = (block["attachment"] as? JsonObject)?.stringField("attachmentId") ?: return null
    val hash = StoredImageId.matchEntire(ref)?.groupValues?.get(1) ?: return null
    return try {
        // Android may expose the app directory under two names. Everything below it must stay in the store.
        val root = File(filesDir.canonicalFile, AttachmentStore)
        val shard = File(root, "objects/${hash.take(2)}")
        if (shard.canonicalFile != shard) return null
        val objectFile = File(shard, hash)
        val objectPath = objectFile.toPath()
        when {
            Files.isSymbolicLink(objectPath) -> readProotImage(filesDir, root, objectPath, hash)
            Files.isRegularFile(objectPath, NOFOLLOW_LINKS) && objectFile.length() in 1L..MaxImageBytes.toLong() ->
                StoredSentImage.RegularFile(objectFile)
            else -> null
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

private fun readProotImage(filesDir: File, root: File, objectPath: Path, hash: String): StoredSentImage? {
    // PRoot's --link2symlink publishes a stub to tmp/.l2s.<staging UUID><slot>,
    // then that link points to the same name with a link count such as .0001.
    val staging = File(root, "tmp")
    if (staging.canonicalFile != staging) return null
    val physicalStaging = staging.toPath()
    val androidStaging = File(filesDir.absoluteFile, "$AttachmentStore/tmp").toPath()
    val intermediate = Files.readSymbolicLink(objectPath)
    if (intermediate.parent != physicalStaging && intermediate.parent != androidStaging) return null
    val name = intermediate.fileName.toString()
    if (!ProotStagedImage.matches(name)) return null

    val target = Files.readSymbolicLink(physicalStaging.resolve(name))
    if (target.parent != physicalStaging && target.parent != androidStaging) return null
    val fileName = target.fileName.toString()
    if (fileName != "$name.0001" && fileName != "$name.0002") return null

    val backing = physicalStaging.resolve(fileName)
    if (!Files.isRegularFile(backing, NOFOLLOW_LINKS)) return null
    val size = Files.size(backing)
    if (size !in 1L..MaxImageBytes.toLong()) return null
    val bytes = ByteArray(size.toInt())
    DataInputStream(Files.newInputStream(backing, NOFOLLOW_LINKS)).use { input ->
        input.readFully(bytes)
        if (input.read() != -1) return null
    }
    if (MessageDigest.getInstance("SHA-256").digest(bytes).toHexString() != hash) return null
    return StoredSentImage.VerifiedBytes(bytes)
}
