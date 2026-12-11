package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.workspace.WorkspaceFiles
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.html.entities.EntityConverter
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser
import java.io.File
import java.net.URLDecoder

internal object WorkspaceArtifactPaths {
    private val scheme = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):")
    private val windowsDrive = Regex("^[A-Za-z]:")
    private val androidAliases = listOf("/sdcard/", "/mnt/sdcard/", "/storage/self/primary/")
    private const val primary = "/storage/emulated/0/"
    private const val privateDataAlias = "/data/data/"
    private const val ownerPrivateData = "/data/user/0/"

    fun isLocalLink(link: String): Boolean {
        val destination = link.trim().removeSurrounding("<", ">")
        if (destination.isBlank() || destination.startsWith('#') || destination.startsWith("//")) return false
        val protocol = scheme.find(destination)?.groupValues?.get(1)?.lowercase()
        return protocol == null || protocol == "file" || protocol == "sandbox"
    }

    fun relativeLink(root: File, link: String): String? {
        val path = decodedLink(link) ?: return null
        return projectRelative(root, path)
    }

    private fun decodedLink(link: String): String? {
        val destination = link.trim().removeSurrounding("<", ">")
        if (!isLocalLink(destination)) return null
        val protocol = scheme.find(destination)?.value.orEmpty()
        var path = destination.drop(protocol.length).substringBefore('#').substringBefore('?')
        if (protocol.equals("file:", ignoreCase = true)) {
            if (path.startsWith("///")) path = path.drop(2)
            else if (path.startsWith("//localhost/", ignoreCase = true)) path = path.drop("//localhost".length)
            else if (!path.startsWith('/') || path.startsWith("//")) return null
        } else if (protocol.isNotEmpty() && !path.startsWith('/')) return null
        path = runCatching { URLDecoder.decode(path.replace("+", "%2B"), Charsets.UTF_8.name()) }.getOrNull() ?: return null
        if (path.isBlank() || path.startsWith("//") || path.any { it == '\\' || it.code < 32 } ||
            path.split('/').any { it == ".." }) return null

        val normalized = cleanPath(path)
        if (normalized.isEmpty()) return null
        if (path.startsWith('/')) return "/$normalized"
        return normalized.takeUnless(windowsDrive::containsMatchIn)
    }

    private fun projectRelative(root: File, path: String): String? {
        if (!path.startsWith('/')) return path
        val rootPath = androidPath(root.path.replace(File.separatorChar, '/').trimEnd('/'))
        val absolute = androidPath(path)
        return absolute.takeIf { it.startsWith("$rootPath/") }?.removePrefix("$rootPath/")?.takeIf { it.isNotBlank() }
    }

    internal fun relativeCandidates(root: File, link: String, workingDirectory: String?): List<String> {
        val path = decodedLink(link) ?: return emptyList()
        val relative = projectRelative(root, path) ?: return emptyList()
        val base = workingDirectory?.takeIf { it.startsWith('/') && it.split('/').none { part -> part == ".." } }
            ?.let { projectRelative(root, "/${cleanPath(it)}") }
        return if (base != null && !path.startsWith('/')) listOf("$base/$relative", relative) else listOf(relative)
    }

    /** Only fall back for a valid path inside this workspace. The change list belongs to this turn. */
    fun resolveLink(root: File, link: String, changedFiles: List<String>, workingDirectory: String? = null): String? {
        val candidates = relativeCandidates(root, link, workingDirectory)
        for (candidate in candidates) {
            // Escaping symlinks and real directories are invalid file links, even if a basename matches.
            val target = checkedFile(root, candidate) ?: return null
            if (target.isFile && target.canRead()) return candidate
            if (target.exists()) return null
        }
        val name = candidates.lastOrNull()?.substringAfterLast('/') ?: return null
        return changedFiles.asSequence()
            .filter { it.substringAfterLast('/') == name }
            .distinct()
            .mapNotNull { existingFile(root, it) }
            .take(2).toList().singleOrNull()
    }

    fun existingFile(root: File, relative: String): String? =
        checkedFile(root, relative)?.takeIf { it.isFile && it.canRead() }?.let { relative }

    /** A workspace change may resolve a link, but cannot add an unshared file to the list. */
    fun sharedFiles(root: File, replies: List<String>, changedFiles: List<String>, workingDirectory: String?): List<String> =
        replies.asSequence().flatMap { markdownDestinations(it).asSequence() }
            .mapNotNull { resolveLink(root, it, changedFiles, workingDirectory) }.distinct().toList()

    private fun checkedFile(root: File, relative: String): File? {
        if (relative.isBlank() || relative.startsWith('/') || windowsDrive.containsMatchIn(relative) ||
            relative.any { it == '\\' || it.code < 32 } || relative.split('/').any { it == ".." }) return null
        return runCatching { WorkspaceFiles.resolve(root, relative) }.getOrNull()
    }

    private fun cleanPath(path: String): String = path.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")

    fun markdownDestinations(text: String): List<String> = markdownDestinations(text, imagesOnly = false)

    fun markdownImageDestinations(text: String): List<String> = markdownDestinations(text, imagesOnly = true)

    private fun markdownDestinations(text: String, imagesOnly: Boolean): List<String> = runCatching {
        val tree = MarkdownParser(GFMFlavourDescriptor(), cancellationToken = CancellationToken.NonCancellable).buildMarkdownTreeFromString(text as CharSequence)
        val nodes = ArrayDeque(listOf(tree))
        buildList {
            while (nodes.isNotEmpty()) {
                val node = nodes.removeLast()
                if (node.type == MarkdownElementTypes.LINK_DESTINATION && node.parent?.type == MarkdownElementTypes.INLINE_LINK) {
                    val destination = text.substring(node.startOffset, node.endOffset).trim().removeSurrounding("<", ">")
                    if (imagesOnly && node.parent?.parent?.type != MarkdownElementTypes.IMAGE) continue
                    add(EntityConverter.replaceEntities(destination,
                        processEntities = true, processEscapes = true))
                } else {
                    for (i in node.children.indices.reversed()) nodes.addLast(node.children[i])
                }
            }
        }
    }.getOrDefault(emptyList())

    private fun androidPath(path: String): String {
        if (path.startsWith(privateDataAlias)) return ownerPrivateData + path.removePrefix(privateDataAlias)
        val sharedAlias = androidAliases.firstOrNull(path::startsWith) ?: return path
        return primary + path.removePrefix(sharedAlias)
    }
}
