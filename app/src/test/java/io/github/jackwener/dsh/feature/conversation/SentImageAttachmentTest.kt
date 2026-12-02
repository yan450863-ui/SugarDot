package io.github.jackwener.dsh.feature.conversation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64

class SentImageAttachmentTest {
    @get:Rule val temp = TemporaryFolder()

    private val pngBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
    private val png = Base64.getDecoder().decode(pngBase64)
    private val hash = MessageDigest.getInstance("SHA-256").digest(png).toHexString()
    private val stagedName = ".l2s.56e8e901-f017-4417-9a9a-96e12b082a640001"

    @Test fun resolvesDurableImageThroughAppFilesAlias() {
        val files = temp.newFolder("files").canonicalFile
        val stored = objectFile(files).apply { writeBytes(png) }
        val alias = File(temp.root, "files-alias")
        link(alias, files)
        assertEquals(StoredSentImage.RegularFile(stored), resolveStoredSentImage(alias, imageBlock()))
    }

    @Test fun resolvesRegularFileAndRejectsMalformedOrMissingReferences() {
        val files = temp.newFolder("files").canonicalFile
        val stored = objectFile(files).apply { writeBytes(png) }
        assertEquals(StoredSentImage.RegularFile(stored), resolveStoredSentImage(files, imageBlock()))
        assertNull(resolveStoredSentImage(files, imageBlock("sha256:../$hash")))
        assertNull(resolveStoredSentImage(files, imageBlock("sha256:${"0".repeat(64)}")))
    }

    @Test fun readsProotImageFromHistoryAndRejectsMismatchedBytes() {
        val files = temp.newFolder("files").canonicalFile
        val staging = File(files, "dsh-home/attachments/v1/tmp").apply { mkdirs() }
        val backing = File(staging, "$stagedName.0001").apply { writeBytes(png) }
        val intermediate = File(staging, stagedName)
        link(intermediate, backing)
        link(objectFile(files), intermediate)

        val resolved = resolveStoredSentImage(files, imageBlock()) as StoredSentImage.VerifiedBytes
        assertArrayEquals(png, resolved.bytes)

        backing.writeBytes(png.copyOf().apply { this[lastIndex] = 0 })
        assertNull(resolveStoredSentImage(files, imageBlock()))
    }

    @Test fun rejectsProotLinkPointingOutsideTheAttachmentStoreEvenWithMatchingBytes() {
        val files = temp.newFolder("files").canonicalFile
        val staging = File(files, "dsh-home/attachments/v1/tmp").apply { mkdirs() }
        val outside = File(temp.root, "$stagedName.0001").apply { writeBytes(png) }
        val intermediate = File(staging, stagedName)
        link(intermediate, outside)
        link(objectFile(files), intermediate)

        assertNull(resolveStoredSentImage(files, imageBlock()))
    }

    @Test fun keepsInlineImageDataAvailableWhenAnObjectIsMissing() {
        val files = temp.newFolder("files")
        val block = Json.decodeFromString<JsonObject>(
            """{"type":"image","attachment":{"attachmentId":"sha256:$hash"},"data":"$pngBase64"}""",
        )
        assertNull(resolveStoredSentImage(files, block))
        assertEquals(pngBase64, inlineSentImageData(block))
    }

    private fun imageBlock(ref: String = "sha256:$hash"): JsonObject = Json.decodeFromString(
        """{"type":"image","attachment":{"attachmentId":"$ref","mediaType":"image/png","width":1,"height":1,"bytes":${png.size}}}""",
    )

    private fun objectFile(files: File): File =
        File(files, "dsh-home/attachments/v1/objects/${hash.take(2)}/$hash").apply { parentFile?.mkdirs() }

    private fun link(path: File, target: File) {
        try {
            Files.createSymbolicLink(path.toPath(), target.toPath())
        } catch (failure: IOException) {
            assumeNoException("Symbolic links are unavailable on this host", failure)
        } catch (failure: UnsupportedOperationException) {
            assumeNoException("Symbolic links are unavailable on this host", failure)
        }
    }
}
