package io.github.jackwener.dsh.core.browser

import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

internal const val DOWNLOAD_DIRECTORY = "downloads"

/** The binding is captured when the browser sees the attachment, before any approval. */
internal data class BrowserDownloadTarget(val sessionId: String, val rootPath: String) {
    fun directory(create: Boolean): File {
        val root = File(rootPath)
        if (root.canonicalFile != root || !root.isDirectory || !root.canWrite()) {
            throw IOException("The workspace is no longer writable")
        }
        val destination = File(root, DOWNLOAD_DIRECTORY)
        if (create && !Files.exists(destination.toPath(), NOFOLLOW_LINKS)) destination.mkdir()
        if (!Files.isDirectory(destination.toPath(), NOFOLLOW_LINKS) || destination.canonicalFile != destination) {
            throw IOException("The downloads folder is unavailable")
        }
        return destination
    }
}

internal fun browserDownloadFileName(name: String): String {
    val leaf = name.substringAfterLast('/').substringAfterLast('\\')
    val clean = leaf.replace(Regex("[\\p{Cc}\\p{Cf}<>:\"|?*]"), "_").trim().trim('.').trim()
    if (clean.isBlank()) return "attachment"
    val extension = clean.substringAfterLast('.', "").takeIf { it.length in 1..12 && it.all(Char::isLetterOrDigit) }
    fun prefix(value: String, length: Int): String = value.take(length).trimEnd('.', ' ')
        .let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
        .ifBlank { "attachment" }
    return if (extension == null) prefix(clean, 72)
    else prefix(clean.dropLast(extension.length + 1), 72 - extension.length - 1) + "." + extension
}

/** Stage beside the destination. A hard link makes the complete file visible without replacing any entry. */
internal suspend fun publishBrowserDownload(
    target: BrowserDownloadTarget,
    name: String,
    checkActive: () -> Unit,
    write: suspend (File) -> Unit,
    record: suspend (File) -> Unit,
): File {
    checkActive()
    val directory = target.directory(create = true)
    val staged = Files.createTempFile(directory.toPath(), ".dsh-download-", ".part")
    try {
        write(staged.toFile())
        val safeName = browserDownloadFileName(name)
        val suffix = safeName.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        val stem = safeName.removeSuffix(suffix)
        for (index in 0..999) {
            checkActive()
            target.directory(create = false)
            val candidate = File(directory, if (index == 0) safeName else "$stem ($index)$suffix")
            try {
                Files.createLink(candidate.toPath(), staged)
            } catch (_: FileAlreadyExistsException) {
                continue
            }
            try {
                checkActive()
                record(candidate)
                return candidate
            } catch (failure: Exception) {
                runCatching { if (Files.isSameFile(candidate.toPath(), staged)) Files.deleteIfExists(candidate.toPath()) }
                throw failure
            }
        }
        throw IOException("Too many downloads already use this name")
    } finally {
        // The temporary name is hidden, including if storage was removed mid-download.
        runCatching { Files.deleteIfExists(staged) }
    }
}
